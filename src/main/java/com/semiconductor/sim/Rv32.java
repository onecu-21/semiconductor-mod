package com.semiconductor.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Single-hart RV32IM, flat little-endian memory, no privileged mode or host syscalls.
 * Each run stops at the instruction budget, deadline or first trap. Not thread safe.
 */
public final class Rv32 {
	// PCB memory map. The last four words below the framebuffer are sampled once per tick.
	public static final int MEMORY_BYTES = 1 << 20;
	public static final int KEYS = 0xbfff0;
	public static final int GPIO_IN = 0xbfff8;
	public static final int GPIO_OUT = 0xbfffc;
	public static final int FRAMEBUFFER = 0xc0000;

	public enum Stop { RUNNING, ECALL, BREAKPOINT, ILLEGAL, FETCH_FAULT, LOAD_FAULT, STORE_FAULT, MISALIGNED }

	private final int[] x = new int[32];
	private final int[] ram;
	private int pc;
	private Stop stop = Stop.RUNNING;

	public Rv32(byte[] image, int bytes) {
		if (bytes < 4 || (bytes & 3) != 0 || image.length > bytes) {
			throw new IllegalArgumentException("invalid RV32 memory size");
		}
		ram = new int[bytes / 4];
		var words = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
		words.get(ram, 0, words.remaining());
		for (int i = image.length & ~3; i < image.length; i++) {
			ram[i >>> 2] |= (image[i] & 255) << ((i & 3) * 8);
		}
	}

	public int pc() { return pc; }
	public Stop stop() { return stop; }
	public int register(int index) { return x[index]; }

	public int word(int address) {
		if ((address & 3) != 0) throw new IllegalArgumentException("unaligned word");
		return ram[address >>> 2];
	}

	public void setWord(int address, int value) {
		if ((address & 3) != 0) throw new IllegalArgumentException("unaligned word");
		ram[address >>> 2] = value;
	}

	public void copyPixels(int address, int[] frame) {
		int start = address >>> 2;
		for (int i = 0; i < frame.length; i++) frame[i] = ram[start + i] & 0xffffff;
	}

	/** Header, x1..x31, then two RAM words per long. */
	public int stateSize() {
		return 32 + (ram.length + 1) / 2;
	}

	public void save(long[] state, int offset) {
		state[offset] = Integer.toUnsignedLong(pc) | ((long) stop.ordinal() << 32);
		for (int i = 1; i < 32; i++) state[offset + i] = x[i];
		for (int i = 0; i < ram.length; i += 2) {
			long high = i + 1 < ram.length ? (long) ram[i + 1] << 32 : 0;
			state[offset + 32 + i / 2] = high | Integer.toUnsignedLong(ram[i]);
		}
	}

	public void restore(long[] state, int offset) {
		int status = (int) (state[offset] >>> 32);
		if (status < 0 || status >= Stop.values().length || (state[offset] & 3) != 0) return;
		pc = (int) state[offset];
		stop = Stop.values()[status];
		for (int i = 1; i < 32; i++) x[i] = (int) state[offset + i];
		for (int i = 0; i < ram.length; i++) {
			ram[i] = (int) (state[offset + 32 + i / 2] >>> ((i & 1) * 32));
		}
	}

	private static int multiplyDivide(int f, int a, int b) {
		return switch (f) {
			case 0 -> a * b;
			case 1 -> (int) (((long) a * b) >>> 32);
			case 2 -> (int) (((long) a * Integer.toUnsignedLong(b)) >>> 32);
			case 3 -> (int) ((Integer.toUnsignedLong(a) * Integer.toUnsignedLong(b)) >>> 32);
			case 4 -> b == 0 ? -1 : a / b;
			case 5 -> b == 0 ? -1 : Integer.divideUnsigned(a, b);
			case 6 -> b == 0 ? a : a % b;
			default -> b == 0 ? a : Integer.remainderUnsigned(a, b);
		};
	}

