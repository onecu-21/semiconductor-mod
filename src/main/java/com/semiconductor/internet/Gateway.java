package com.semiconductor.internet;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Predicate;

/**
 * 10.0.0.1. It answers names, and stands in for everything Linux in the game cannot address by
 * itself: an IPv5, IPv6 or IPv7 address asked for as a name gets an IPv4 one. For the real
 * internet that is an alias, and the gateway makes the connection.
 */
final class Gateway implements AutoCloseable {
	/** 198.18.0.0/15, which no real computer has. */
	private static final int ALIASES = 198 << 24 | 18 << 16;
	private static final int MAX_ALIASES = 1 << 16;
	private static final int MAX_CONNECTIONS = 64;
	private static final int CONNECT_MILLIS = 8_000;

	private record Key(int host, int guestPort, int address, int port) {}

	private final Internet internet;
	private final Predicate<InetAddress> reachable;
	private final Map<Key, Tcp> connections = new ConcurrentHashMap<>();
	private final Map<Integer, InetAddress> aliases = new LinkedHashMap<>();
	private int nextAlias = 1;
	/** Lookups and pings under way outside. */
	private final Semaphore questions = new Semaphore(64);
	private final Thread clock;

	Gateway(Internet internet, Predicate<InetAddress> reachable) {
		this.internet = internet;
		this.reachable = reachable;
		clock = Thread.ofVirtual().name("semiconductor-gateway").start(() -> {
			try {
				while (true) {
					Thread.sleep(500);
					connections.values().forEach(Tcp::tick);
					internet.tick();
				}
			} catch (InterruptedException e) {
				// Closed.
			}
		});
	}

	/** Whether there is a real internet at all. */
	boolean outside() {
		return reachable != null;
	}

	boolean allowed(InetAddress address) {
		return outside() && reachable.test(address);
	}

	void forget(Tcp tcp) {
		connections.remove(new Key(tcp.host.number, tcp.guestPort, tcp.address, tcp.port), tcp);
	}

	void dropped(Internet.Host host) {
		connections.values().stream().filter(c -> c.host == host).forEach(Tcp::die);
	}

	@Override
	public void close() {
		clock.interrupt();
		connections.values().forEach(Tcp::die);
	}

	private synchronized int alias(InetAddress address) {
		for (var entry : aliases.entrySet()) {
			if (entry.getValue().equals(address)) return ALIASES + entry.getKey();
		}
		if (aliases.size() == MAX_ALIASES) aliases.remove(aliases.keySet().iterator().next());
		int number = nextAlias;
		nextAlias = nextAlias % (MAX_ALIASES * 2 - 2) + 1;
		aliases.put(number, address);
		return ALIASES + number;
	}

	private synchronized InetAddress real(int ip) {
		return (ip & 0xfffe0000) == ALIASES ? aliases.get(ip - ALIASES) : null;
	}

	/** An IPv4 frame addressed to the gateway or through it. */
	void receive(Internet.Host host, byte[] frame) {
		int ip = 14;
		int header = (frame[ip] & 15) * 4;
		int end = ip + Internet.half(frame, ip + 2);
		int data = ip + header;
		// Fragments are left out: everything here fits one frame.
		if (frame[ip] >> 4 != 4 || header < 20 || end > frame.length || data + 8 > end || (Internet.half(frame, ip + 6) & 0x3fff) != 0) return;
		int to = Internet.word(frame, ip + 16);
		boolean here = to == Internet.GATEWAY;
		InetAddress real = real(to);
		if (!here && real == null) {
			unreachable(host, frame, ip, header, end);
			return;
		}
		switch (frame[ip + 9]) {
			case 1 -> {
				if (frame[data] != 8) return;
				byte[] echo = Arrays.copyOfRange(frame, data, end);
				echo[0] = 0;
				if (here) reply(host, to, 1, echo);
				else ask(() -> {
					if (answers(real)) reply(host, to, 1, echo);
				});
			}
			case 6 -> tcp(host, frame, data, end, to, real);
			case 17 -> {
				if (here && Internet.half(frame, data + 2) == 53) {
					dns(host, Internet.half(frame, data), Arrays.copyOfRange(frame, data + 8, end));
				}
			}
			default -> { }
		}
	}

	private void ask(Runnable question) {
		if (!questions.tryAcquire()) return;
		Thread.ofVirtual().start(() -> {
			try {
				question.run();
			} finally {
				questions.release();
			}
		});
	}

