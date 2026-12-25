package com.semiconductor.sim;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.*;

import java.lang.foreign.FunctionDescriptor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

class ObjectCacheTest {
	@Test
	void damagedEntriesAreMisses(@TempDir Path dir) throws Exception {
		Path entry = dir.resolve("objects/entry");
		assertNull(ObjectCache.load(entry));
		byte[] object = "machine code".getBytes(StandardCharsets.UTF_8);
		ObjectCache.store(entry, object);
		assertArrayEquals(object, ObjectCache.load(entry));
		byte[] file = Files.readAllBytes(entry);
		file[file.length - 1] ^= 1;
		Files.write(entry, file);
		assertNull(ObjectCache.load(entry));
		Files.write(entry, java.util.Arrays.copyOf(file, 10));
		assertNull(ObjectCache.load(entry));
	}

	@Test
	void oldEntriesAreEvicted(@TempDir Path dir) throws Exception {
		for (int i = 0; i < 260; i++) {
			Path old = Files.write(dir.resolve("old" + i), new byte[40]);
			assertTrue(old.toFile().setLastModified(1_000_000L + i * 1000L));
		}
		ObjectCache.store(dir.resolve("newest"), new byte[]{1});
		try (var files = Files.list(dir)) {
			assertEquals(256, files.count());
		}
		assertNotNull(ObjectCache.load(dir.resolve("newest")));
		assertFalse(Files.exists(dir.resolve("old0")));
	}

	@Test
	@EnabledIfSystemProperty(named = "semiconductor.jit", matches = "true")
	void cachedObjectRunsAndDamageRecompiles() throws Throwable {
		Path dir = Path.of(System.getProperty("user.home"), ".cache", "semiconductor", "objects");
		String source = "int simulate(int x) { return x * 3 + " + (System.nanoTime() & 0xffff) + "; }";
		var type = FunctionDescriptor.of(JAVA_INT, JAVA_INT);
		var before = names(dir);
		int expected = (int) LlvmJit.compile(source, null, type).invokeExact(5);
		var added = names(dir);
		added.removeAll(before);
		assertEquals(1, added.size());
		Path entry = dir.resolve(added.iterator().next());
		byte[] stored = Files.readAllBytes(entry);
		assertEquals(expected, (int) LlvmJit.compile(source, null, type).invokeExact(5));
		Files.write(entry, new byte[100]);
		assertEquals(expected, (int) LlvmJit.compile(source, null, type).invokeExact(5));
		assertArrayEquals(stored, Files.readAllBytes(entry));
	}

	private static java.util.Set<String> names(Path dir) throws Exception {
		if (!Files.exists(dir)) return new java.util.HashSet<>();
		try (var files = Files.list(dir)) {
			return files.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
		}
	}
}
