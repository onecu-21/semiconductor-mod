package com.semiconductor.sim;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Sv32Test {
	private static Rv32 machine() {
		var c = Rv32.sv32(new byte[0], "", 4 << 20);
		c.satp = 0x80080001;
		c.setWord(0x80001800, 0x2000000f);
		c.setWord(0x80001400, 0x20000801);
		c.mtvec = 0x80000100;
		return c;
	}

	@Test
	void pageSizeAndPermissions() {
		var c = machine();
		assertEquals(0x803ffffc, Sv32.translate(c, 0x803ffffc, Sv32.EXEC));
		c.setWord(0x80001800, 0x2000040f); // misaligned superpage
		assertEquals(-1, Sv32.translate(c, 0x80000000, Sv32.EXEC));
		c.setWord(0x80002000, 0x20000c19); // user execute only
		assertEquals(-1, Sv32.translate(c, 0x40000000, Sv32.READ));
		c.mstatus = 3 << 18; // SUM and MXR
		assertEquals(0x80003004, Sv32.translate(c, 0x40000004, Sv32.READ));
		assertEquals(-1, Sv32.translate(c, 0x40000000, Sv32.EXEC));
		c.mode = 0;
		assertEquals(0x80003000, Sv32.translate(c, 0x40000000, Sv32.EXEC));
		c.setWord(0x80002000, 0x20000c07);
		assertEquals(-1, Sv32.translate(c, 0x40000000, Sv32.READ));
		c.setWord(0x80002000, 0x60000c17); // >32-bit PA must not wrap into DRAM
		assertEquals(-1, Sv32.translate(c, 0x40000000, Sv32.READ));
	}

	@Test
	void faultsReportVirtualAddress() {
		for (int cause : new int[]{12, 13, 15}) {
			var c = machine();
			c.x[1] = 0x40000000;
			c.setWord(c.pc, cause == 13 ? 0x0000a103 : 0x0020a023);
			if (cause == 12) c.pc = c.x[1];
			if (cause == 15) c.setWord(0x80002000, 0x20000c03);
			int pc = c.pc;
			assertEquals(1, c.run(1, Long.MAX_VALUE));
			assertEquals(cause, c.mcause);
			assertEquals(c.x[1], c.mtval);
			assertEquals(pc, c.mepc);
			assertEquals(c.mtvec, c.pc);
		}
	}
}
