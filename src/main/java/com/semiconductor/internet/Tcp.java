package com.semiconductor.internet;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The gateway's end of a TCP connection that a computer opened. Between the two is only a
 * queue, so frames never change order and are lost only when it is full.
 */
final class Tcp {
	static final int FIN = 1, SYN = 2, RST = 4, PSH = 8, ACK = 16;
	private static final int IN = 65535;
	private static final int OUT = 1 << 17;
	private static final long FIRST_RETRY = 1_000, LAST_RETRY = 8_000, GIVE_UP = 120_000, IDLE = 600_000;

	/** Bytes in the order they came. */
	private static final class Ring {
		private final byte[] data;
		private int head, count;

		Ring(int size) {
			data = new byte[size];
		}

		int free() {
			return data.length - count;
		}

		void add(byte[] from, int at, int length) {
			int tail = (head + count) % data.length;
			int first = Math.min(length, data.length - tail);
			System.arraycopy(from, at, data, tail, first);
			System.arraycopy(from, at + first, data, 0, length - first);
			count += length;
		}

		void peek(int skip, byte[] to, int at, int length) {
			int start = (head + skip) % data.length;
			int first = Math.min(length, data.length - start);
			System.arraycopy(data, start, to, at, first);
			System.arraycopy(data, 0, to, at + first, length - first);
		}

		void drop(int length) {
			head = (head + length) % data.length;
			count -= length;
		}
	}

	private final Gateway gateway;
	final Internet.Host host;
	final int address, port, guestPort;

	private final Ring out = new Ring(OUT), in = new Ring(IN);
	/** The oldest byte not acknowledged, and the next to send. The SYN and FIN count as one each. */
	private int unacked, next;
	private int window, segment = 536, repeated;
	private boolean accepted, open, outClosed, finSent, finAcked;
	private int expected;
	private boolean inClosed, dead;
	private long progress = now(), retry = FIRST_RETRY;

	Tcp(Gateway gateway, Internet.Host host, int address, int port, int guestPort, byte[] frame, int tcp, int data) {
		this.gateway = gateway;
		this.host = host;
		this.address = address;
		this.port = port;
		this.guestPort = guestPort;
		expected = Internet.word(frame, tcp + 4) + 1;
		window = Internet.half(frame, tcp + 14);
		unacked = next = ThreadLocalRandom.current().nextInt();
		for (int i = tcp + 20; i + 3 < data && frame[i] != 0; i += frame[i] == 1 ? 1 : Math.max(2, frame[i + 1] & 255)) {
			if (frame[i] == 2) segment = Math.clamp(Internet.half(frame, i + 2), 64, 1460);
		}
	}

	private static long now() {
		return System.nanoTime() / 1_000_000;
	}

	/** Answers the computer. Until then it keeps waiting. */
	synchronized void accept() {
		if (dead) return;
		accepted = true;
		next = unacked + 1;
		progress = now();
		emit(SYN | ACK, unacked, 0, 0);
	}

	/** Refuses or breaks the connection. */
	synchronized void abort() {
		if (dead) return;
		emit(RST | ACK, next, 0, 0);
		die();
	}

	/** Without a word, for a computer that is gone. */
	synchronized void die() {
		dead = true;
		gateway.forget(this);
		notifyAll();
	}

	synchronized void receive(byte[] frame, int tcp, int data, int length) {
		if (dead) return;
		int flags = frame[tcp + 13];
		int seq = Internet.word(frame, tcp + 4);
		if ((flags & RST) != 0) {
			die();
			return;
		}
		if (!accepted) return;
		if ((flags & SYN) != 0) {
			if (!open) emit(SYN | ACK, unacked, 0, 0);
			return;
		}
		if ((flags & ACK) == 0) return;
		int before = window;
		window = Internet.half(frame, tcp + 14);
		int acked = Internet.word(frame, tcp + 8) - unacked;
		if (acked > 0 && acked <= next - unacked) {
			unacked += acked;
			if (!open) {
				open = true;
				acked--;
			}
			int bytes = Math.min(acked, out.count);
			out.drop(bytes);
			if (acked > bytes) finAcked = true;
			repeated = 0;
			progress = now();
			retry = FIRST_RETRY;
			notifyAll();
		} else if (acked == 0 && length == 0 && next != unacked && window == before && (flags & FIN) == 0 && ++repeated == 3) {
			again();
		}
		boolean reply = length > 0 || (flags & FIN) != 0;
		int skip = expected - seq;
		if (length > 0 && skip >= 0 && skip < length && !inClosed) {
			int bytes = Math.min(length - skip, in.free());
			in.add(frame, data + skip, bytes);
			expected += bytes;
			progress = now();
			notifyAll();
		}
		if ((flags & FIN) != 0 && seq + length == expected && !inClosed) {
			expected++;
			inClosed = true;
			notifyAll();
		}
		if (reply) emit(ACK, next, 0, 0);
		push();
		if (finAcked && inClosed) die();
	}

