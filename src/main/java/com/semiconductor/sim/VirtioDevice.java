package com.semiconductor.sim;

/** The registers and queues every virtio-mmio (version 2) device has. */
abstract class VirtioDevice {
	static final class Queue {
		int size, ready, descriptors, available, used, position;
	}

	final Rv32 cpu;
	final Queue[] queues;
	private final int id, queueMax, features;
	int featureSelect, status, interrupt, select;

	/** The descriptors of the request that {@link #chain} read. */
	final int[] address, length;
	final boolean[] writable;
	int count;

	/** @param features the lower word; VERSION_1 is always offered */
	VirtioDevice(Rv32 cpu, int id, int queues, int queueMax, int features) {
		this.cpu = cpu;
		this.id = id;
		this.queueMax = queueMax;
		this.features = features;
		this.queues = new Queue[queues];
		for (int i = 0; i < queues; i++) this.queues[i] = new Queue();
		address = new int[queueMax];
		length = new int[queueMax];
		writable = new boolean[queueMax];
	}

	/** A word of the configuration that is particular to the device. */
	abstract int config(int offset);

	abstract void notified(int queue);

	private Queue selected() {
		return select >= 0 && select < queues.length ? queues[select] : null;
	}

	int read(int offset) {
		Queue queue = selected();
		return switch (offset) {
			case 0x000 -> 0x74726976;
			case 0x004 -> 2;
			case 0x008 -> id;
			case 0x00c -> 0x494d4553;
			case 0x010 -> featureSelect == 0 ? features : featureSelect == 1 ? 1 : 0;
			case 0x034 -> queue == null ? 0 : queueMax;
			case 0x044 -> queue == null ? 0 : queue.ready;
			case 0x060 -> interrupt;
			case 0x070 -> status;
			default -> offset >= 0x100 ? config(offset - 0x100) : 0;
		};
	}

	void write(int offset, int value) {
		Queue queue = selected();
		switch (offset) {
			case 0x014 -> featureSelect = value;
			case 0x030 -> select = value;
			case 0x050 -> {
				if (value >= 0 && value < queues.length) notified(value);
			}
			case 0x064 -> interrupt &= ~value;
			case 0x070 -> {
				status = value;
				if (value == 0) {
					interrupt = select = featureSelect = 0;
					for (int i = 0; i < queues.length; i++) queues[i] = new Queue();
				}
			}
			default -> {
				if (queue == null) return;
				switch (offset) {
					case 0x038 -> resize(queue, value);
					case 0x044 -> queue.ready = value & 1;
					case 0x080 -> queue.descriptors = value;
					case 0x090 -> queue.available = value;
					case 0x0a0 -> queue.used = value;
					default -> { }
				}
			}
		}
	}

	void resize(Queue queue, int value) {
		queue.size = Integer.bitCount(value) == 1 && value > 0 && value <= queueMax ? value : 0;
	}

	boolean running() {
		return (status & 4) != 0;
	}

	private boolean usable(Queue q) {
		return q.ready != 0 && q.size != 0 && running() && cpu.inRam(q.descriptors, q.size * 16)
				&& cpu.inRam(q.available, 4 + q.size * 2) && cpu.inRam(q.used, 4 + q.size * 8)
				&& (q.descriptors & 15) == 0 && (q.available & 1) == 0 && (q.used & 3) == 0;
	}

	/** The first descriptor of the next request, or -1. */
	int next(Queue q) {
		return usable(q) && half(q.available + 2) != q.position ? half(q.available + 4 + q.position % q.size * 2) : -1;
	}

	void complete(Queue q, int head, int written) {
		int entry = q.used + 4 + q.position % q.size * 8;
		cpu.setWord(entry, head);
		cpu.setWord(entry + 4, written);
		q.position = q.position + 1 & 0xffff;
		cpu.setWord(q.used, q.position << 16);
		interrupt |= 1;
	}

	private int half(int at) {
		return cpu.word(at & ~3) >>> (at & 2) * 8 & 0xffff;
	}

	/** Reads the descriptors of a request. False if they make no sense. */
	boolean chain(Queue q, int head) {
		count = 0;
		for (int index = head, flags = 1; (flags & 1) != 0; count++) {
			if (index >= q.size || count == q.size) return false;
			int at = q.descriptors + index * 16;
			address[count] = cpu.word(at);
			length[count] = cpu.word(at + 8);
			flags = cpu.word(at + 12);
			if (cpu.word(at + 4) != 0 || !cpu.inRam(address[count], length[count])) return false;
			writable[count] = (flags & 2) != 0;
			index = flags >>> 16;
		}
		return true;
	}
}
