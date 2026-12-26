package com.semiconductor.sim;

/**
 * A virtio block device. A request is finished within the store that announces it,
 * so none is ever in flight.
 */
final class VirtioDisk extends VirtioDevice {
	private static final int QUEUE = 128;
	private static final int SEGMENT = 65536;
	/** Requests past this many bytes in one go fail, so that a chip cannot hold up its worker. */
	private static final long BATCH_BYTES = 64L << 20;

	private final Disk disk;
	private final byte[] buffer = new byte[SEGMENT];

	/** Offers SIZE_MAX, SEG_MAX and FLUSH. */
	VirtioDisk(Rv32 cpu, Disk disk) {
		super(cpu, 2, 1, QUEUE, 1 << 1 | 1 << 2 | 1 << 9);
		this.disk = disk;
	}

	@Override
	int config(int offset) {
		return switch (offset) {
			case 0 -> (int) (disk.bytes() >>> 9);
			case 4 -> (int) (disk.bytes() >>> 41);
			case 8 -> SEGMENT;
			case 12 -> QUEUE - 2;
			default -> 0;
		};
	}

	@Override
	void notified(int index) {
		Queue queue = queues[0];
		long budget = BATCH_BYTES;
		for (int n = 0, head; n < queue.size && (head = next(queue)) >= 0; n++) {
			long moved = request(head, budget);
			budget -= Math.abs(moved);
			// Only what was written to RAM counts, with the status byte.
			complete(queue, head, (int) Math.max(0, moved) + 1);
		}
	}

	/** Bytes read from the disk, or minus the bytes written to it. */
	private long request(int head, long budget) {
		if (!chain(queues[0], head)) return 0;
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
}
