package com.semiconductor.sim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/** Offline entry point for chipc. Only compiler output produced here may be trusted locally. */
public final class ChipLlvm {
	private static final System.Logger LOG = System.getLogger(ChipLlvm.class.getName());

	public static void main(String[] args) throws IOException, InterruptedException {
		if (args.length != 4) throw new IllegalArgumentException("expected input.json output.bc top clock");
		var net = Netlist.parse(Files.readString(Path.of(args[0])), args[2]);
		int[] clocks = args[3].isEmpty() ? new int[0] : net.port(args[3]).bits();
		var builder = new Circuit.Builder(net, clocks);
		if (builder.memories.size() > 1 || builder.slots > 8192 || !builder.roms.isEmpty())
			throw new SimException("LLVM chips support one RAM and up to 8192 slots");
		String source = NativeSource.generate(builder);
		if (source == null) throw new SimException("this circuit cannot be lowered to LLVM");
		String dir = new String(LlvmJit.pipe(new byte[0], 16384, "llvm-config", "--bindir"), StandardCharsets.UTF_8).strip();
		Path clang = Path.of(dir, "clang");
		byte[] ir = emit(clang, source);
		Files.write(Path.of(args[1]), ir);
		// Never accept a receipt from a chip. This directory belongs to the local compiler user.
		try {
			Path path = receipt(clang, source);
			Files.createDirectories(path.getParent());
			Files.write(path, digest(ir), LinkOption.NOFOLLOW_LINKS,
					StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Game will verify bitcode with Clang: " + e.getMessage());
		}
	}

	private static byte[] digest(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes);
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}

	private static Path receipt(Path clang, String source) throws IOException {
		String key = "sc-llvm-v1\n" + System.getProperty("os.arch") + "\n" + clang.toRealPath()
				+ "\n" + Files.getLastModifiedTime(clang) + "\n" + source;
		return Path.of(System.getProperty("user.home"), ".cache", "semiconductor", "llvm",
				HexFormat.of().formatHex(digest(key.getBytes(StandardCharsets.UTF_8))));
	}

	private static byte[] emit(Path clang, String source) throws IOException, InterruptedException {
		return LlvmJit.pipe(source.getBytes(StandardCharsets.UTF_8), LlvmJit.MAX_BITCODE, clang.toString(),
				"-x", "c", "-std=c11", "-ffreestanding", "-O3", "-emit-llvm", "-c", "-", "-o", "-");
	}

	/** Match both the validated circuit's generated source and the exact LLVM bytes before parsing. */
	static byte[] verified(Path clang, String source, byte[] supplied) throws IOException, InterruptedException {
		byte[] copy = supplied.clone();
		try (var in = Files.newInputStream(receipt(clang, source))) {
			if (Arrays.equals(in.readNBytes(33), digest(copy))) {
				LOG.log(System.Logger.Level.INFO, "Using locally built simulate.bc");
				return copy;
			}
		} catch (IOException ignored) {
			// A remote player or another toolchain produced this file.
		}
		byte[] local = emit(clang, source);
		if (Arrays.equals(copy, local)) {
			LOG.log(System.Logger.Level.INFO, "Verified simulate.bc against local Clang output");
			return copy;
		}
		LOG.log(System.Logger.Level.WARNING, "Ignoring mismatched simulate.bc, using local bitcode");
		return local;
	}
}
