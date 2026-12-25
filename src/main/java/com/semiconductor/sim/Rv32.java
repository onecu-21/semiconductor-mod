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
	/** A program image ends below the device words that start here. */
	public static final int IMAGE_LIMIT = 0xbffe0;
	/** A store here ends the CPU's turn until the next tick. */
	public static final int YIELD = 0xbffe8;
	/** Game time in milliseconds, advanced by 50 each tick the board runs. */
	public static final int MILLIS = 0xbffec;
	public static final int KEYS = 0xbfff0;
	public static final int GPIO_IN = 0xbfff8;
	public static final int GPIO_OUT = 0xbfffc;
	public static final int FRAMEBUFFER = 0xc0000;

	public enum Stop { RUNNING, ECALL, BREAKPOINT, ILLEGAL, FETCH_FAULT, LOAD_FAULT, STORE_FAULT, MISALIGNED }

	/** The address space a chip may ask for, and how much of it one CPU can actually fill. */
	public static final long MAX_ADDRESS_BYTES = 1L << 31;
	public static final int MAX_USED_BYTES = 1 << 28;
	/** RAM is allocated in pages of 64 KiB, on the first write. */
	private static final int PAGE_BITS = 14;
	private static final int PAGE_WORDS = 1 << PAGE_BITS;
	private static final int MAX_PAGES = MAX_USED_BYTES / (PAGE_WORDS * 4);
	private static final int HEADER = 33;

	private final int[] x = new int[32];
	private final int[][] pages;
	private final int words;
	private int used;
	private int pc;
	private Stop stop = Stop.RUNNING;

	public Rv32(byte[] image, long bytes) {
		if (bytes < 4 || bytes > MAX_ADDRESS_BYTES || (bytes & 3) != 0 || image.length > bytes) {
			throw new IllegalArgumentException("invalid RV32 memory size");
		}
		words = (int) (bytes / 4);
		pages = new int[(words + PAGE_WORDS - 1) >>> PAGE_BITS][];
		load(0, image);
	}

	/** Copies bytes to a word aligned address. */
	public void load(int address, byte[] data) {
		if ((address & 3) != 0 || (address >>> 2) + (data.length + 3L) / 4 > words) {
			throw new IllegalArgumentException("data does not fit in RAM");
		}
		var buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < data.length; i += 4) {
			int value = 0;
			if (i + 4 <= data.length) {
				value = buffer.getInt(i);
			} else {
				for (int k = i; k < data.length; k++) value |= (data[k] & 255) << ((k - i) * 8);
			}
			setWord(address + i, value);
		}
	}

	/** The page for writing, or null when the CPU has filled its share. */
	private int[] page(int number) {
		int[] page = pages[number];
		if (page == null && used < MAX_PAGES) {
			used++;
			page = pages[number] = new int[PAGE_WORDS];
		}
		return page;
	}

	public int pc() { return pc; }
	public Stop stop() { return stop; }
	public int register(int index) { return x[index]; }

	public int word(int address) {
		int index = index(address);
		int[] page = pages[index >>> PAGE_BITS];
		return page == null ? 0 : page[index & PAGE_WORDS - 1];
	}

	public void setWord(int address, int value) {
		int index = index(address);
		int[] page = page(index >>> PAGE_BITS);
		if (page == null) throw new IllegalStateException("RV32 memory limit reached");
		page[index & PAGE_WORDS - 1] = value;
	}

	private int index(int address) {
		if ((address & 3) != 0 || address >>> 2 >= words) throw new IllegalArgumentException("bad word address");
		return address >>> 2;
	}

	public void copyPixels(int address, int[] frame) {
		for (int i = 0; i < frame.length; i++) frame[i] = word(address + i * 4) & 0xffffff;
	}

	/** Header, x1..x31, page count, then each allocated page as its number and two words per long. */
	public int stateSize() {
		return HEADER + used * (1 + PAGE_WORDS / 2);
	}

	public void save(long[] state, int offset) {
		state[offset] = Integer.toUnsignedLong(pc) | ((long) stop.ordinal() << 32);
		for (int i = 1; i < 32; i++) state[offset + i] = x[i];
		state[offset + 32] = used;
		int at = offset + HEADER;
		for (int number = 0; number < pages.length; number++) {
			int[] page = pages[number];
			if (page == null) continue;
			state[at++] = number;
			for (int i = 0; i < PAGE_WORDS; i += 2) {
				state[at++] = (long) page[i + 1] << 32 | Integer.toUnsignedLong(page[i]);
			}
		}
	}

	/** Length of the state saved at the offset, or -1 if it does not fit this CPU. */
	public int savedSize(long[] state, int offset) {
		if (offset < 0 || offset > state.length - HEADER) return -1;
		long status = state[offset] >>> 32;
		long count = state[offset + 32];
		if (status >= Stop.values().length || (state[offset] & 3) != 0
				|| count < 0 || count > Math.min(MAX_PAGES, pages.length)) return -1;
		long size = HEADER + count * (1 + PAGE_WORDS / 2);
		if (size > state.length - offset) return -1;
		long last = -1;
		for (int i = 0; i < count; i++) {
			long number = state[offset + HEADER + i * (1 + PAGE_WORDS / 2)];
			if (number <= last || number >= pages.length) return -1;
			last = number;
		}
		return (int) size;
	}

	public void restore(long[] state, int offset) {
		if (savedSize(state, offset) < 0) return;
		pc = (int) state[offset];
		stop = Stop.values()[(int) (state[offset] >>> 32)];
		for (int i = 1; i < 32; i++) x[i] = (int) state[offset + i];
		java.util.Arrays.fill(pages, null);
		used = (int) state[offset + 32];
		int at = offset + HEADER;
		for (int n = 0; n < used; n++) {
			int[] page = pages[(int) state[at++]] = new int[PAGE_WORDS];
			for (int i = 0; i < PAGE_WORDS; i += 2) {
				long pair = state[at++];
				page[i] = (int) pair;
				page[i + 1] = (int) (pair >>> 32);
			}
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
		int[] r = x;
		int[][] mem = pages;
		int[] code = null;
		int codePage = -1, size = words;
		Stop reason = Stop.ILLEGAL;
		execute: while (retired < limit) {
			if ((retired & 255) == 0 && System.nanoTime() - deadlineNanos >= 0) {
				reason = Stop.RUNNING;
				break;
			}
			int at = ip >>> 2;
			if (at >= size) {
				reason = Stop.FETCH_FAULT;
				break execute;
			}
			if (at >>> PAGE_BITS != codePage) {
				codePage = at >>> PAGE_BITS;
				code = mem[codePage];
				if (code == null) {
					reason = Stop.ILLEGAL; // never written, so all zeros
					break execute;
				}
			}
			int ins = code[at & PAGE_WORDS - 1];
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
					int width = 1 << (f & 3);
					if ((addr & (width - 1)) != 0) {
						reason = Stop.MISALIGNED;
						break execute;
					}
					int index = addr >>> 2;
					if (index >= size) {
						reason = store ? Stop.STORE_FAULT : Stop.LOAD_FAULT;
						break execute;
					}
					int shift = (addr & 3) * 8;
					if (store) {
						int mask = (-1 >>> (32 - width * 8)) << shift;
						int[] page = mem[index >>> PAGE_BITS];
						if (page == null) {
							page = page(index >>> PAGE_BITS);
							if (page == null) {
								reason = Stop.STORE_FAULT;
								break execute;
							}
						}
						int slot = index & PAGE_WORDS - 1;
						page[slot] = (page[slot] & ~mask) | ((b << shift) & mask);
						if (addr == YIELD) limit = retired + 1;
						rd = 0;
						value = 0;
					} else {
						int[] page = mem[index >>> PAGE_BITS];
						int data = page == null ? 0 : page[index & PAGE_WORDS - 1] >>> shift;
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
