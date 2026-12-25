package com.semiconductor.sim;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Clang emits an object file on a pipe. LLVM ORC links it into one isolated JIT per cached circuit. */
final class LlvmJit {
	private static final System.Logger LOG = System.getLogger(LlvmJit.class.getName());
	static final int MAX_BITCODE = 16 << 20;
	private static final String[] FLAGS = {"-x", "c", "-std=c11", "-ffreestanding", "-O3", "-march=native",
			"-fPIC", "-fno-asynchronous-unwind-tables", "-c", "-", "-o", "-"};
	// Discovery starts pipe workers, which must be able to enter this class immediately.
	private static final class Holder {
		static final LlvmJit INSTANCE = discover();
	}

	private final Path clang;
	private final SymbolLookup llvm;
	private final MethodHandle create, dispose, mainDylib, add, addObject, lookup, consumeError;
	private final MethodHandle newContext, context, freeContext, newBuffer, freeBuffer, parse, wrap;

	private static LlvmJit discover() {
		try {
			String[] paths = new String(pipe(new byte[0], 16384, "llvm-config", "--bindir", "--libdir"),
					StandardCharsets.UTF_8).lines().toArray(String[]::new);
			if (paths.length != 2) throw new IOException("invalid llvm-config output");
			return new LlvmJit(Path.of(paths[0], "clang"), Path.of(paths[1], "libLLVM.so"));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Throwable e) {
			LOG.log(System.Logger.Level.WARNING, "LLVM JIT unavailable", e);
		}
		return null;
	}

	private LlvmJit(Path clang, Path library) throws Throwable {
		this.clang = clang;
		String target = switch (System.getProperty("os.arch")) {
			case "amd64", "x86_64" -> "X86";
			case "aarch64" -> "AArch64";
			default -> throw new IOException("unsupported LLVM target");
		};
		llvm = SymbolLookup.libraryLookup(library, Arena.global());
		for (String part : new String[]{"TargetInfo", "Target", "TargetMC", "AsmPrinter", "AsmParser"}) {
			bind("LLVMInitialize" + target + part, null).invokeExact();
		}
		create = bind("LLVMOrcCreateLLJIT", ADDRESS, ADDRESS, ADDRESS);
		dispose = bind("LLVMOrcDisposeLLJIT", ADDRESS, ADDRESS);
		mainDylib = bind("LLVMOrcLLJITGetMainJITDylib", ADDRESS, ADDRESS);
		add = bind("LLVMOrcLLJITAddLLVMIRModule", ADDRESS, ADDRESS, ADDRESS, ADDRESS);
		addObject = bind("LLVMOrcLLJITAddObjectFile", ADDRESS, ADDRESS, ADDRESS, ADDRESS);
		lookup = bind("LLVMOrcLLJITLookup", ADDRESS, ADDRESS, ADDRESS, ADDRESS);
		consumeError = bind("LLVMConsumeError", null, ADDRESS);
		newContext = bind("LLVMOrcCreateNewThreadSafeContext", ADDRESS);
		context = bind("LLVMOrcThreadSafeContextGetContext", ADDRESS, ADDRESS);
		freeContext = bind("LLVMOrcDisposeThreadSafeContext", null, ADDRESS);
		newBuffer = bind("LLVMCreateMemoryBufferWithMemoryRangeCopy", ADDRESS, ADDRESS, JAVA_LONG, ADDRESS);
		freeBuffer = bind("LLVMDisposeMemoryBuffer", null, ADDRESS);
		parse = bind("LLVMParseBitcodeInContext2", JAVA_INT, ADDRESS, ADDRESS, ADDRESS);
		wrap = bind("LLVMOrcCreateNewThreadSafeModule", ADDRESS, ADDRESS, ADDRESS);
	}

	private MethodHandle bind(String name, MemoryLayout result, MemoryLayout... args) {
		var type = result == null ? FunctionDescriptor.ofVoid(args) : FunctionDescriptor.of(result, args);
		return Linker.nativeLinker().downcallHandle(llvm.findOrThrow(name), type);
	}

