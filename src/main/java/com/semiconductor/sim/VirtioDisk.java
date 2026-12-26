package com.semiconductor.sim;

/**
 * A virtio-mmio block device and the PLIC that carries its interrupt, as Linux drives them.
 * A request is finished within the store that announces it, so none is ever in flight.
 */
final class VirtioDisk {
	static final int BASE = 0x10001000;
	static final int PLIC = 0x11200000;
	static final int PLIC_BYTES = 0x400000;
	/** Longs in a saved state. */
	static final int STATE = 7;

	private static final int QUEUE = 128;
	private static final int SEGMENT = 65536;
	/** Requests past this many bytes in one go fail, so that a chip cannot hold up its worker. */
	private static final long BATCH_BYTES = 64L << 20;
	/** SIZE_MAX, SEG_MAX and FLUSH, then VERSION_1 in the upper word. */
	private static final int FEATURES = 1 << 1 | 1 << 2 | 1 << 9;

	private final Rv32 cpu;
	private final Disk disk;
	private int featureSelect, status, interrupt, queue, ready;
	private int descriptors, available, used;
	private int position;
	private int priority, enabled, threshold, claimed;
	private final byte[] buffer = new byte[SEGMENT];

	VirtioDisk(Rv32 cpu, Disk disk) {
		this.cpu = cpu;
		this.disk = disk;
	}

	/** Also decided without a disk, so that Java and C end a run at the same instruction. */
	static boolean at(int address) {
		return address >= BASE && address < BASE + 0x1000 || address >= PLIC && address < PLIC + PLIC_BYTES;
	}

	/** The external interrupt line of the CPU. */
	boolean external() {
		return interrupt != 0 && claimed == 0 && (enabled & 2) != 0 && priority > threshold;
	}

	int read(int address) {
		if (address >= PLIC) {
			return switch (address - PLIC) {
				case 4 -> priority;
				case 0x1000 -> interrupt != 0 && claimed == 0 ? 2 : 0;
				case 0x2000 -> enabled;
				case 0x200000 -> threshold;
				case 0x200004 -> {
					if (!external()) yield 0;
					claimed = 1;
					yield 1;
				}
				default -> 0;
			};
		}
		return switch (address - BASE) {
			case 0x000 -> 0x74726976;
			case 0x004, 0x008 -> 2;
			case 0x00c -> 0x494d4553;
			case 0x010 -> featureSelect == 0 ? FEATURES : featureSelect == 1 ? 1 : 0;
			case 0x034 -> QUEUE;
			case 0x044 -> ready;
			case 0x060 -> interrupt;
			case 0x070 -> status;
			case 0x100 -> (int) (disk.bytes() >>> 9);
			case 0x104 -> (int) (disk.bytes() >>> 41);
			case 0x108 -> SEGMENT;
			case 0x10c -> QUEUE - 2;
			default -> 0;
		};
	}

	void write(int address, int value) {
		if (address >= PLIC) {
			switch (address - PLIC) {
				case 4 -> priority = value & 7;
				case 0x2000 -> enabled = value;
				case 0x200000 -> threshold = value & 7;
				case 0x200004 -> claimed = 0;
				default -> { }
			}
			return;
		}
		switch (address - BASE) {
			case 0x014 -> featureSelect = value;
			case 0x038 -> queue = Integer.bitCount(value) == 1 && value > 0 && value <= QUEUE ? value : 0;
			case 0x044 -> ready = value & 1;
			case 0x050 -> serve();
			case 0x064 -> interrupt &= ~value;
			case 0x070 -> {
				status = value;
				if (value == 0) interrupt = queue = ready = position = descriptors = available = used = featureSelect = 0;
			}
			case 0x080 -> descriptors = value;
			case 0x090 -> available = value;
			case 0x0a0 -> used = value;
			default -> { }
		}
	}

