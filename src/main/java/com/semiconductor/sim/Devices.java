package com.semiconductor.sim;

/** The devices beside an Sv32 CPU and the PLIC that carries their interrupts, as Linux drives them. */
final class Devices {
	static final int DISK = 0x10001000;
	static final int NET = 0x10002000;
	static final int PLIC = 0x11200000;
	static final int PLIC_BYTES = 0x400000;
	private static final int DISK_STATE = 7;
	private static final int NET_STATE = 9;

	/** Either may be missing. Their interrupts are 1 and 2. */
	VirtioDisk disk;
	VirtioNet net;
	private final int[] priority = new int[2];
	private int enabled, threshold;
	/** Interrupts being handled; bit 0 is interrupt 1. */
	private int claimed;

	/** Also decided without devices, so that Java and C end a run at the same instruction. */
	static boolean at(int address) {
		return address >= DISK && address < NET + 0x1000 || address >= PLIC && address < PLIC + PLIC_BYTES;
	}

	private boolean pending(int index) {
		VirtioDevice device = index == 0 ? disk : net;
		return device != null && device.interrupt != 0 && (claimed & 1 << index) == 0;
	}

	/** The interrupt to handle next, or 0. */
	private int best() {
		int best = 0;
		int level = threshold;
		for (int i = 0; i < 2; i++) {
			if (priority[i] > level && (enabled & 2 << i) != 0 && pending(i)) {
				best = i + 1;
				level = priority[i];
			}
		}
		return best;
	}

	/** The external interrupt line of the CPU. */
	boolean external() {
		return best() != 0;
	}

	/** Hands over what has arrived from outside. */
	void poll() {
		if (net != null) net.poll();
	}

	int read(int address) {
		if (address >= PLIC) {
			return switch (address - PLIC) {
				case 4 -> priority[0];
				case 8 -> priority[1];
				case 0x1000 -> (pending(0) ? 2 : 0) | (pending(1) ? 4 : 0);
				case 0x2000 -> enabled;
				case 0x200000 -> threshold;
				case 0x200004 -> {
					int best = best();
					if (best != 0) claimed |= 1 << best - 1;
					yield best;
				}
				default -> 0;
			};
		}
		VirtioDevice device = address < NET ? disk : net;
		return device == null ? 0 : device.read(address & 0xfff);
	}

	void write(int address, int value) {
		if (address >= PLIC) {
			switch (address - PLIC) {
				case 4 -> priority[0] = value & 7;
				case 8 -> priority[1] = value & 7;
				case 0x2000 -> enabled = value;
				case 0x200000 -> threshold = value & 7;
				case 0x200004 -> {
					if (value == 1 || value == 2) claimed &= ~(1 << value - 1);
				}
				default -> { }
			}
			return;
		}
		VirtioDevice device = address < NET ? disk : net;
		if (device != null) device.write(address & 0xfff, value);
	}

	/** Longs in a saved state. */
	int stateSize() {
		return DISK_STATE + (net != null ? NET_STATE : 0);
	}

	void save(long[] state, int at) {
		int[] words = new int[stateSize() * 2];
		if (disk != null) {
			var q = disk.queues[0];
			put(words, 0, disk.featureSelect, disk.status, disk.interrupt, q.size, q.ready, q.descriptors, q.available, q.used, q.position);
		}
		put(words, 9, priority[0], enabled, threshold, claimed);
		if (net != null) {
			int n = DISK_STATE * 2;
			put(words, n, net.featureSelect, net.status, net.interrupt, net.select, priority[1]);
			for (int i = 0; i < 2; i++) {
				var q = net.queues[i];
				put(words, n + 5 + i * 6, q.size, q.ready, q.descriptors, q.available, q.used, q.position);
			}
		}
		for (int i = 0; i < words.length; i += 2) {
			state[at + i / 2] = Integer.toUnsignedLong(words[i]) | (long) words[i + 1] << 32;
		}
	}

	private static void put(int[] words, int at, int... values) {
		System.arraycopy(values, 0, words, at, values.length);
	}

	void restore(long[] state, int at) {
		int[] words = new int[stateSize() * 2];
		for (int i = 0; i < words.length; i++) words[i] = (int) (state[at + i / 2] >>> (i & 1) * 32);
		if (disk != null) {
			disk.featureSelect = words[0];
			disk.status = words[1];
			disk.interrupt = words[2];
			restore(disk, 0, words, 3);
		}
		priority[0] = words[9];
		enabled = words[10];
		threshold = words[11];
		claimed = words[12];
		if (net != null) {
			int n = DISK_STATE * 2;
			net.featureSelect = words[n];
			net.status = words[n + 1];
			net.interrupt = words[n + 2];
			net.select = words[n + 3];
			priority[1] = words[n + 4];
			for (int i = 0; i < 2; i++) restore(net, i, words, n + 5 + i * 6);
		}
	}

	private static void restore(VirtioDevice device, int index, int[] words, int at) {
		var q = device.queues[index];
		device.resize(q, words[at]);
		q.ready = words[at + 1] & 1;
		q.descriptors = words[at + 2];
		q.available = words[at + 3];
		q.used = words[at + 4];
		q.position = words[at + 5] & 0xffff;
	}
}
