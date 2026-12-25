package com.semiconductor.sim;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/** Process-local code cache. Native code is built locally, never loaded from chip files. */
final class Aot {
	private record Code(Jit.Kernel jvm, CompletableFuture<Aot> nativeCode) {}
	private static final LinkedHashMap<String, Code> CACHE = new LinkedHashMap<>(32, 0.75f, true);
	static final boolean ENABLED = Boolean.getBoolean("semiconductor.aot") && System.getProperty("os.name").equals("Linux");
	private static final boolean LLVM = Boolean.getBoolean("semiconductor.jit") && System.getProperty("os.name").equals("Linux");
	static final ThreadPoolExecutor COMPILER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
			new ArrayBlockingQueue<>(4), Thread.ofPlatform().daemon().name("semiconductor-aot").factory());
	private final MethodHandle batch;

	private Aot(MethodHandle batch) {
		this.batch = batch;
	}

	static void prepare(Netlist net, int[] clocks, Circuit.Builder builder, Circuit circuit, byte[] bitcode) {
		boolean enabled = ENABLED || LLVM;
		String key = (LLVM && bitcode != null ? "packaged" : Boolean.toString(enabled)) + fingerprint(net, clocks);
		Code code;
		synchronized (CACHE) {
			code = CACHE.get(key);
		}
		if (code == null) {
			circuit.jit();
			CompletableFuture<Aot> nativeCode = null;
			if (enabled && builder.memories.size() <= 1 && builder.roms.size() <= 1 && builder.slots <= 8192) {
				try {
					int[] clockCopy = clocks.clone();
					Jit.Kernel shared = circuit.kernel();
					nativeCode = CompletableFuture.supplyAsync(() -> tune(net, clockCopy, shared, bitcode), COMPILER)
							.exceptionally(failure -> {
								LOG.log(System.Logger.Level.WARNING, "Using JVM simulator", failure);
								return null;
							});
				} catch (RejectedExecutionException busy) {
					return; // Leave this circuit on the JVM and allow a later link to retry.
				}
			}
			code = new Code(circuit.kernel(), nativeCode);
			synchronized (CACHE) {
				CACHE.put(key, code);
				if (CACHE.size() > 32) {
					CACHE.pollFirstEntry();
				}
			}
		}
		circuit.install(code.jvm, code.nativeCode);
	}

	// Include slot order, widths, wiring and all parameters. Initial register values and
	// ROM contents are instance data; only the ROM length is embedded in machine code.
	private static String fingerprint(Netlist net, int[] clocks) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
			bits(out, clocks);
			out.writeInt(net.ports().size());
			for (var port : net.ports()) {
				out.writeBoolean(port.input());
				bits(out, port.bits());
			}
			out.writeInt(net.cells().size());
			for (var cell : net.cells()) {
				out.writeUTF(cell.type());
				out.writeInt(cell.data() == null ? -1 : cell.data().length);
				out.writeInt(cell.pins().size());
				for (var pin : cell.pins().entrySet()) {
					string(out, pin.getKey());
					bits(out, pin.getValue());
				}
				out.writeInt(cell.params().size());
				for (var param : cell.params().entrySet()) {
					string(out, param.getKey());
					string(out, param.getValue());
				}
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (IOException | NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}

	private static void string(DataOutputStream out, String s) throws IOException {
		out.writeInt(s.length());
		out.writeChars(s);
	}

	private static void bits(DataOutputStream out, int[] bits) throws IOException {
		out.writeInt(bits.length);
		for (int bit : bits) {
			out.writeInt(bit);
		}
	}

	private static final System.Logger LOG = System.getLogger(Aot.class.getName());

	private static Aot tune(Netlist net, int[] clocks, Jit.Kernel shared, byte[] bitcode) {
		// Build isolated state on the worker. No reads from the running board.
		var b = new Circuit.Builder(net, clocks);
		String source = NativeSource.generate(b);
		if (source == null) return null;
		var reference = new Circuit(b);
		reference.install(shared, null);
		var random = new Random(7);
		for (int slot : b.inputSlots) b.values[slot] = random.nextLong();
		long[] initial = b.values.clone();
		long[] ram = b.memories.isEmpty() ? null : b.memories.getFirst().words;
		long[] initialRam = ram == null ? null : ram.clone();
		int cycles = Math.clamp(1_000_000 / b.slots, 64, 65536);
		int port = -1;
		for (int i = 0; i < b.outputs.length; i++) {
			if (b.outputs[i].width == 35 || b.outputs[i].width == 41) {
				port = i;
				break;
			}
		}
		int[] pixels = port < 0 ? null : new int[1 << (b.outputs[port].width - 25)];
		int[] expectedPixels = pixels == null ? null : pixels.clone();
		reference.settle();
		for (int i = 0; i < cycles; i++) {
			if (i > 0) reference.clock();
			if (port >= 0) {
				long value = reference.output(port);
				if (value >>> (b.outputs[port].width - 1) != 0) {
					expectedPixels[(int) (value >>> 24) & (pixels.length - 1)] = (int) value & 0xffffff;
				}
			}
		}
		// Native batches only write registers back.
		reference.clock();
		long[] expected = b.values.clone();
		long[] expectedRam = ram == null ? null : ram.clone();
		var memories = b.memories.toArray(Circuit.Memory[]::new);
		record Candidate(String name, Aot code, long[] times) {}
		var candidates = new ArrayList<Candidate>();
		var signature = FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT);
		if (LLVM) {
			MethodHandle batch = LlvmJit.compile(source, bitcode, signature);
			if (batch != null) candidates.add(new Candidate("LLVM ORC JIT", new Aot(batch), new long[7]));
		}
		if (ENABLED) {
			for (String compiler : List.of("gcc", "clang")) {
				for (var flags : List.of(List.of("-O3", "-march=native"), List.of("-O2"))) {
					String name = compiler + " " + String.join(" ", flags);
					MethodHandle batch = compile(source, compiler, flags, "simulate",
							signature, Linker.Option.critical(true));
					if (batch != null) candidates.add(new Candidate(name, new Aot(batch), new long[7]));
				}
			}
		}

		// Rotate the first candidate each round to reduce ordering and CPU boost bias.
		for (int round = -2; round < 7 && !candidates.isEmpty(); round++) {
			java.util.Collections.rotate(candidates, 1);
			for (var it = candidates.iterator(); it.hasNext();) {
				Candidate candidate = it.next();
				System.arraycopy(initial, 0, b.values, 0, initial.length);
				if (ram != null) System.arraycopy(initialRam, 0, ram, 0, ram.length);
				if (pixels != null) Arrays.fill(pixels, 0);
				long start = System.nanoTime();
				int done = candidate.code.run(b.values, memories, b.roms, cycles, start + 30_000_000_000L, port, pixels);
				long elapsed = System.nanoTime() - start;
				if (done != cycles || !Arrays.equals(expectedPixels, pixels)
						|| b.ffs.stream().anyMatch(ff -> b.values[ff.stateSlot] != expected[ff.stateSlot])
						|| !Arrays.equals(expectedRam, ram)) {
					LOG.log(System.Logger.Level.WARNING, candidate.name + " failed verification, skipping");
					it.remove();
				} else if (round >= 0) {
					candidate.times[round] = elapsed;
				}
			}
		}
		Aot winner = null;
		String best = "JVM";
		long fastest = Long.MAX_VALUE;
		for (Candidate candidate : candidates) {
			Arrays.sort(candidate.times);
			long median = candidate.times[candidate.times.length / 2];
			LOG.log(System.Logger.Level.INFO, candidate.name + " " + median + " ns / " + cycles + " cycles");
			if (median < fastest) {
				fastest = median;
				winner = candidate.code;
				best = candidate.name;
			}
		}
		LOG.log(System.Logger.Level.INFO, "Selected " + best + " for " + net.cells().size() + " cells");
		return winner;
	}

	/** Builds C source and links one function of it, or returns null. */
	static MethodHandle compile(String source, String compiler, List<String> flags,
			String function, FunctionDescriptor type, Linker.Option... options) {
		try {
			Path dir = Files.createTempDirectory("semiconductor-");
			Path input = dir.resolve("kernel.c");
			Path library = dir.resolve("kernel.so");
			try {
				Files.writeString(input, source);
				var command = new ArrayList<>(List.of(compiler, "-std=c11", "-fPIC", "-shared"));
				command.addAll(flags);
				command.addAll(List.of(input.toString(), "-o", library.toString()));
				Process process = new ProcessBuilder(command).redirectErrorStream(true)
						.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
				try {
					if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
						throw new IOException("C compiler failed or timed out");
					}
				} finally {
					if (process.isAlive()) {
						process.descendants().forEach(ProcessHandle::destroyForcibly);
						process.destroyForcibly();
					}
				}
				var symbol = SymbolLookup.libraryLookup(library, Arena.ofAuto()).findOrThrow(function);
				return Linker.nativeLinker().downcallHandle(symbol, type, options);
			} finally {
				Files.deleteIfExists(library);
				Files.deleteIfExists(input);
				Files.deleteIfExists(dir);
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		} catch (IOException | RuntimeException | LinkageError failure) {
			LOG.log(System.Logger.Level.WARNING, compiler + " unavailable: " + failure.getMessage());
		}
		return null;
	}

	int run(long[] values, Circuit.Memory[] memories, List<byte[]> roms, int cycles, long deadline, int port, int[] pixels) {
		var v = MemorySegment.ofArray(values);
		var ram = memories.length == 0 ? MemorySegment.NULL : MemorySegment.ofArray(memories[0].words);
		var rom = roms.isEmpty() ? MemorySegment.NULL : MemorySegment.ofArray(roms.getFirst());
		var frame = pixels == null ? MemorySegment.NULL : MemorySegment.ofArray(pixels);
		// Small circuits take longer batches, so that the calls cost less.
		int size = Math.clamp(65536 / values.length, 64, 4096);
		int done = 0;
		do {
			int count = Math.min(size, cycles - done);
			try {
				batch.invokeExact(v, ram, rom, frame, port, count);
			} catch (Throwable failure) {
				throw new IllegalStateException("Native simulation failed", failure);
			}
			done += count;
		} while (done < cycles && System.nanoTime() - deadline <= 0);
		return done;
	}
}
