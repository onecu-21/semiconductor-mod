package com.semiconductor.sim;

/** Single-hart Sv32. No cached translations, so SFENCE.VMA needs no invalidation. */
final class Sv32 {
	static final int READ = 2, WRITE = 4, EXEC = 8;
	private static final int USER = 16, ACCESSED = 64, DIRTY = 128;
	private static final int SUM = 1 << 18, MXR = 1 << 19;

	/** Single-hart SBI base and timer calls, plus the legacy early console. */
	static void sbi(Rv32 cpu) {
		int[] x = cpu.x;
		int ext = x[17], fn = x[16], arg = x[10];
		int error = 0, value = 0;
		if (ext == 1) cpu.deviceWrite(0x10000000, arg);
		else if (ext == 2) error = cpu.input.isEmpty() ? -1 : cpu.deviceRead(0x10000000);
		else if (ext == 8) cpu.stop = Rv32.Stop.POWER_OFF;
		else if (ext == 0 || ext == 0x54494d45 && fn == 0) {
			cpu.mtimecmp = (long) x[11] << 32 | Integer.toUnsignedLong(arg);
			cpu.mip &= ~32;
		} else if (ext == 0x10 && fn >= 0 && fn <= 6) {
			if (fn == 0) value = 2; // SBI v0.2
			if (fn == 3 && (arg == 0x10 || arg == 0x54494d45)) value = 1;
		} else error = -2;
		x[10] = error;
		if (Integer.compareUnsigned(ext, 8) > 0) x[11] = value;
	}

	// -1 is outside both the PCB DRAM and device regions. Never truncate a 34-bit PPN.
	static int translate(Rv32 cpu, int va, int access) {
		int ppn = cpu.satp & 0x3fffff;
		for (int shift = 22; shift >= 12; shift -= 10) {
			if (ppn >= 1 << 20) return -1;
			int p = (ppn << 12) | ((va >>> shift & 1023) << 2);
			if ((p - cpu.base >>> 2) >= cpu.words) return -1;
			int entry = cpu.word(p);
			if ((entry & 1) == 0 || (entry & 6) == WRITE) return -1;
			ppn = entry >>> 10;
			if ((entry & (READ | EXEC)) == 0) {
				if ((entry & (USER | ACCESSED | DIRTY)) != 0) return -1;
				continue;
			}
			if (ppn >= 1 << 20 || shift == 22 && (ppn & 1023) != 0) return -1;
			if ((entry & USER) != 0) {
				if (cpu.mode != 0 && (access == EXEC || (cpu.mstatus & SUM) == 0)) return -1;
			} else if (cpu.mode == 0) return -1;
			if ((entry & access) == 0 && !(access == READ && (cpu.mstatus & MXR) != 0 && (entry & EXEC) != 0)) return -1;
			int updated = entry | ACCESSED | (access == WRITE ? DIRTY : 0);
			if (updated != entry) cpu.setWord(p, updated);
			return (ppn << 12) | (va & ((1 << shift) - 1));
		}
		return -1;
	}
}