	/** Sends from the oldest byte on once more. */
	private void again() {
		if (!open) {
			emit(SYN | ACK, unacked, 0, 0);
			return;
		}
		next = unacked;
		finSent = false;
		push();
	}

	private void push() {
		if (!open || dead) return;
		while (!finSent) {
			int sent = next - unacked;
			int size = Math.min(Math.min(out.count - sent, segment), window - sent);
			if (size <= 0) break;
			emit(ACK | PSH, next, sent, size);
			next += size;
		}
		if (outClosed && !finSent && next - unacked == out.count) {
			emit(ACK | FIN, next, 0, 0);
			next++;
			finSent = true;
		}
	}

	private void emit(int flags, int seq, int skip, int size) {
		int options = (flags & SYN) != 0 ? 4 : 0;
		byte[] body = new byte[20 + options + size];
		put(body, 0, port, 2);
		put(body, 2, guestPort, 2);
		put(body, 4, seq, 4);
		put(body, 8, expected, 4);
		body[12] = (byte) (body.length - size << 2);
		body[13] = (byte) flags;
		put(body, 14, in.free(), 2);
		if (options > 0) put(body, 20, 2 << 24 | 4 << 16 | 1460, 4);
		if (size > 0) out.peek(skip, body, 20 + options, size);
		gateway.reply(host, address, 6, body);
	}

	static void put(byte[] data, int at, int value, int bytes) {
		for (int i = 0; i < bytes; i++) data[at + i] = (byte) (value >>> (bytes - 1 - i) * 8);
	}

	/** Called about twice a second. */
	synchronized void tick() {
		if (dead || !accepted) return;
		long quiet = now() - progress;
		boolean waiting = next != unacked;
		if (quiet > (waiting ? GIVE_UP : IDLE)) {
			abort();
		} else if (waiting && quiet > retry) {
			retry = quiet + Math.min(LAST_RETRY, retry);
			again();
			// A window that has closed meanwhile lets nothing through.
			if (next == unacked) probe();
		} else if (!waiting && open && window == 0 && out.count > 0) {
			probe();
		}
	}

	private void probe() {
		if (out.count == 0) return;
		emit(ACK | PSH, next, next - unacked, 1);
		next++;
	}

	private void pause() throws IOException {
		try {
			wait();
		} catch (InterruptedException e) {
			throw new InterruptedIOException();
		}
	}

	final InputStream input = new InputStream() {
		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
		}

		@Override
		public int read(byte[] data, int at, int length) throws IOException {
			synchronized (Tcp.this) {
				while (in.count == 0 && !inClosed && !dead) pause();
				if (in.count == 0) {
					if (!inClosed) throw new IOException("connection lost");
					return -1;
				}
				boolean full = in.free() < 1460;
				int size = Math.min(length, in.count);
				in.peek(0, data, at, size);
				in.drop(size);
				if (full && in.free() >= 1460 && !dead) emit(ACK, next, 0, 0);
				return size;
			}
		}
	};

	final OutputStream output = new OutputStream() {
		@Override
		public void write(int value) throws IOException {
			write(new byte[] {(byte) value}, 0, 1);
		}

		@Override
		public void write(byte[] data, int at, int length) throws IOException {
			synchronized (Tcp.this) {
				while (length > 0) {
					while (out.free() == 0 && !dead) pause();
					if (dead || outClosed) throw new IOException("connection lost");
					if (next == unacked) progress = now();
					int size = Math.min(length, out.free());
					out.add(data, at, size);
					at += size;
					length -= size;
					push();
				}
			}
		}

		/** Ends this direction once everything has arrived. */
		@Override
		public void close() {
			synchronized (Tcp.this) {
				if (outClosed || dead) return;
				outClosed = true;
				if (next == unacked) progress = now();
				push();
			}
		}
	};
}