	/** Number of retired instructions. On a trap PC still points at the faulting instruction. */
	public int run(int limit, long deadlineNanos) {
		if (stop != Stop.RUNNING) return 0;
		int ip = pc;
		int retired = 0;
		int[] r = x, mem = ram;
		Stop reason = Stop.ILLEGAL;
		execute: while (retired < limit) {
			if ((retired & 255) == 0 && System.nanoTime() - deadlineNanos >= 0) {
				reason = Stop.RUNNING;
				break;
			}
			if ((ip >>> 2) >= mem.length) {
				reason = Stop.FETCH_FAULT;
				break execute;
			}
			int ins = mem[ip >>> 2];
			int next = ip + 4;
			int rd = ins >>> 7 & 31;
			int f = ins >>> 12 & 7;
			int a = r[ins >>> 15 & 31];
			int b = r[ins >>> 20 & 31];
			int imm = ins >> 20;
			int value;
			switch (ins & 127) {
				case 0x37 -> value = ins & ~4095; // LUI
				case 0x17 -> value = ip + (ins & ~4095); // AUIPC
				case 0x6f -> {
					value = next;
					next = ip + ((ins >> 31 << 20) | (ins & 0xff000) | (ins >>> 9 & 0x800) | (ins >>> 20 & 0x7fe));
				}
				case 0x67 -> {
					if (f != 0) break execute;
					value = next;
					next = (a + imm) & ~1;
				}
				case 0x63 -> {
					boolean take;
					switch (f) {
						case 0 -> take = a == b;
						case 1 -> take = a != b;
						case 4 -> take = a < b;
						case 5 -> take = a >= b;
						case 6 -> take = Integer.compareUnsigned(a, b) < 0;
						case 7 -> take = Integer.compareUnsigned(a, b) >= 0;
						default -> { break execute; }
					}
					if (take) next = ip + ((ins >> 31 << 12) | (ins << 4 & 0x800) | (ins >>> 20 & 0x7e0) | (rd & 30));
					rd = 0;
					value = 0;
				}
				case 0x13, 0x33 -> {
					boolean immediate = (ins & 32) == 0;
					int funct7 = ins >>> 25;
					if (!immediate && funct7 == 1) {
						value = multiplyDivide(f, a, b);
						break;
					}
					if (immediate) b = imm;
					if ((!immediate || f == 1 || f == 5) && funct7 != 0
							&& !(funct7 == 32 && (f == 5 || f == 0 && !immediate))) break execute;
					// Java int shifts already mask the shift count to five bits.
					value = switch (f) {
						case 0 -> !immediate && funct7 == 32 ? a - b : a + b;
						case 1 -> a << b;
						case 2 -> a < b ? 1 : 0;
						case 3 -> Integer.compareUnsigned(a, b) < 0 ? 1 : 0;
						case 4 -> a ^ b;
						case 5 -> funct7 == 32 ? a >> b : a >>> b;
						case 6 -> a | b;
						default -> a & b;
					};
				}
				case 0x03, 0x23 -> {
					boolean store = (ins & 32) != 0;
					if (f > 2 && (store || f != 4 && f != 5)) break execute;
					int addr = a + (store ? (ins >> 25 << 5) | rd : imm);
					int size = 1 << (f & 3);
					if ((addr & (size - 1)) != 0) {
						reason = Stop.MISALIGNED;
						break execute;
					}
					int index = addr >>> 2;
					if (index >= mem.length) {
						reason = store ? Stop.STORE_FAULT : Stop.LOAD_FAULT;
						break execute;
					}
					int shift = (addr & 3) * 8;
					if (store) {
						int mask = (-1 >>> (32 - size * 8)) << shift;
						mem[index] = (mem[index] & ~mask) | ((b << shift) & mask);
						rd = 0;
						value = 0;
					} else {
						int data = mem[index] >>> shift;
						value = switch (f) {
							case 0 -> (byte) data;
							case 1 -> (short) data;
							case 2 -> data;
							case 4 -> data & 255;
							default -> data & 65535;
						};
					}
				}
				case 0x0f -> {
					if (f != 0) break execute;
					rd = 0; // FENCE: single hart, no pending writes
					value = 0;
				}
				case 0x73 -> {
					if (ins == 0x73) reason = Stop.ECALL;
					if (ins == 0x100073) reason = Stop.BREAKPOINT;
					break execute;
				}
				default -> { break execute; }
			}
			if ((next & 3) != 0) {
				reason = Stop.MISALIGNED;
				break execute;
			}
			if (rd != 0) r[rd] = value;
			ip = next;
			retired++;
		}
		pc = ip;
		if (retired < limit) stop = reason;
		return retired;
	}
}
