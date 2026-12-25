package com.semiconductor.sim;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** The interpreter loop of {@link Rv32} in C, built with whatever compiler this machine has. */
final class Rv32Native {
	static final boolean ENABLED = Aot.ENABLED;
	private static final System.Logger LOG = System.getLogger(Rv32Native.class.getName());
	private static final FunctionDescriptor TYPE = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG);
	/** Which one is fastest depends on the CPU, the compiler version and the program. */
	private static final List<String> CANDIDATES = List.of(
			"gcc -O2 -march=native", "gcc -O2", "gcc -O1 -march=native", "gcc -O3 -march=native", "gcc -O3",
			"gcc -O3 -march=native -funroll-loops",
			"clang -O2 -march=native", "clang -O2", "clang -O3 -march=native", "clang -O3");
	private static final int TICKS = 12;
	private static final int TICK_INSTRUCTIONS = 1_000_000;
	private static final int ROUNDS = 5;
	/** 16 MiB. */
	private static final int TRIAL_PAGES = 256;

	/** One choice for bare chips and one for Linux chips, made with the first program of each kind. */
	private static final CompletableFuture<?>[] CHOICES = new CompletableFuture<?>[2];

	private final MethodHandle run;

	private Rv32Native(MethodHandle run) {
		this.run = run;
	}

	static void prepare(Rv32 cpu) {
		int kind = cpu.system ? 1 : 0;
		synchronized (CHOICES) {
			if (CHOICES[kind] != null) return;
			long[] state = cpu.state();
			long bytes = cpu.words * 4L;
			boolean system = cpu.system;
			try {
				CHOICES[kind] = CompletableFuture.supplyAsync(() -> choose(state, bytes, system), Aot.COMPILER).exceptionally(failure -> {
					LOG.log(System.Logger.Level.WARNING, "Running RV32 on the JVM", failure);
					return null;
				});
			} catch (RejectedExecutionException busy) {
				// The compiler queue is full. The next board tries again.
			}
		}
	}

	private static CompletableFuture<?> choice(boolean system) {
		synchronized (CHOICES) {
			return CHOICES[system ? 1 : 0];
		}
	}

	static Rv32Native ready(boolean system) {
		var choice = choice(system);
		return choice == null ? null : (Rv32Native) choice.getNow(null);
	}

	static Rv32Native await(boolean system) {
		var choice = choice(system);
		return choice == null ? null : (Rv32Native) choice.join();
	}

	/** Runs the program from its start on Java and on every candidate, and keeps the fastest that agrees. */
	private static Rv32Native choose(long[] state, long bytes, boolean system) {
		String source;
		try (var in = Rv32Native.class.getResourceAsStream("/semiconductor/rv32.c")) {
			source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		record Candidate(String name, Rv32Native code, long[] times) {}
		var candidates = new ArrayList<Candidate>();
		var missing = new ArrayList<String>();
		for (String name : CANDIDATES) {
			var words = List.of(name.split(" "));
			if (missing.contains(words.getFirst())) continue;
			var flags = new ArrayList<>(words.subList(1, words.size()));
			// The loop relies on wrapping arithmetic and reads RAM as bytes and words.
			flags.addAll(List.of("-fwrapv", "-fno-strict-aliasing"));
			if (Boolean.getBoolean("semiconductor.rv32.noJit")) flags.add("-DRV32_NO_JIT");
			MethodHandle run = Aot.compile(source, words.getFirst(), flags, "rv32_run", TYPE);
			if (run != null) candidates.add(new Candidate(name, new Rv32Native(run), new long[ROUNDS]));
			else if (candidates.stream().noneMatch(c -> c.name.startsWith(words.getFirst()))) missing.add(words.getFirst());
		}
		if (candidates.isEmpty()) return null;
		Rv32 reference = trial(state, bytes, system);
		time(reference);
		long[] expected = reference.state();
		byte[] output = reference.drain();
		for (int round = 0; round < ROUNDS; round++) {
			Collections.rotate(candidates, 1);
			for (var it = candidates.iterator(); it.hasNext();) {
				Candidate candidate = it.next();
				Rv32 cpu = trial(state, bytes, system);
				cpu.use(candidate.code);
				candidate.times[round] = time(cpu);
				if (!Arrays.equals(expected, cpu.state()) || !Arrays.equals(output, cpu.drain())) {
					LOG.log(System.Logger.Level.WARNING, candidate.name + " failed RV32 verification, skipping");
					it.remove();
				}
			}
		}
		Candidate best = null;
		for (Candidate candidate : candidates) {
			Arrays.sort(candidate.times);
			LOG.log(System.Logger.Level.INFO, candidate.name + " " + candidate.times[ROUNDS / 2] / 1000 + " us");
			if (best == null || candidate.times[ROUNDS / 2] < best.times[ROUNDS / 2]) best = candidate;
		}
		LOG.log(System.Logger.Level.INFO, "Selected " + (best == null ? "JVM" : best.name) + " for " + (system ? "Linux" : "RV32IM") + " chips");
		return best == null ? null : best.code;
	}

	private static Rv32 trial(long[] state, long bytes, boolean system) {
		Rv32 cpu = Rv32.blank(bytes, system, state);
		// A program that fills its RAM must not fill the heap with the copies compared here.
		cpu.maxPages = Math.min(cpu.maxPages, cpu.used + TRIAL_PAGES);
		return cpu;
	}

	private static long time(Rv32 cpu) {
		long start = System.nanoTime();
		for (int i = 0; i < TICKS; i++) cpu.run(TICK_INSTRUCTIONS, start + 60_000_000_000L);
		return System.nanoTime() - start;
	}

	/** A CPU's RAM and registers outside the heap. The system backs RAM pages on first use. */
	static final class Memory {
		private static final MethodHandle MMAP = find("mmap", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG));
		private static final MethodHandle MUNMAP = find("munmap", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG));
		/** PROT_READ | PROT_WRITE, then MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE on Linux. */
		private static final int PROTECTION = 3;
		private static final int FLAGS = 0x4022;

		private final MemorySegment ram;
		private final MemorySegment touched;
		private final MemorySegment registers;

		private Memory(MemorySegment ram, int pages) {
			this.ram = ram;
			touched = Arena.ofAuto().allocate(pages);
			registers = Arena.ofAuto().allocate(SIZE, 8);
		}

		private static MethodHandle find(String name, FunctionDescriptor type) {
			var linker = Linker.nativeLinker();
			return linker.downcallHandle(linker.defaultLookup().findOrThrow(name), type);
		}

		/** A copy of the pages, or null if the system refuses the address range. */
		static Memory of(int[][] pages, long bytes) {
			long address;
			try {
				address = (long) MMAP.invokeExact(0L, bytes, PROTECTION, FLAGS, -1, 0L);
			} catch (Throwable failure) {
				throw new IllegalStateException(failure);
			}
			if (address == -1) return null;
			// Unmapped once the CPU is garbage.
			var ram = MemorySegment.ofAddress(address).reinterpret(bytes, Arena.ofAuto(), segment -> {
				try {
					int ignored = (int) MUNMAP.invokeExact(segment.address(), bytes);
				} catch (Throwable failure) {
					LOG.log(System.Logger.Level.WARNING, "Cannot release RV32 memory", failure);
				}
			});
			var memory = new Memory(ram, pages.length);
			for (int i = 0; i < pages.length; i++) {
				if (pages[i] == null) continue;
				memory.touched.set(JAVA_BYTE, i, (byte) 1);
				long at = (long) i << Rv32.PAGE_BITS + 2;
				int words = (int) Math.min(pages[i].length, (bytes - at) / 4);
				MemorySegment.copy(pages[i], 0, ram, JAVA_INT, at, words);
			}
			return memory;
		}

		boolean touched(int page) {
			return touched.get(JAVA_BYTE, page) != 0;
		}

		/** Zero past the end, as a saved page is always whole. */
		int get(int index) {
			long at = index * 4L;
			return at < ram.byteSize() ? ram.get(JAVA_INT, at) : 0;
		}

		void set(int index, int value) {
			touched.set(JAVA_BYTE, index >>> Rv32.PAGE_BITS, (byte) 1);
			ram.set(JAVA_INT, index * 4L, value);
		}
	}

	// The Cpu struct in rv32.c: three longs, 32 registers, then these ints and the serial buffers.
	private static final int INTS = 24;
	private static final int REST = INTS + 32 * 4;
	private static final int BUFFERS = REST + 21 * 4;
	private static final int INPUT_BYTES = 256;
	private static final long SIZE = BUFFERS + INPUT_BYTES + Rv32.OUTPUT_BYTES * 2L;

	int run(Rv32 cpu, Memory memory, int limit, long deadlineNanos) {
		var s = memory.registers;
		s.set(JAVA_LONG, 0, cpu.mtime);
		s.set(JAVA_LONG, 8, cpu.mtimecmp);
		s.set(JAVA_LONG, 16, cpu.cycle);
		MemorySegment.copy(cpu.x, 0, s, JAVA_INT, INTS, 32);
		int inputs = 0;
		for (byte b : cpu.input) s.set(JAVA_BYTE, BUFFERS + inputs++, b);
		int outputs = cpu.output.size();
		int[] rest = {cpu.pc, cpu.stop.ordinal(), cpu.base, (int) memory.ram.byteSize(), cpu.system ? 1 : 0,
				cpu.mstatus, cpu.mie, cpu.mip, cpu.mtvec, cpu.mscratch, cpu.mepc, cpu.mcause, cpu.mtval,
				cpu.mode, cpu.waiting ? 1 : 0, cpu.reservation, cpu.used, cpu.maxPages, inputs, 0, outputs};
		MemorySegment.copy(rest, 0, s, JAVA_INT, REST, rest.length);
		int retired;
		try {
			retired = (int) run.invokeExact(s, memory.ram, memory.touched, limit, deadlineNanos - System.nanoTime());
		} catch (Throwable failure) {
			throw new IllegalStateException("Native RV32 failed", failure);
		}
		cpu.mtime = s.get(JAVA_LONG, 0);
		cpu.mtimecmp = s.get(JAVA_LONG, 8);
		cpu.cycle = s.get(JAVA_LONG, 16);
		MemorySegment.copy(s, JAVA_INT, INTS, cpu.x, 0, 32);
		MemorySegment.copy(s, JAVA_INT, REST, rest, 0, rest.length);
		cpu.pc = rest[0];
		cpu.stop = Rv32.Stop.values()[rest[1]];
		cpu.mstatus = rest[5];
		cpu.mie = rest[6];
		cpu.mip = rest[7];
		cpu.mtvec = rest[8];
		cpu.mscratch = rest[9];
		cpu.mepc = rest[10];
		cpu.mcause = rest[11];
		cpu.mtval = rest[12];
		cpu.mode = rest[13];
		cpu.waiting = rest[14] != 0;
		cpu.reservation = rest[15];
		cpu.used = rest[16];
		for (int i = rest[19]; i > 0; i--) cpu.input.poll();
		for (int i = outputs; i < rest[20]; i++) cpu.output.write(s.get(JAVA_BYTE, BUFFERS + INPUT_BYTES + i));
		return retired;
	}
}