	private void serve() {
		if (ready == 0 || queue == 0 || (status & 4) == 0 || !cpu.inRam(descriptors, queue * 16)
				|| !cpu.inRam(available, 4 + queue * 2) || !cpu.inRam(used, 4 + queue * 8)
				|| (descriptors & 15) != 0 || (available & 1) != 0 || (used & 3) != 0) {
			return;
		}
		int end = half(available + 2);
		long budget = BATCH_BYTES;
		for (int n = 0; n < queue && position != end; n++) {
			int head = half(available + 4 + position % queue * 2);
			long moved = request(head, budget);
			budget -= Math.abs(moved);
			int entry = used + 4 + position % queue * 8;
			cpu.setWord(entry, head);
			// Only what was written to RAM counts, with the status byte.
			cpu.setWord(entry + 4, (int) Math.max(0, moved) + 1);
			position = position + 1 & 0xffff;
			cpu.setWord(used, position << 16);
			interrupt |= 1;
		}
	}

	private int half(int address) {
		return cpu.word(address & ~3) >>> (address & 2) * 8 & 0xffff;
	}

	/** Bytes read from the disk, or minus the bytes written to it. */
	private long request(int head, long budget) {
		int[] address = new int[QUEUE];
		int[] length = new int[QUEUE];
		boolean[] writable = new boolean[QUEUE];
		int count = 0;
		for (int index = head, flags = 1; (flags & 1) != 0; count++) {
			if (index >= queue || count == queue) return 0;
			int at = descriptors + index * 16;
			address[count] = cpu.word(at);
			length[count] = cpu.word(at + 8);
			flags = cpu.word(at + 12);
			if (cpu.word(at + 4) != 0 || !cpu.inRam(address[count], length[count])) return 0;
			writable[count] = (flags & 2) != 0;
			index = flags >>> 16;
		}
		int last = count - 1;
		if (last < 1 || writable[0] || length[0] != 16 || !writable[last] || length[last] != 1) return 0;
		byte[] small = new byte[20];
		cpu.copy(address[0], small, 16, false);
		var header = java.nio.ByteBuffer.wrap(small).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		int type = header.getInt(0);
		long sector = header.getLong(8);
		long offset = sector << 9;
		boolean valid = sector >= 0 && sector <= disk.bytes() >>> 9;
		int result = 0;
		long moved = 0;
		if (type == 0 || type == 1) {
			for (int i = 1; i < last && result == 0; i++) {
				int size = length[i];
				boolean ok = valid && writable[i] == (type == 0) && size <= SEGMENT && moved + size <= budget;
				if (ok && type == 0) {
					ok = disk.read(offset + moved, buffer, size);
					if (ok) cpu.copy(address[i], buffer, size, true);
				} else if (ok) {
					cpu.copy(address[i], buffer, size, false);
					ok = disk.write(offset + moved, buffer, size);
				}
				if (ok) moved += size;
				else result = 1;
			}
		} else if (type == 8) {
			if (last < 2 || !writable[1] || length[1] < 20) {
				result = 1;
			} else {
				byte[] name = java.util.Arrays.copyOf("semiconductor-ssd".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 20);
				cpu.copy(address[1], name, 20, true);
			}
		} else if (type != 4) {
			// A flush has nothing left to do: writes already reached the file.
			result = 2;
		}
		cpu.copy(address[last], new byte[]{(byte) result}, 1, true);
		return type == 0 ? moved : -moved;
	}

	void save(long[] state, int at) {
		int[] words = {featureSelect, status, interrupt, queue, ready, descriptors, available, used, position,
				priority, enabled, threshold, claimed};
		for (int i = 0; i < STATE; i++) {
			long low = 2 * i < words.length ? Integer.toUnsignedLong(words[2 * i]) : 0;
			long high = 2 * i + 1 < words.length ? words[2 * i + 1] : 0;
			state[at + i] = high << 32 | low;
		}
	}

	void restore(long[] state, int at) {
		int[] words = new int[STATE * 2];
		for (int i = 0; i < words.length; i++) words[i] = (int) (state[at + i / 2] >>> (i & 1) * 32);
		featureSelect = words[0];
		status = words[1];
		interrupt = words[2];
		write(BASE + 0x038, words[3]);
		ready = words[4] & 1;
		descriptors = words[5];
		available = words[6];
		used = words[7];
		position = words[8] & 0xffff;
		priority = words[9];
		enabled = words[10];
		threshold = words[11];
		claimed = words[12];
	}
}
