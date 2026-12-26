package com.semiconductor.sim;

/** A virtio network device. Frames arrive between runs of the CPU and when it touches a queue. */
final class VirtioNet extends VirtioDevice {
	private static final int HEADER = 12;
	private static final int FRAME = 1514;

	private final Nic nic;
	private final byte[] buffer = new byte[HEADER + FRAME];
	/** Taken from the network, but the driver had no buffer for it yet. */
	private byte[] waiting;

	/** Offers MAC and STATUS. */
	VirtioNet(Rv32 cpu, Nic nic) {
		super(cpu, 1, 2, 256, 1 << 5 | 1 << 16);
		this.nic = nic;
	}

	@Override
	int config(int offset) {
		byte[] mac = nic.mac();
		return switch (offset) {
			case 0 -> mac[0] & 255 | (mac[1] & 255) << 8 | (mac[2] & 255) << 16 | mac[3] << 24;
			// The link is up.
			case 4 -> mac[4] & 255 | (mac[5] & 255) << 8 | 1 << 16;
			default -> 0;
		};
	}

	@Override
	void notified(int index) {
		if (index == 1) transmit();
		// The network may have answered already.
		poll();
	}

	private void transmit() {
		Queue queue = queues[1];
		for (int n = 0, head; n < queue.size && (head = next(queue)) >= 0; n++) {
			int total = 0;
			boolean ok = chain(queue, head);
			for (int i = 0; ok && i < count; i++) {
				ok = !writable[i] && length[i] <= buffer.length - total;
				if (!ok) break;
				byte[] part = new byte[length[i]];
				cpu.copy(address[i], part, part.length, false);
				System.arraycopy(part, 0, buffer, total, part.length);
				total += part.length;
			}
			complete(queue, head, 0);
			if (ok && total > HEADER) nic.send(java.util.Arrays.copyOfRange(buffer, HEADER, total));
		}
	}

	void poll() {
		if (!running()) {
			waiting = null;
			while (nic.receive() != null) { }
			return;
		}
		Queue queue = queues[0];
		for (int n = 0; n < queue.size; n++) {
			if (waiting == null) waiting = nic.receive();
			if (waiting == null) return;
			int head = next(queue);
			if (head < 0) return;
			byte[] frame = waiting;
			waiting = null;
			byte[] data = new byte[HEADER + frame.length];
			// One buffer holds the frame.
			data[10] = 1;
			System.arraycopy(frame, 0, data, HEADER, frame.length);
			int done = 0;
			if (chain(queue, head)) {
				for (int i = 0; i < count && writable[i] && done < data.length; i++) {
					int size = Math.min(length[i], data.length - done);
					cpu.copy(address[i], java.util.Arrays.copyOfRange(data, done, done + size), size, true);
					done += size;
				}
			}
			complete(queue, head, done);
		}
	}
}