	/** Java cannot send a real ping without being root, so it tries to connect. A refusal is an answer too. */
	private static boolean answers(InetAddress address) {
		for (int port : new int[] {443, 80, 53}) {
			try (Socket socket = new Socket()) {
				socket.connect(new InetSocketAddress(address, port), 1_500);
				return true;
			} catch (java.net.ConnectException e) {
				// Refused. Other failures are different exceptions.
				return true;
			} catch (IOException e) {
				// The next port.
			}
		}
		return false;
	}

	private void unreachable(Internet.Host host, byte[] frame, int ip, int header, int end) {
		if (frame[ip + 9] == 1 && frame[ip + header] != 8) return;
		byte[] quoted = Arrays.copyOfRange(frame, ip, Math.min(end, ip + header + 8));
		byte[] body = new byte[8 + quoted.length];
		body[0] = 3;
		System.arraycopy(quoted, 0, body, 8, quoted.length);
		reply(host, Internet.GATEWAY, 1, body);
	}

	/** Sends a packet, filling in the checksum of its ICMP, UDP or TCP header. It is lost if the cable is gone. */
	void reply(Internet.Host host, int from, int protocol, byte[] body) {
		if (from != Internet.CHIP && !internet.routed(host)) return;
		int at = switch (protocol) {
			case 1 -> 2;
			case 6 -> 16;
			default -> 6;
		};
		body[at] = body[at + 1] = 0;
		int sum = sum(body, 0, body.length);
		if (protocol != 1) sum += (from >>> 16) + (from & 0xffff) + (host.ip() >>> 16) + (host.ip() & 0xffff) + protocol + body.length;
		Tcp.put(body, at, fold(sum), 2);
		byte[] frame = new byte[34 + body.length];
		System.arraycopy(host.mac(), 0, frame, 0, 6);
		System.arraycopy(Internet.mac(Internet.GATEWAY), 0, frame, 6, 6);
		frame[12] = 8;
		frame[14] = 0x45;
		Tcp.put(frame, 16, 20 + body.length, 2);
		frame[20] = 0x40;
		frame[22] = 64;
		frame[23] = (byte) protocol;
		Tcp.put(frame, 26, from, 4);
		Tcp.put(frame, 30, host.ip(), 4);
		Tcp.put(frame, 24, fold(sum(frame, 14, 34)), 2);
		System.arraycopy(body, 0, frame, 34, body.length);
		host.deliver(frame);
	}

	private static int sum(byte[] data, int from, int to) {
		int sum = 0;
		for (int i = from; i < to; i++) sum += (data[i] & 255) << ((i - from & 1) == 0 ? 8 : 0);
		return sum;
	}

	static int fold(int sum) {
		while (sum >>> 16 != 0) sum = (sum & 0xffff) + (sum >>> 16);
		return ~sum & 0xffff;
	}

	private void tcp(Internet.Host host, byte[] frame, int tcp, int end, int to, InetAddress real) {
		if (tcp + 20 > end) return;
		int data = tcp + (frame[tcp + 12] >> 2 & 60);
		if (data < tcp + 20 || data > end) return;
		int guestPort = Internet.half(frame, tcp), port = Internet.half(frame, tcp + 2);
		var key = new Key(host.number, guestPort, to, port);
		Tcp known = connections.get(key);
		if (known != null) {
			known.receive(frame, tcp, data, end - data);
			return;
		}
		int flags = frame[tcp + 13];
		if ((flags & Tcp.RST) != 0) return;
		var connection = new Tcp(this, host, to, port, guestPort, frame, tcp, data);
		if ((flags & (Tcp.SYN | Tcp.ACK)) != Tcp.SYN) {
			// From before the world was loaded again, perhaps.
			byte[] body = new byte[20];
			Tcp.put(body, 0, port, 2);
			Tcp.put(body, 2, guestPort, 2);
			Tcp.put(body, 4, Internet.word(frame, tcp + 8), 4);
			body[12] = 0x50;
			body[13] = Tcp.RST;
			reply(host, to, 6, body);
			return;
		}
		if (connections.keySet().stream().filter(k -> k.host == host.number).count() >= MAX_CONNECTIONS
				|| to == Internet.GATEWAY && port != 80 && port != Web.PLAIN && port != Web.SECURE) {
			connection.abort();
			return;
		}
		connections.put(key, connection);
		Thread.ofVirtual().start(() -> {
			try {
				if (real != null) relay(connection, real, port);
				else new Web(this, connection).serve();
			} catch (IOException | RuntimeException e) {
				connection.abort();
			}
		});
	}

