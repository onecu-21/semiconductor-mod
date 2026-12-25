package com.semiconductor.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Single-hart RV32 with flat little-endian memory. The bare machine is RV32IM
 * and stops at the first trap. The {@link #linux} machine adds A, Zicsr, M and
 * U modes, traps, a timer and a serial port, enough for a NOMMU kernel.
 * Each run stops at the instruction budget or deadline. Not thread safe.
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

	public enum Stop { RUNNING, ECALL, BREAKPOINT, ILLEGAL, FETCH_FAULT, LOAD_FAULT, STORE_FAULT, MISALIGNED, POWER_OFF }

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

	/** Where the Linux machine's RAM starts, and how long a tick lasts on its 1 MHz timer. */
	public static final int LINUX_BASE = 0x80000000;
	private static final long TICK_MICROS = 50_000;
	private static final int LINUX_HEADER = 8;
	static final int POWER_OFF = 0x5555;
	static final int REBOOT = 0x7777;
	/** The serial port reports itself busy beyond this many unread bytes. */
	private static final int OUTPUT_BYTES = 1 << 13;

	private final boolean system;
	private final int base;
	private int mstatus, mie, mip, mtvec, mscratch, mepc, mcause, mtval;
	private int mode = 3;
	private boolean waiting;
	private int reservation = -1;
	private long mtime, mtimecmp, cycle;
	private final java.util.ArrayDeque<Byte> input = new java.util.ArrayDeque<>();
	private final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();

	public Rv32(byte[] image, long bytes) {
		this(image, bytes, false);
	}

	/** A machine booting a NOMMU Linux image with its device tree at the top of RAM. */
	public static Rv32 linux(byte[] kernel, String commandLine, long bytes) {
		byte[] dtb = DeviceTree.build(bytes, commandLine);
		Rv32 cpu = new Rv32(kernel, bytes, true);
		int tree = (int) (bytes - dtb.length - 256) & ~15;
		if (tree < kernel.length) throw new IllegalArgumentException("kernel does not fit in RAM");
		cpu.load(LINUX_BASE + tree, dtb);
		cpu.x[11] = LINUX_BASE + tree;
		return cpu;
	}

	/** Bytes typed into the serial port. */
	public void type(byte[] bytes) {
		for (byte b : bytes) {
			if (input.size() < 256) input.add(b);
		}
	}

	/** Bytes the serial port has sent since the last call. */
	public byte[] drain() {
		byte[] bytes = output.toByteArray();
		output.reset();
		return bytes;
	}

	private Rv32(byte[] image, long bytes, boolean system) {
		this.system = system;
		base = system ? LINUX_BASE : 0;
		if (bytes < 4 || bytes > MAX_ADDRESS_BYTES || (bytes & 3) != 0 || image.length > bytes) {
			throw new IllegalArgumentException("invalid RV32 memory size");
		}
		words = (int) (bytes / 4);
		pages = new int[(words + PAGE_WORDS - 1) >>> PAGE_BITS][];
		load(base, image);
		pc = base;
	}

	/** Copies bytes to a word aligned address. */
	public void load(int address, byte[] data) {
		if ((address & 3) != 0 || (address - base >>> 2) + (data.length + 3L) / 4 > words) {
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
		int index = address - base >>> 2;
		if ((address & 3) != 0 || index >= words) throw new IllegalArgumentException("bad word address");
		return index;
	}

	public void copyPixels(int address, int[] frame) {
		for (int i = 0; i < frame.length; i++) frame[i] = word(address + i * 4) & 0xffffff;
	}

	/** Header, x1..x31, page count, then each allocated page as its number and two words per long. */
	public int stateSize() {
		return header() + used * (1 + PAGE_WORDS / 2);
	}

	private int header() {
		return system ? HEADER + LINUX_HEADER : HEADER;
	}

	public void save(long[] state, int offset) {
		state[offset] = Integer.toUnsignedLong(pc) | ((long) stop.ordinal() << 32);
		for (int i = 1; i < 32; i++) state[offset + i] = x[i];
		state[offset + 32] = used;
		if (system) {
			int at = offset + HEADER;
			state[at++] = pair(mstatus, mie);
			state[at++] = pair(mip, mtvec);
			state[at++] = pair(mscratch, mepc);
			state[at++] = pair(mcause, mtval);
			state[at++] = pair(mode | (waiting ? 4 : 0), reservation);
			state[at++] = mtime;
			state[at++] = mtimecmp;
			state[at] = cycle;
		}
		int at = offset + header();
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
		if (offset < 0 || offset > state.length - header()) return -1;
		long status = state[offset] >>> 32;
		long count = state[offset + 32];
		if (status >= Stop.values().length || (state[offset] & 3) != 0
				|| count < 0 || count > Math.min(MAX_PAGES, pages.length)) return -1;
		long size = header() + count * (1 + PAGE_WORDS / 2);
		if (size > state.length - offset) return -1;
		long last = -1;
		for (int i = 0; i < count; i++) {
			long number = state[offset + header() + i * (1 + PAGE_WORDS / 2)];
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
		if (system) {
			int at = offset + HEADER;
			mstatus = (int) state[at];
			mie = (int) (state[at++] >>> 32);
			mip = (int) state[at];
			mtvec = (int) (state[at++] >>> 32);
			mscratch = (int) state[at];
			mepc = (int) (state[at++] >>> 32);
			mcause = (int) state[at];
			mtval = (int) (state[at++] >>> 32);
			mode = (int) state[at] & 3;
			waiting = (state[at] & 4) != 0;
			reservation = (int) (state[at++] >>> 32);
			mtime = state[at++];
			mtimecmp = state[at++];
			cycle = state[at];
		}
		int at = offset + header();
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
		if (!system) return execute(limit, deadlineNanos);
		long end = mtime + TICK_MICROS;
		int total = 0;
		while (total < limit && stop == Stop.RUNNING) {
			if (waiting) {
				// Sleeping costs nothing: jump to the timer if it fires within this tick.
				timer();
				if ((mip & mie) == 0) {
					if (mtimecmp == 0 || mtimecmp > end || (mie & 0x80) == 0) break;
					mtime = mtimecmp;
					continue;
				}
				waiting = false;
			}
			int done = execute(limit - total, deadlineNanos);
			total += done;
			if (System.nanoTime() - deadlineNanos >= 0) break;
		}
		mtime = Math.max(mtime, end);
		return total;
	}

	private static long pair(int low, int high) {
		return Integer.toUnsignedLong(low) | (long) high << 32;
	}

	private void timer() {
		if (mtimecmp != 0 && Long.compareUnsigned(mtime, mtimecmp) >= 0) mip |= 0x80;
		else mip &= ~0x80;
	}

	private boolean interrupting() {
		timer();
		return (mip & mie & 0x80) != 0 && (mode < 3 || (mstatus & 8) != 0);
	}

	/** Enters the machine trap handler and returns its address. */
	private int trap(int cause, int at, int value) {
		mcause = cause;
		mepc = at;
		mtval = value;
		// MPIE = MIE, MPP = the mode left behind, MIE = 0.
		mstatus = (mstatus & ~0x1888) | ((mstatus & 8) << 4) | (mode << 11);
		mode = 3;
		waiting = false;
		return mtvec & ~3;
	}

	private int readCsr(int number) {
		return switch (number) {
			case 0x300 -> mstatus;
			case 0x301 -> 0x40101101; // RV32 IMA, U mode
			case 0x304 -> mie;
			case 0x305 -> mtvec;
			case 0x340 -> mscratch;
			case 0x341 -> mepc;
			case 0x342 -> mcause;
			case 0x343 -> mtval;
			case 0x344 -> mip;
			case 0xc00 -> (int) cycle;
			case 0xc01 -> (int) mtime;
			case 0xc80 -> (int) (cycle >>> 32);
			case 0xc81 -> (int) (mtime >>> 32);
			default -> 0;
		};
	}

	private void writeCsr(int number, int value) {
		switch (number) {
			case 0x300 -> mstatus = value;
			case 0x304 -> mie = value;
			case 0x305 -> mtvec = value;
			case 0x340 -> mscratch = value;
			case 0x341 -> mepc = value;
			case 0x342 -> mcause = value;
			case 0x343 -> mtval = value;
			case 0x344 -> mip = value;
			default -> { }
		}
	}

	private static boolean device(int address) {
		return address >= 0x10000000 && address < 0x12000000;
	}

	private int deviceRead(int address) {
		return switch (address) {
			case 0x10000000 -> input.isEmpty() ? 0 : input.poll() & 255;
			case 0x10000005 -> (input.isEmpty() ? 0 : 1) | (output.size() < OUTPUT_BYTES ? 0x60 : 0);
			case 0x1100bff8 -> (int) mtime;
			case 0x1100bffc -> (int) (mtime >>> 32);
			case 0x11004000 -> (int) mtimecmp;
			case 0x11004004 -> (int) (mtimecmp >>> 32);
			default -> 0;
		};
	}

	private void deviceWrite(int address, int value) {
		switch (address) {
			case 0x10000000 -> {
				if (output.size() < OUTPUT_BYTES * 2) output.write(value);
			}
			case 0x11004000 -> mtimecmp = mtimecmp & ~0xffffffffL | Integer.toUnsignedLong(value);
			case 0x11004004 -> mtimecmp = mtimecmp & 0xffffffffL | (long) value << 32;
			case 0x11100000 -> {
				if (value == POWER_OFF || value == REBOOT) stop = Stop.POWER_OFF;
			}
			default -> { }
		}
	}

	private static int atomic(int op, int old, int b) {
		return switch (op) {
			case 1 -> b;
			case 0 -> old + b;
			case 4 -> old ^ b;
			case 12 -> old & b;
			case 8 -> old | b;
			case 16 -> Math.min(old, b);
			case 20 -> Math.max(old, b);
			case 24 -> Integer.compareUnsigned(old, b) < 0 ? old : b;
			default -> Integer.compareUnsigned(old, b) > 0 ? old : b;
		};
	}

	/** Bytes that cross a word boundary, for the Linux machine. */
	private int readBytes(int address, int count) {
		int value = 0;
		for (int i = 0; i < count; i++) {
			int at = address + i - base;
			int[] page = pages[at >>> 2 >>> PAGE_BITS];
			if (page != null) value |= (page[at >>> 2 & PAGE_WORDS - 1] >>> (at & 3) * 8 & 255) << i * 8;
		}
		return value;
	}

	private boolean writeBytes(int address, int count, int value) {
		for (int i = 0; i < count; i++) {
			int at = address + i - base;
			int[] page = page(at >>> 2 >>> PAGE_BITS);
			if (page == null) return false;
			int slot = at >>> 2 & PAGE_WORDS - 1;
			int shift = (at & 3) * 8;
			page[slot] = page[slot] & ~(255 << shift) | (value >>> i * 8 & 255) << shift;
		}
		return true;
	}

	private int execute(int limit, long deadlineNanos) {
		if (stop != Stop.RUNNING) return 0;
		int ip = pc;
		int retired = 0;
		int[] r = x;
		int base = this.base;
		boolean system = this.system;
		int fault = 0; // mtval of a trap
		int[][] mem = pages;
		int[] code = null;
		int codePage = -1, size = words;
		Stop reason = Stop.ILLEGAL;
		execute: while (retired < limit) {
			if ((retired & 255) == 0) {
				if (System.nanoTime() - deadlineNanos >= 0) {
					reason = Stop.RUNNING;
					break;
				}
				if (system) {
					mtime++;
					if (interrupting()) ip = trap(0x80000007, ip, 0);
				}
			}
			int at = ip - base >>> 2;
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
					boolean split = (addr & (width - 1)) != 0;
					if (split && !system) {
						reason = Stop.MISALIGNED;
						break execute;
					}
					int index = addr - base >>> 2;
					int data;
					if (index >= size || split && (addr + width - 1 - base >>> 2) >= size) {
						if (!system || split || !device(addr)) {
							reason = store ? Stop.STORE_FAULT : Stop.LOAD_FAULT;
							fault = addr;
							break execute;
						}
						if (store) {
							deviceWrite(addr, b);
							if (stop != Stop.RUNNING) limit = retired + 1;
							rd = 0;
							value = 0;
							break;
						}
						data = deviceRead(addr);
					} else if (store) {
						if (split) {
							if (!writeBytes(addr, width, b)) {
								reason = Stop.STORE_FAULT;
								fault = addr;
								break execute;
							}
						} else {
							int shift = (addr & 3) * 8;
							int mask = (-1 >>> (32 - width * 8)) << shift;
							int[] page = mem[index >>> PAGE_BITS];
							if (page == null) {
								page = page(index >>> PAGE_BITS);
								if (page == null) {
									reason = Stop.STORE_FAULT;
									fault = addr;
									break execute;
								}
							}
							int slot = index & PAGE_WORDS - 1;
							page[slot] = (page[slot] & ~mask) | ((b << shift) & mask);
							if (addr == YIELD) limit = retired + 1;
						}
						rd = 0;
						value = 0;
						break;
					} else if (split) {
						data = readBytes(addr, width);
					} else {
						int[] page = mem[index >>> PAGE_BITS];
						data = page == null ? 0 : page[index & PAGE_WORDS - 1] >>> (addr & 3) * 8;
					}
					value = switch (f) {
						case 0 -> (byte) data;
						case 1 -> (short) data;
						case 2 -> data;
						case 4 -> data & 255;
						default -> data & 65535;
					};
				}
				case 0x2f -> { // A: the only core, so a reservation lasts until the next SC
					if (!system || f != 2) break execute;
					int op = ins >>> 27;
					int index = a - base >>> 2;
					if ((a & 3) != 0 || index >= size) {
						reason = Stop.STORE_FAULT;
						fault = a;
						break execute;
					}
					int[] page = page(index >>> PAGE_BITS);
					if (page == null) {
						reason = Stop.STORE_FAULT;
						fault = a;
						break execute;
					}
					int slot = index & PAGE_WORDS - 1;
					int old = page[slot];
					if (op == 2) { // LR
						reservation = a;
						value = old;
					} else if (op == 3) { // SC
						value = reservation == a ? 0 : 1;
						if (value == 0) page[slot] = b;
						reservation = -1;
					} else {
						if (op != 1 && op % 4 != 0) break execute;
						page[slot] = atomic(op, old, b);
						value = old;
					}
				}
				case 0x0f -> {
					if (f != 0 && !(system && f == 1)) break execute;
					rd = 0; // FENCE: single hart, no pending writes
					value = 0;
				}
				case 0x73 -> {
					int number = ins >>> 20;
					if (system && f != 0) {
						if (f == 4) break execute;
						int operand = f > 4 ? ins >>> 15 & 31 : a;
						value = readCsr(number);
						if ((f & 3) == 1) writeCsr(number, operand);
						else if ((ins >>> 15 & 31) != 0) writeCsr(number, (f & 3) == 2 ? value | operand : value & ~operand);
						// An idle loop enables interrupts only briefly, so take a pending one at once.
						if (interrupting()) limit = retired + 1;
						break;
					}
					if (system && ins == 0x30200073) { // MRET
						next = mepc;
						int previous = mstatus >>> 11 & 3;
						mstatus = (mstatus & ~0x1888) | ((mstatus & 0x80) >>> 4) | 0x80;
						mode = previous;
						if (interrupting()) limit = retired + 1;
						rd = 0;
						value = 0;
						break;
					}
					if (system && ins == 0x10500073) { // WFI
						waiting = true;
						limit = retired + 1;
						rd = 0;
						value = 0;
						break;
					}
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
		cycle += retired;
		if (retired < limit && reason != Stop.RUNNING) {
			if (system) {
				int cause = switch (reason) {
					case FETCH_FAULT -> 1;
					case ILLEGAL -> 2;
					case BREAKPOINT -> 3;
					case LOAD_FAULT -> 5;
					case STORE_FAULT -> 7;
					case ECALL -> mode == 3 ? 11 : 8;
					default -> 0;
				};
				ip = trap(cause, ip, fault);
			} else {
				stop = reason;
			}
		}
		pc = ip;
		return retired;
	}
}
