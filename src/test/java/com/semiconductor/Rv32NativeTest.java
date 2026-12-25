package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.semiconductor.sim.Rv32;

/** Runs the same programs on Java and in C, and compares everything a saved world holds. */
@EnabledIfSystemProperty(named = "semiconductor.aot", matches = "true")
class Rv32NativeTest {
	private static final int[] OPCODES = {0x37, 0x17, 0x6f, 0x67, 0x63, 0x63, 0x13, 0x13, 0x13, 0x33, 0x33, 0x33, 0x33,
			0x03, 0x03, 0x23, 0x23, 0x23, 0x2f, 0x0f, 0x73};
	private static final int[] CSRS = {0x300, 0x301, 0x304, 0x305, 0x340, 0x341, 0x342, 0x343, 0x344, 0xc00, 0xc01, 0xc80, 0xc81};

	private static byte[] bytes(int[] words) {
		var image = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
		image.asIntBuffer().put(words);
		return image.array();
	}

	/** Mostly valid instructions with short jumps, and registers that often hold usable addresses. */
	private static byte[] program(Random random, int base) {
		int[] code = new int[2048];
		for (int i = 0; i < code.length; i++) {
			int opcode = OPCODES[random.nextInt(OPCODES.length)];
			int ins = random.nextInt() & ~127 | opcode;
			switch (opcode) {
				case 0x37 -> ins = ins & 0xfff | (random.nextInt(4) == 0 ? 0x10000000 + (random.nextInt(4) * 0x1004000) : base + (random.nextInt(32) << 12));
				case 0x33 -> ins = ins & 0x01ffffff | new int[] {0, 0, 2, 64}[random.nextInt(4)] << 24;
				case 0x6f -> ins = ins & 0xfff | random.nextInt(32) << 23;
				case 0x63 -> ins = ins & 0x01fff07f | random.nextInt(4) << 25 | random.nextInt(8) << 9;
				case 0x2f -> ins = ins & ~0x7000 | 0x2000;
				case 0x73 -> ins = switch (random.nextInt(8)) {
					case 0 -> 0x73;
					case 1 -> 0x30200073;
					case 2 -> 0x10500073;
					default -> ins & 0xfffff | CSRS[random.nextInt(CSRS.length)] << 20;
				};
				default -> { }
			}
			code[i] = ins;
		}
		return bytes(code);
	}

	private static long[] state(Rv32 cpu) {
		long[] state = new long[cpu.stateSize()];
		cpu.save(state, 0);
		return state;
	}

	private static void compare(Rv32 java, Rv32 c, int ticks, String what) {
		c.accelerate();
		assertTrue(c.awaitNative(), "no native code");
		long far = System.nanoTime() + 60_000_000_000L;
		for (int i = 0; i < ticks; i++) {
			byte[] typed = {(byte) ('a' + i), '\r'};
			java.type(typed);
			c.type(typed);
			assertEquals(java.run(3000 + i, far), c.run(3000 + i, far), what);
			assertArrayEquals(java.drain(), c.drain(), what);
			assertArrayEquals(state(java), state(c), what);
		}
	}

	@Test
	void hotLoopsAgreeAcrossPartialBatches() {
		// addi x1,x1,7; op x2,x1,...; xor x1,x1,x2; j -12
		// Each run crosses the native compilation threshold and ends at a different PC.
		for (int op : new int[]{0x00108133, 0x40108133, 0x02108133, 0x00d09113, 0x4110d113,
				0x0110d113, 0xfff0c113, 0x0550e113, 0x0ff0f113, 0x00000117, 0x00c0e113}) {
			byte[] image = bytes(new int[]{0x00708093, op, 0x0020c0b3, 0xff5ff06f});
			compare(new Rv32(image, 1 << 20), new Rv32(image, 1 << 20), 4, "hot " + op);
			compare(Rv32.linux(image, "", 1 << 20), Rv32.linux(image, "", 1 << 20), 4, "hot Linux " + op);
		}
	}

	@Test
	void supervisorBootAndSerialAgree() {
		byte[] image = SimulationTest.chip("sv32").firmware().program();
		compare(Rv32.sv32(image, "", 4 << 20), Rv32.sv32(image, "", 4 << 20), 4, "Sv32");
	}

	@Test
	void randomProgramsAgree() {
		for (int seed = 0; seed < 500; seed++) {
			var random = new Random(seed);
			byte[] bare = program(random, 0);
			compare(new Rv32(bare, 1 << 20), new Rv32(bare, 1 << 20), 4, "bare " + seed);
			byte[] kernel = program(random, Rv32.LINUX_BASE);
			compare(Rv32.linux(kernel, "", 1 << 20), Rv32.linux(kernel, "", 1 << 20), 4, "linux " + seed);
		}
	}

	@Test
	void nativeStateMovesBackToJava() {
		byte[] image = program(new Random(5), Rv32.LINUX_BASE);
		Rv32 c = Rv32.linux(image, "", 1 << 20);
		compare(Rv32.linux(image, "", 1 << 20), c, 2, "start");
		c.setWord(Rv32.LINUX_BASE + 0x80000, 42);
		Rv32 java = Rv32.linux(image, "", 1 << 20);
		java.restore(state(c), 0);
		assertEquals(42, java.word(Rv32.LINUX_BASE + 0x80000));
		// The native CPU restores into Java pages, then moves out again.
		c.restore(state(java), 0);
		compare(java, c, 2, "restored");
	}

	@Test
	void memoryLimitFaults() {
		// Store to every 64 KiB until something stops it: sw x0,0(x1); add x1,x1,x2; jal x0,-8.
		byte[] image = bytes(new int[] {0x00010137, 0x0000a023, 0x002080b3, 0xff9ff06f});
		Rv32 java = new Rv32(image, Rv32.MAX_ADDRESS_BYTES);
		Rv32 c = new Rv32(image, Rv32.MAX_ADDRESS_BYTES);
		c.accelerate();
		assertTrue(c.awaitNative());
		long far = System.nanoTime() + 60_000_000_000L;
		assertEquals(java.run(1_000_000, far), c.run(1_000_000, far));
		assertEquals(Rv32.Stop.STORE_FAULT, c.stop());
		assertEquals(Rv32.MAX_USED_BYTES, c.register(1));
		assertEquals(java.stateSize(), c.stateSize());
	}
}