	/** A socket to a public address. Mail is left out, since open relays get abused. */
	Socket connect(InetAddress address, int port) throws IOException {
		if (!allowed(address) || port == 25 || port < 1 || port > 65535) throw new IOException("not allowed");
		Socket socket = new Socket();
		try {
			socket.connect(new InetSocketAddress(address, port), CONNECT_MILLIS);
			return socket;
		} catch (IOException e) {
			socket.close();
			throw e;
		}
	}

	private void relay(Tcp connection, InetAddress address, int port) throws IOException {
		try (Socket socket = connect(address, port)) {
			connection.accept();
			Thread up = Thread.ofVirtual().start(() -> {
				try {
					connection.input.transferTo(socket.getOutputStream());
					socket.shutdownOutput();
				} catch (IOException e) {
					connection.abort();
					try {
						socket.close();
					} catch (IOException ignored) {
						// It is of no use any more.
					}
				}
			});
			socket.getInputStream().transferTo(connection.output);
			connection.output.close();
			up.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void dns(Internet.Host host, int port, byte[] query) {
		if (query.length < 17 || (query[2] & 0x80) != 0 || Internet.half(query, 4) != 1) return;
		var name = new StringBuilder();
		int at = 12;
		while (at < query.length && query[at] != 0) {
			int length = query[at++];
			if (length < 0 || length > 63 || at + length >= query.length) return;
			if (!name.isEmpty()) name.append('.');
			name.append(new String(query, at, length, StandardCharsets.ISO_8859_1));
			at += length;
		}
		int end = at + 5;
		if (end > query.length) return;
		boolean wanted = Internet.half(query, at + 1) == 1;
		String text = name.toString().toLowerCase(Locale.ROOT);
		Address address = address(text);
		if (address == null && text.endsWith(".ext") && outside()) {
			ask(() -> {
				InetAddress found = lookup(text.substring(0, text.length() - 4));
				answer(host, port, query, end, found == null ? 0 : alias(found), wanted);
			});
			return;
		}
		int ip = 0;
		if (address != null && address.outside()) {
			if (allowed(address.real())) ip = alias(address.real());
		} else if (address != null && address.host() > 0) {
			ip = 10 << 24 | address.host();
		}
		answer(host, port, query, end, ip, wanted);
	}

	private static Address address(String name) {
		if (name.equals("router")) return Address.parse("10.0.0.1");
		if (name.matches("pc[1-9][0-9]{0,4}")) {
			int number = Integer.parseInt(name.substring(2));
			return number < 65536 ? Address.parse("10.0." + (number >> 8) + "." + (number & 255)) : null;
		}
		// Not every program lets colons or five numbers through, so the commands in the game replace them.
		if (name.matches(".*\\.v[567]")) name = name.substring(0, name.length() - 3).replace('-', ':');
		return Address.parse(name);
	}

	/** A public address of a real name. IPv4 first, since it works everywhere. */
	InetAddress lookup(String name) {
		try {
			var found = List.of(InetAddress.getAllByName(name));
			return found.stream().filter(this::allowed).min(java.util.Comparator.comparing(a -> !(a instanceof Inet4Address))).orElse(null);
		} catch (IOException e) {
			return null;
		}
	}

	/** @param ip 0 if there is no such name */
	private void answer(Internet.Host host, int port, byte[] query, int end, int ip, boolean wanted) {
		boolean found = ip != 0 && wanted;
		byte[] body = new byte[8 + end + (found ? 16 : 0)];
		Tcp.put(body, 0, 53, 2);
		Tcp.put(body, 2, port, 2);
		Tcp.put(body, 4, body.length, 2);
		System.arraycopy(query, 0, body, 8, end);
		body[10] = (byte) (0x84 | query[2] & 1);
		body[11] = (byte) (0x80 | (ip == 0 ? 3 : 0));
		Tcp.put(body, 14, found ? 1 : 0, 2);
		Tcp.put(body, 16, 0, 4);
		if (found) {
			int at = 8 + end;
			Tcp.put(body, at, 0xc00c0001, 4);
			Tcp.put(body, at + 4, 1 << 16, 4);
			Tcp.put(body, at + 8, 5 << 16 | 4, 4);
			Tcp.put(body, at + 12, ip, 4);
		}
		reply(host, Internet.GATEWAY, 17, body);
	}

	List<Integer> online(Internet.Host host) {
		return internet.neighbors(host);
	}
}