	// Drain stdout concurrently so neither end of the pipe can stall the compiler worker.
	static byte[] pipe(byte[] input, int limit, String... args) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
		byte[][] output = new byte[1][];
		Thread writer = Thread.startVirtualThread(() -> {
			try (var stream = process.getOutputStream()) {
				stream.write(input);
			} catch (IOException e) {
				process.destroyForcibly();
			}
		});
		Thread reader = Thread.startVirtualThread(() -> {
			try (var stream = process.getInputStream()) {
				output[0] = stream.readNBytes(limit + 1);
			} catch (IOException e) {
				process.destroyForcibly();
			}
		});
		try {
			if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IOException(args[0] + " timed out");
			writer.join();
			reader.join();
			if (process.exitValue() != 0 || output[0] == null || output[0].length == 0 || output[0].length > limit)
				throw new IOException(args[0] + " failed or exceeded the output limit");
			return output[0];
		} finally {
			if (process.isAlive()) {
				process.descendants().forEach(ProcessHandle::destroyForcibly);
				process.destroyForcibly();
			}
		}
	}

	static MethodHandle compile(String source, byte[] supplied, FunctionDescriptor signature) {
		LlvmJit jit = Holder.INSTANCE;
		if (jit == null) return null;
		try {
			return jit.nativeObject(source, signature);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		} catch (Throwable e) {
			LOG.log(System.Logger.Level.WARNING, "LLVM circuit compilation failed", e);
		}
		if (supplied == null) return null;
		// Portable bitcode lacks this CPU's instructions, so it is only the second choice.
		try {
			byte[] ir = ChipLlvm.verified(jit.clang, source, supplied);
			return jit.link(ir, true, signature);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Throwable e) {
			LOG.log(System.Logger.Level.WARNING, "Packaged bitcode failed", e);
		}
		return null;
	}

	private MethodHandle nativeObject(String source, FunctionDescriptor signature) throws Throwable {
		Path entry = null;
		try {
			entry = ObjectCache.entry(clang, FLAGS, source);
			byte[] object = ObjectCache.load(entry);
			if (object != null) {
				var handle = link(object, false, signature);
				LOG.log(System.Logger.Level.INFO, "Using cached machine code");
				return handle;
			}
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Compiled circuit cache skipped: " + e.getMessage());
		}
		String[] command = new String[FLAGS.length + 1];
		command[0] = clang.toString();
		System.arraycopy(FLAGS, 0, command, 1, FLAGS.length);
		byte[] object = pipe(source.getBytes(StandardCharsets.UTF_8), MAX_BITCODE, command);
		var handle = link(object, false, signature);
		if (entry != null) ObjectCache.store(entry, object);
		return handle;
	}

	private void check(MemorySegment error) throws Throwable {
		if (!error.equals(MemorySegment.NULL)) {
			consumeError.invokeExact(error);
			throw new IOException("ORC failed to compile or link simulate");
		}
	}

	private void release(MemorySegment jit) {
		try {
			check((MemorySegment) dispose.invokeExact(jit));
		} catch (Throwable e) {
			LOG.log(System.Logger.Level.WARNING, "Cannot release LLVM circuit", e);
		}
	}

	private void addBitcode(MemorySegment jit, MemorySegment dylib, MemorySegment buffer, MemorySegment out) throws Throwable {
		var ctx = (MemorySegment) newContext.invokeExact();
		try {
			try {
				var raw = (MemorySegment) context.invokeExact(ctx);
				if ((int) parse.invokeExact(raw, buffer, out) != 0) throw new IOException("invalid LLVM bitcode");
			} finally {
				freeBuffer.invokeExact(buffer);
			}
			var module = (MemorySegment) wrap.invokeExact(out.get(ADDRESS, 0), ctx);
			// ORC takes ownership of the module even on error.
			check((MemorySegment) add.invokeExact(jit, dylib, module));
		} finally {
			freeContext.invokeExact(ctx);
		}
	}

	private MethodHandle link(byte[] code, boolean bitcode, FunctionDescriptor signature) throws Throwable {
		try (Arena local = Arena.ofConfined()) {
			var out = local.allocate(ADDRESS);
			var name = local.allocateFrom("simulate");
			check((MemorySegment) create.invokeExact(out, MemorySegment.NULL));
			var jit = out.get(ADDRESS, 0);
			boolean transferred = false;
			try {
				var dylib = (MemorySegment) mainDylib.invokeExact(jit);
				var buffer = (MemorySegment) newBuffer.invokeExact(local.allocateFrom(JAVA_BYTE, code), (long) code.length, name);
				if (bitcode) addBitcode(jit, dylib, buffer, out);
				// ORC takes ownership of the buffer even on error.
				else check((MemorySegment) addObject.invokeExact(jit, dylib, buffer));
				check((MemorySegment) lookup.invokeExact(jit, out, name));
				// The downcall retains the symbol's scope until the last cache/board reference dies.
				var symbol = out.get(ADDRESS, 0).reinterpret(1, Arena.ofAuto(), ignored -> release(jit));
				transferred = true;
				return Linker.nativeLinker().downcallHandle(symbol, signature, Linker.Option.critical(true));
			} finally {
				if (!transferred) release(jit);
			}
		}
	}
}
