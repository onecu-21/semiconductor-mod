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

	/** One choice per CPU kind, made with the first program of each kind. */
	private static final CompletableFuture<?>[] CHOICES = new CompletableFuture<?>[3];

	private final MethodHandle run;

	private Rv32Native(MethodHandle run) {
		this.run = run;
	}

	static void prepare(Rv32 cpu) {
		int kind = cpu.kind();
		synchronized (CHOICES) {
			if (CHOICES[kind] != null) return;
			long[] state = cpu.state();
			long bytes = cpu.words * 4L;
			try {
				CHOICES[kind] = CompletableFuture.supplyAsync(() -> choose(state, bytes, kind), Aot.COMPILER).exceptionally(failure -> {
					LOG.log(System.Logger.Level.WARNING, "Running RV32 on the JVM", failure);
					return null;
				});
			} catch (RejectedExecutionException busy) {
				// The compiler queue is full. The next board tries again.
			}
		}
	}

	private static CompletableFuture<?> choice(int kind) {
		synchronized (CHOICES) {
			return CHOICES[kind];
		}
	}

	static Rv32Native ready(int kind) {
		var choice = choice(kind);
		return choice == null ? null : (Rv32Native) choice.getNow(null);
	}

	static Rv32Native await(int kind) {
		var choice = choice(kind);
		return choice == null ? null : (Rv32Native) choice.join();
	}

	/** Runs the program from its start on Java and on every candidate, and keeps the fastest that agrees. */
	private static Rv32Native choose(long[] state, long bytes, int kind) {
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
		Rv32 reference = trial(state, bytes, kind);
		time(reference);
		long[] expected = reference.state();
		byte[] output = reference.drain();
		for (int round = 0; round < ROUNDS; round++) {
			Collections.rotate(candidates, 1);
			for (var it = candidates.iterator(); it.hasNext();) {
				Candidate candidate = it.next();
				Rv32 cpu = trial(state, bytes, kind);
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
		LOG.log(System.Logger.Level.INFO, "Selected " + (best == null ? "JVM" : best.name) + " for " + List.of("RV32IM", "Linux", "Sv32").get(kind) + " chips");
		return best == null ? null : best.code;
	}

	private static Rv32 trial(long[] state, long bytes, int kind) {
		Rv32 cpu = Rv32.blank(bytes, kind, state);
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

	// The Cpu struct in rv32.c: four longs, 32 registers, then these ints and the serial buffers.
	private static final int INTS = 32;
	private static final int REST = INTS + 32 * 4;
	private static final int BUFFERS = REST + 23 * 4;
	private static final int INPUT_BYTES = 256;
	private static final long SIZE = BUFFERS + INPUT_BYTES + Rv32.OUTPUT_BYTES * 2L;

	private record Running(Rv32 cpu, Memory memory) {}
	private static final ThreadLocal<Running> RUNNING = new ThreadLocal<>();

	/** One stub for all CPUs: a stub bound to its CPU would keep it from being collected. */
	private static final class DeviceCall {
		static final MemorySegment STUB;

		static {
			try {
				var type = FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
				var target = java.lang.invoke.MethodHandles.lookup().findStatic(DeviceCall.class, "call", type.toMethodType());
				STUB = Linker.nativeLinker().upcallStub(target, type, Arena.global());
			} catch (ReflectiveOperationException e) {
				throw new ExceptionInInitializerError(e);
			}
		}

		/** The C loop waits here. An exception must not escape into it. */
		private static int call(int address, int value, int store) {
			try {
				var now = RUNNING.get();
				var s = now.memory.registers;
				// Data from a device may touch new pages of RAM.
				now.cpu.used = s.get(JAVA_INT, REST + 16 * 4);
				int result = 0;
				if (store != 0) now.cpu.setDeviceRegister(address, value);
				else result = now.cpu.deviceRegister(address);
				s.set(JAVA_INT, REST + 16 * 4, now.cpu.used);
				s.set(JAVA_INT, REST + 22 * 4, now.cpu.external() ? 1 : 0);
				return result;
			} catch (Throwable failure) {
				LOG.log(System.Logger.Level.ERROR, "Device access failed", failure);
				return 0;
			}
		}
	}

	int run(Rv32 cpu, Memory memory, int limit, long deadlineNanos) {
		var s = memory.registers;
		s.set(JAVA_LONG, 0, cpu.mtime);
		s.set(JAVA_LONG, 8, cpu.mtimecmp);
		s.set(JAVA_LONG, 16, cpu.cycle);
		s.set(JAVA_LONG, 24, cpu.hasDevices() ? DeviceCall.STUB.address() : 0);
		MemorySegment.copy(cpu.x, 0, s, JAVA_INT, INTS, 32);
		int inputs = 0;
		for (byte b : cpu.input) s.set(JAVA_BYTE, BUFFERS + inputs++, b);
		int outputs = cpu.output.size();
		int[] rest = {cpu.pc, cpu.stop.ordinal(), cpu.base, (int) memory.ram.byteSize(), cpu.kind(),
				cpu.mstatus, cpu.mie, cpu.mip, cpu.mtvec, cpu.mscratch, cpu.mepc, cpu.mcause, cpu.mtval,
				cpu.mode, cpu.waiting ? 1 : 0, cpu.reservation, cpu.used, cpu.maxPages, inputs, 0, outputs, cpu.satp, cpu.external() ? 1 : 0};
		MemorySegment.copy(rest, 0, s, JAVA_INT, REST, rest.length);
		int retired;
		RUNNING.set(new Running(cpu, memory));
		try {
			retired = (int) run.invokeExact(s, memory.ram, memory.touched, limit, deadlineNanos - System.nanoTime());
		} catch (Throwable failure) {
			throw new IllegalStateException("Native RV32 failed", failure);
		} finally {
			RUNNING.remove();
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
		cpu.satp = rest[21];
		for (int i = rest[19]; i > 0; i--) cpu.input.poll();
		for (int i = outputs; i < rest[20]; i++) cpu.output.write(s.get(JAVA_BYTE, BUFFERS + INPUT_BYTES + i));
		return retired;
	}
}
