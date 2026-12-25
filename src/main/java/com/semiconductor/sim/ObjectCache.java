package com.semiconductor.sim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.stream.Collectors;

/** Machine code compiled on this computer, kept between game sessions. Chip files never reach it. */
final class ObjectCache {
	private static final System.Logger LOG = System.getLogger(ObjectCache.class.getName());
	private static final int MAX_FILES = 256;
	private static final int DIGEST = 32;

	private ObjectCache() {}

	/** The entry for this exact source, compiler and CPU. Native code must not follow a home directory to another CPU. */
	static Path entry(Path clang, String[] flags, String source) throws IOException {
		String cpu;
		try (var lines = Files.lines(Path.of("/proc/cpuinfo"))) {
			cpu = lines.filter(l -> l.matches("(model name|flags|Features|CPU (implementer|variant|part))\\s*:.*"))
					.distinct().sorted().collect(Collectors.joining("\n"));
		}
		if (cpu.isEmpty()) throw new IOException("cannot identify the CPU");
		String key = "sc-object-v1\n" + System.getProperty("os.arch") + "\n" + cpu + "\n" + clang.toRealPath()
				+ "\n" + Files.getLastModifiedTime(clang) + "\n" + Files.size(clang)
				+ "\n" + String.join(" ", flags) + "\n" + source;
		return Path.of(System.getProperty("user.home"), ".cache", "semiconductor", "objects",
				HexFormat.of().formatHex(ChipLlvm.digest(key.getBytes(StandardCharsets.UTF_8))));
	}

	/** Returns null for a missing, truncated or damaged entry. */
	static byte[] load(Path entry) {
		try {
			if (!Files.isRegularFile(entry) || Files.size(entry) > DIGEST + LlvmJit.MAX_BITCODE) return null;
			byte[] file = Files.readAllBytes(entry);
			if (file.length <= DIGEST) return null;
			byte[] object = Arrays.copyOfRange(file, DIGEST, file.length);
			if (!Arrays.equals(Arrays.copyOf(file, DIGEST), ChipLlvm.digest(object))) return null;
			try {
				Files.setLastModifiedTime(entry, FileTime.fromMillis(System.currentTimeMillis()));
			} catch (IOException ignored) {
				// Only the eviction order depends on the time.
			}
			return object;
		} catch (IOException e) {
			return null;
		}
	}

	static void store(Path entry, byte[] object) {
		try {
			Path dir = Files.createDirectories(entry.getParent());
			Path temp = Files.createTempFile(dir, "new-", ".tmp");
			try {
				byte[] file = Arrays.copyOf(ChipLlvm.digest(object), DIGEST + object.length);
				System.arraycopy(object, 0, file, DIGEST, object.length);
				Files.write(temp, file);
				// Another game instance may read or write the same entry.
				Files.move(temp, entry, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} finally {
				Files.deleteIfExists(temp);
			}
			prune(dir);
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Cannot cache compiled circuit: " + e.getMessage());
		}
	}

	private static void prune(Path dir) throws IOException {
		record Entry(Path path, long time) {}
		try (var files = Files.list(dir)) {
			var old = files.map(p -> new Entry(p, p.toFile().lastModified()))
					.sorted(Comparator.comparingLong(Entry::time).reversed()).skip(MAX_FILES).toList();
			for (Entry e : old) Files.deleteIfExists(e.path);
		}
	}
}
