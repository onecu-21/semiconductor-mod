package com.semiconductor.sim;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "semiconductor.jit", matches = "true")
class BitcodeTest {
	@Test
	void mismatchedModuleNeverReachesOrc() throws Exception {
		String dir = new String(LlvmJit.pipe(new byte[0], 16384, "llvm-config", "--bindir"), StandardCharsets.UTF_8).strip();
		byte[] invalid = {66, 67, (byte) 0xc0, (byte) 0xde};
		Path clang = Path.of(dir, "clang");
		byte[] verified = ChipLlvm.verified(clang, "void simulate(void) {}", invalid);
		assertTrue(verified.length > invalid.length);
		assertArrayEquals(verified, ChipLlvm.verified(clang, "void simulate(void) {}", verified));
	}
}
