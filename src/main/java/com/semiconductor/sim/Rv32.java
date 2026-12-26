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
	static final int PAGE_BITS = 14;
	static final int PAGE_WORDS = 1 << PAGE_BITS;
	static final int MAX_PAGES = MAX_USED_BYTES / (PAGE_WORDS * 4);
	private static final int HEADER = 33;

	final int[] x = new int[32];
	/** Null while the RAM is in {@link #memory}. */
	int[][] pages;
	final int words;
	int used;
	int maxPages = MAX_PAGES;
	int pc;
	Stop stop = Stop.RUNNING;

	/** Where the Linux machine's RAM starts, and how long a tick lasts on its 1 MHz timer. */
	public static final int LINUX_BASE = 0x80000000;
	static final long TICK_MICROS = 50_000;
	private static final int LINUX_HEADER = 8;
	static final int POWER_OFF = 0x5555;
	static final int REBOOT = 0x7777;
	/** The serial port reports itself busy beyond this many unread bytes. */
	static final int OUTPUT_BYTES = 1 << 13;

	final boolean system;
	// A supervisor-only machine reuses the trap registers for their S-mode counterparts.
	final boolean supervisor;
	int satp;
	final int base;
	int mstatus, mie, mip, mtvec, mscratch, mepc, mcause, mtval;
	int mode = 3;
	boolean waiting;
	int reservation = -1;
	long mtime, mtimecmp, cycle;
	final java.util.ArrayDeque<Byte> input = new java.util.ArrayDeque<>();
	final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();

	interface Loop {
		/** Runs until the limit, the deadline, a trap or a sleep. */
		int execute(Rv32 cpu, int limit, long deadlineNanos);
	}

	private static final Loop BARE = new Rv32Loop();
	private static final Loop PRIVILEGED = separateLoop();

	/**
	 * The JVM optimizes a method for everything it has seen run. A second copy of the
	 * class keeps a Linux chip from slowing down bare chips, and the other way round.
	 */
	private static Loop separateLoop() {
		try (var in = Rv32Loop.class.getResourceAsStream("Rv32Loop.class")) {
			var lookup = java.lang.invoke.MethodHandles.lookup().defineHiddenClass(in.readAllBytes(), false);
			return (Loop) lookup.lookupClass().getDeclaredConstructor().newInstance();
		} catch (java.io.IOException | ReflectiveOperationException | RuntimeException | LinkageError e) {
			return BARE;
		}
	}

	/** RAM outside the heap once native code runs this CPU, and that code. */
	private Rv32Native.Memory memory;
	private Rv32Native code;
	private Devices devices;
	private boolean accelerated;

	/** Switches to native code when it is enabled and ready. Until then, and without a compiler, Java runs. */
	public void accelerate() {
		if (Rv32Native.ENABLED) {
			accelerated = true;
			Rv32Native.prepare(this);
		}
	}

	/** For tests. Game ticks never wait here. */
	public boolean awaitNative() {
		return accelerated && Rv32Native.await(kind()) != null;
	}

	/** Adds the disk the machine was built for. Call after {@link #accelerate}: compilers are tried without it. */
	public void attach(Disk disk) {
		if (devices == null) devices = new Devices();
		devices.disk = new VirtioDisk(this, disk);
	}

	/** Adds the network chip the machine was built for, like {@link #attach(Disk)}. */
	public void attach(Nic nic) {
		if (devices == null) devices = new Devices();
		devices.net = new VirtioNet(this, nic);
	}

	void use(Rv32Native code) {
		this.code = code;
	}

	int kind() {
		return supervisor ? 2 : system ? 1 : 0;
	}

	static Rv32 blank(long bytes, int kind, long[] state) {
		Rv32 cpu = new Rv32(new byte[0], bytes, kind != 0, kind == 2);
		cpu.restore(state, 0);
		return cpu;
	}

	long[] state() {
		long[] state = new long[stateSize()];
		save(state, 0);
		return state;
	}

	private boolean present(int number) {
		return memory != null ? memory.touched(number) : pages[number] != null;
	}

	private int get(int index) {
		if (memory != null) return memory.get(index);
		int[] page = pages[index >>> PAGE_BITS];
		return page == null ? 0 : page[index & PAGE_WORDS - 1];
	}

	private int pageCount() {
		return (words + PAGE_WORDS - 1) >>> PAGE_BITS;
	}

	public Rv32(byte[] image, long bytes) {
		this(image, bytes, false);
	}

	/** A machine booting a NOMMU Linux image with its device tree at the top of RAM. */
	public static Rv32 linux(byte[] kernel, String commandLine, long bytes) {
		byte[] dtb = DeviceTree.build(bytes, commandLine, false, 0, 0, false, false);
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

	/** Direct S-mode entry, with physical memory supplied by a DRAM chip. */
	public static Rv32 sv32(byte[] image, String commandLine, long bytes) {
		return sv32(image, commandLine, bytes, null);
	}

	public static Rv32 sv32(byte[] image, String commandLine, long bytes, byte[] initrd) {
		return sv32(image, commandLine, bytes, initrd, false, false);
	}

	/** @param disk whether an SSD follows through {@link #attach}, and {@code nic} whether a network chip does */
	public static Rv32 sv32(byte[] image, String commandLine, long bytes, byte[] initrd, boolean disk, boolean nic) {
		if (bytes < 4L << 20 || bytes > MAX_USED_BYTES) throw new IllegalArgumentException("invalid DRAM capacity");
		int length = initrd == null ? 0 : initrd.length;
		int start = ((int) bytes - 65536 - length) & ~4095;
		if (start < image.length) throw new IllegalArgumentException("initrd does not fit in DRAM");
		byte[] dtb = DeviceTree.build(bytes, commandLine, true, LINUX_BASE + start, length, disk, nic);
		Rv32 cpu = new Rv32(image, bytes, true, true);
		if (length > 0) cpu.load(LINUX_BASE + start, initrd);
		int tree = (int) (bytes - dtb.length - 256) & ~15;
		if (tree < image.length) throw new IllegalArgumentException("image does not fit in DRAM");
		cpu.load(LINUX_BASE + tree, dtb);
		cpu.x[11] = LINUX_BASE + tree;
		return cpu;
	}

	private Rv32(byte[] image, long bytes, boolean system) {
		this(image, bytes, system, false);
	}

	private Rv32(byte[] image, long bytes, boolean system, boolean supervisor) {
		this.supervisor = supervisor;
		if (supervisor) mode = 1;
		this.system = system;
		base = system ? LINUX_BASE : 0;
		if (bytes < 4 || bytes > MAX_ADDRESS_BYTES || (bytes & 3) != 0 || image.length > bytes) {
			throw new IllegalArgumentException("invalid RV32 memory size");
		}
		words = (int) (bytes / 4);
		pages = new int[pageCount()][];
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
	int[] page(int number) {
		int[] page = pages[number];
		if (page == null && used < maxPages) {
			used++;
			page = pages[number] = new int[PAGE_WORDS];
		}
		return page;
	}

	public int pc() { return pc; }
	public Stop stop() { return stop; }
	public int register(int index) { return x[index]; }

	public int word(int address) {
		return get(index(address));
	}

	public void setWord(int address, int value) {
		int index = index(address);
		if (memory != null) {
			if (!memory.touched(index >>> PAGE_BITS)) {
				if (used == maxPages) throw new IllegalStateException("RV32 memory limit reached");
				used++;
			}
			memory.set(index, value);
			return;
		}
		int[] page = page(index >>> PAGE_BITS);
		if (page == null) throw new IllegalStateException("RV32 memory limit reached");
		page[index & PAGE_WORDS - 1] = value;
	}

	private int index(int address) {
		int index = address - base >>> 2;
		if ((address & 3) != 0 || index >= words) throw new IllegalArgumentException("bad word address");
		return index;
	}

	boolean inRam(int address, int length) {
		long offset = Integer.toUnsignedLong(address - base);
		return length >= 0 && offset + length <= words * 4L;
	}

	/** Moves bytes between a buffer and RAM that {@link #inRam} accepted. */
	void copy(int address, byte[] data, int length, boolean toRam) {
		var buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		int i = 0;
		if ((address & 3) == 0) {
			for (; i + 4 <= length; i += 4) {
				if (toRam) setWord(address + i, buffer.getInt(i));
				else buffer.putInt(i, word(address + i));
			}
		}
		for (; i < length; i++) {
			int at = address + i;
			int shift = (at & 3) * 8;
			int old = word(at & ~3);
			if (toRam) setWord(at & ~3, old & ~(255 << shift) | (data[i] & 255) << shift);
			else data[i] = (byte) (old >>> shift);
		}
	}

	public void copyPixels(int address, int[] frame) {
		for (int i = 0; i < frame.length; i++) frame[i] = word(address + i * 4) & 0xffffff;
	}

	/** Header, x1..x31, page count, then each allocated page as its number and two words per long. */
	public int stateSize() {
		return header() + used * (1 + PAGE_WORDS / 2);
	}

	private int header() {
		return system ? HEADER + LINUX_HEADER + (supervisor ? 1 : 0) + (devices != null ? devices.stateSize() : 0) : HEADER;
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
			if (supervisor) state[at + 1] = Integer.toUnsignedLong(satp);
			if (devices != null) devices.save(state, at + 2);
		}
		int at = offset + header();
		for (int number = 0; number < pageCount(); number++) {
			if (!present(number)) continue;
			state[at++] = number;
			int first = number << PAGE_BITS;
			for (int i = first; i < first + PAGE_WORDS; i += 2) {
				state[at++] = (long) get(i + 1) << 32 | Integer.toUnsignedLong(get(i));
			}
		}
	}

	/** Length of the state saved at the offset, or -1 if it does not fit this CPU. */
	public int savedSize(long[] state, int offset) {
		if (offset < 0 || offset > state.length - header()) return -1;
		long status = state[offset] >>> 32;
		long count = state[offset + 32];
		if (status >= Stop.values().length || (state[offset] & 3) != 0
				|| count < 0 || count > Math.min(MAX_PAGES, pageCount())) return -1;
		long size = header() + count * (1 + PAGE_WORDS / 2);
		if (size > state.length - offset) return -1;
		long last = -1;
		for (int i = 0; i < count; i++) {
			long number = state[offset + header() + i * (1 + PAGE_WORDS / 2)];
			if (number <= last || number >= pageCount()) return -1;
			last = number;
		}
		return (int) size;
	}

	public void restore(long[] state, int offset) {
		if (savedSize(state, offset) < 0) return;
		pc = (int) state[offset];
		stop = Stop.values()[(int) (state[offset] >>> 32)];
		for (int i = 1; i < 32; i++) x[i] = (int) state[offset + i];
		memory = null;
		pages = new int[pageCount()][];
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
			if (supervisor) satp = (int) state[at + 1];
			if (devices != null) devices.restore(state, at + 2);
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

	/** Number of retired instructions. On a trap PC still points at the faulting instruction. */
	public int run(int limit, long deadlineNanos) {
		if (devices != null) devices.poll();
		if (accelerated && code == null) code = Rv32Native.ready(kind());
		if (code != null) {
			if (memory == null) {
				memory = Rv32Native.Memory.of(pages, words * 4L);
				if (memory == null) {
					accelerated = false;
					code = null;
					return run(limit, deadlineNanos);
				}
				pages = null;
			}
			return code.run(this, memory, limit, deadlineNanos);
		}
		if (!system) return BARE.execute(this, limit, deadlineNanos);
		long end = mtime + TICK_MICROS;
		int total = 0;
		while (total < limit && stop == Stop.RUNNING) {
			if (waiting) {
				// Sleeping costs nothing: jump to the timer if it fires within this tick.
				timer();
				if ((mip & mie) == 0) {
					if (mtimecmp == 0 || mtimecmp > end || (mie & (supervisor ? 32 : 128)) == 0) break;
					mtime = mtimecmp;
					continue;
				}
				waiting = false;
			}
			int done = PRIVILEGED.execute(this, limit - total, deadlineNanos);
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
		int mask = supervisor ? 32 : 128;
		if (mtimecmp != 0 && Long.compareUnsigned(mtime, mtimecmp) >= 0) mip |= mask;
		else mip &= ~mask;
		if (supervisor) mip = external() ? mip | 512 : mip & ~512;
	}

	boolean hasDevices() {
		return devices != null;
	}

	boolean external() {
		return devices != null && devices.external();
	}

	/** The cause of the interrupt that {@link #interrupting} found. */
	int interruptCause() {
		return !supervisor ? 0x80000007 : (mip & mie & 512) != 0 ? 0x80000009 : 0x80000005;
	}

	boolean interrupting() {
		timer();
		if (supervisor) return (mip & mie & 544) != 0 && (mode == 0 || (mstatus & 2) != 0);
		return (mip & mie & 0x80) != 0 && (mode < 3 || (mstatus & 8) != 0);
	}

	/** Enters the machine trap handler and returns its address. */
	int trap(int cause, int at, int value) {
		mcause = cause;
		mepc = at;
		mtval = value;
		if (supervisor) {
			mstatus = (mstatus & ~0x122) | (mstatus & 2) << 4 | mode << 8;
			mode = 1;
			waiting = false;
			return (mtvec & ~3) + (cause < 0 && (mtvec & 3) == 1 ? (cause & 31) * 4 : 0);
		}
		// MPIE = MIE, MPP = the mode left behind, MIE = 0.
		mstatus = (mstatus & ~0x1888) | ((mstatus & 8) << 4) | (mode << 11);
		mode = 3;
		waiting = false;
		return mtvec & ~3;
	}

	int readCsr(int number) {
		if (supervisor) {
			if (number == 0x180) return satp;
			if (number >= 0x100 && number <= 0x144) number += 0x200;
		}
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

	void writeCsr(int number, int value) {
		if (supervisor) {
			if (number == 0x180) satp = value;
			if (number < 0x100 || number > 0x144) return;
			number += 0x200;
		}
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

	static boolean device(int address) {
		return address >= 0x10000000 && address < 0x12000000;
	}

	/** Registers of the attached devices and their interrupt controller. */
	int deviceRegister(int address) {
		return devices == null ? 0 : devices.read(address & ~3) >>> (address & 3) * 8;
	}

	void setDeviceRegister(int address, int value) {
		if (devices != null && (address & 3) == 0) devices.write(address, value);
	}

	int deviceRead(int address) {
		if (Devices.at(address)) return deviceRegister(address);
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

	void deviceWrite(int address, int value) {
		if (Devices.at(address)) {
			setDeviceRegister(address, value);
			return;
		}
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

	/** Bytes that cross a word boundary, for the Linux machine. */
	int readBytes(int address, int count) {
		int value = 0;
		for (int i = 0; i < count; i++) {
			int at = address + i - base;
			int[] page = pages[at >>> 2 >>> PAGE_BITS];
			if (page != null) value |= (page[at >>> 2 & PAGE_WORDS - 1] >>> (at & 3) * 8 & 255) << i * 8;
		}
		return value;
	}

	boolean writeBytes(int address, int count, int value) {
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

}
