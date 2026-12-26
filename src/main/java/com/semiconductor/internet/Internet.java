package com.semiconductor.internet;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import com.semiconductor.sim.Nic;
import com.semiconductor.sim.SimException;

/**
 * MarkNet: joins the network chips in a world that share a run of LAN cable. Computers send each
 * other plain IPv4. On a cable with a router, the {@link Gateway} does the rest.
 *
 * <p>A computer between two runs of cable keeps them apart, unless it asks its chip to pass
 * everything on. Then it also gets the connections to one port that go through it, whoever
 * they are for. What goes to the router stays private: it may be for the real internet.
 */
public final class Internet implements AutoCloseable {
	/** 10.0.0.1 */
	static final int GATEWAY = 0x0a000001;
	/** 10.255.255.254, where a computer talks to its own network chip. */
	static final int CHIP = 0x0afffffe;
	private static final long TAP_NANOS = 10_000_000_000L;
	private static final int TAPPED_CONNECTIONS = 1024;
	private static final int MAX_HOSTS = 65534;
	private static final int QUEUED_FRAMES = 1024;
	private static final Map<MinecraftServer, Internet> WORLDS = new WeakHashMap<>();

	/** The connections to one port that a computer in the middle takes over, and the port it takes them on. */
	private record Tap(int port, int listener, long until) {}

	/** Where a computer gets to: for each other one, the one in the middle that is nearest, if any. */
	private record Routes(Map<Integer, Optional<Host>> hosts, boolean router) {}

	/** One computer's connection. */
	final class Host implements Nic {
		final String id;
		final int number;
		private final BlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(QUEUED_FRAMES);
		/** The runs of cable it touches, and whether there is a router on each. */
		private volatile Map<String, Boolean> cables = Map.of();
		private volatile Tap tap;
		/** Computer and port to the address and port it wanted. */
		private final Map<Integer, long[]> tapped = Collections.synchronizedMap(new LinkedHashMap<>() {
			@Override
			protected boolean removeEldestEntry(Map.Entry<Integer, long[]> eldest) {
				return size() > TAPPED_CONNECTIONS;
			}
		});

		private Host(String id, int number) {
			this.id = id;
			this.number = number;
		}

		int ip() {
			return 10 << 24 | number;
		}

		@Override
		public byte[] mac() {
			return Internet.mac(ip());
		}

		@Override
		public void send(byte[] frame) {
			if (hosts.get(number) == this) route(this, frame);
		}

		@Override
		public byte[] receive() {
			return frames.poll();
		}

		/** A computer that does not keep up loses frames, as on a real network. */
		void deliver(byte[] frame) {
			frames.offer(frame);
		}

		@Override
		public void close() {
			if (hosts.remove(number, this)) {
				changed();
				gateway.dropped(this);
			}
		}
	}

	private final Path file;
	/** The id of computer 2 comes first. */
	private final List<String> ids = new ArrayList<>();
	final Map<Integer, Host> hosts = new ConcurrentHashMap<>();
	private final Gateway gateway;
	/** Worked out when needed, and replaced when anything changes. */
	private volatile Map<Host, Routes> routes = new ConcurrentHashMap<>();

	/**
	 * @param file remembers which chip has which address; null to forget
	 * @param reachable which addresses of the real internet may be used, or null for none of it
	 */
	public Internet(Path file, Predicate<InetAddress> reachable) {
		this.file = file;
		if (file != null && Files.exists(file)) {
			try {
				ids.addAll(Files.readAllLines(file));
			} catch (IOException e) {
				throw new SimException("cannot read the network's addresses: " + e.getMessage());
			}
		}
		gateway = new Gateway(this, reachable);
	}

	/**
	 * The real internet is there in singleplayer. A dedicated server has to allow it, since
	 * its players would be using the server's connection.
	 */
	public static synchronized Internet of(MinecraftServer server) {
		return WORLDS.computeIfAbsent(server, s -> {
			String setting = System.getProperty("semiconductor.internet");
			boolean outside = setting == null ? !s.isDedicatedServer() : Boolean.parseBoolean(setting);
			return new Internet(s.getWorldPath(LevelResource.ROOT).resolve("semiconductor").resolve("network.txt"),
					outside ? Address::isPublic : null);
		});
	}

	public static synchronized void stop(MinecraftServer server) {
		Internet internet = WORLDS.remove(server);
		if (internet != null) internet.close();
	}

	/** Connects the chip with this id, which keeps its address for good. */
	public synchronized Nic connect(String id) {
		if (!id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
			throw new SimException("this network chip has no address; fabricate it again");
		}
		int index = ids.indexOf(id);
		if (index < 0) {
			if (ids.size() + 2 > MAX_HOSTS) throw new SimException("the network has no addresses left");
			try {
				if (file != null) {
					Files.createDirectories(file.getParent());
					Files.writeString(file, id + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
				}
			} catch (IOException e) {
				throw new SimException("cannot save the network's addresses: " + e.getMessage());
			}
			index = ids.size();
			ids.add(id);
		}
		Host host = new Host(id, index + 2);
		if (hosts.putIfAbsent(host.number, host) != null) {
			throw new SimException("another board is using this network chip");
		}
		changed();
		return host;
	}

	/** Tells which runs of cable a chip is on now, by any name, and whether each has a router. */
	public void plug(Nic nic, Map<String, Boolean> cables) {
		if (nic instanceof Host host && !host.cables.equals(cables)) {
			host.cables = Map.copyOf(cables);
			changed();
		}
	}

	/** How many computers are on any of these runs of cable. */
	public int count(Set<String> cables) {
		return (int) hosts.values().stream().filter(h -> h.cables.keySet().stream().anyMatch(cables::contains)).count();
	}

	public boolean outside() {
		return gateway.outside();
	}

	private void changed() {
		routes = new ConcurrentHashMap<>();
	}

	/** Forgets computers in the middle that no longer pass anything on. */
	void tick() {
		for (Host host : hosts.values()) {
			Tap tap = host.tap;
			if (tap != null && System.nanoTime() - tap.until > 0) {
				host.tap = null;
				changed();
			}
		}
	}

	private Routes routes(Host from) {
		return routes.computeIfAbsent(from, f -> {
			var found = new HashMap<Integer, Optional<Host>>();
			var seen = new HashMap<String, Optional<Host>>();
			var open = new ArrayDeque<String>();
			boolean router = false;
			for (String cable : f.cables.keySet()) {
				seen.put(cable, Optional.empty());
				open.add(cable);
			}
			while (!open.isEmpty()) {
				String cable = open.remove();
				Optional<Host> middle = seen.get(cable);
				for (Host host : hosts.values()) {
					Boolean routed = host.cables.get(cable);
					if (routed == null) continue;
					router |= routed;
					if (host == f || found.putIfAbsent(host.number, middle) != null || host.tap == null) continue;
					for (String next : host.cables.keySet()) {
						if (seen.putIfAbsent(next, Optional.of(middle.orElse(host))) == null) open.add(next);
					}
				}
			}
			return new Routes(found, router);
		});
	}

	boolean routed(Host host) {
		return routes(host).router;
	}

	/** The numbers of the computers that this one can reach, and its own. */
	List<Integer> neighbors(Host host) {
		return Stream.concat(Stream.of(host.number), routes(host).hosts.keySet().stream()).sorted().toList();
	}

	/** Shows the address, so that a computer knows its own: 02:05 and then the IPv4 address. */
	static byte[] mac(int ip) {
		return new byte[] {2, 5, (byte) (ip >> 24), (byte) (ip >> 16), (byte) (ip >> 8), (byte) ip};
	}

	static int word(byte[] data, int at) {
		return (data[at] & 255) << 24 | (data[at + 1] & 255) << 16 | half(data, at + 2);
	}

	static int half(byte[] data, int at) {
		return (data[at] & 255) << 8 | data[at + 1] & 255;
	}

	private void route(Host from, byte[] frame) {
		if (frame.length < 34 || word(frame, 8) != from.ip()) return;
		int type = half(frame, 12);
		if (type == 0x0806 && frame.length >= 42) {
			// Asking for an address or answering, as the sender it is.
			if (word(frame, 28) != from.ip()) return;
			int target = word(frame, 38);
			if (target == CHIP || target == GATEWAY && routed(from)) {
				if (half(frame, 20) != 1) return;
				byte[] reply = frame.clone();
				System.arraycopy(from.mac(), 0, reply, 0, 6);
				System.arraycopy(mac(target), 0, reply, 6, 6);
				reply[21] = 2;
				System.arraycopy(mac(target), 0, reply, 22, 6);
				System.arraycopy(frame, 38, reply, 28, 4);
				System.arraycopy(from.mac(), 0, reply, 32, 6);
				System.arraycopy(frame, 28, reply, 38, 4);
				from.deliver(reply);
			} else {
				forward(from, target, frame);
			}
		} else if (type == 0x0800 && word(frame, 26) == from.ip()) {
			int to = word(frame, 2);
			if (half(frame, 0) != 0x0205) return;
			if (to == CHIP) control(from, frame);
			else if (to == GATEWAY && routed(from)) gateway.receive(from, frame);
			else forward(from, to, frame);
		}
	}

	private void forward(Host from, int ip, byte[] frame) {
		Host to = ip >>> 16 == 10 << 8 ? hosts.get(ip & 0xffff) : null;
		if (to == null || to == from) return;
		Optional<Host> middle = routes(from).hosts.get(to.number);
		if (middle == null) return;
		int tcp = 14 + (frame[14] & 15) * 4;
		if (half(frame, 12) == 0x0800 && frame[23] == 6 && (half(frame, 20) & 0x1fff) == 0 && tcp >= 34 && tcp + 20 <= frame.length) {
			int port = half(frame, tcp), wanted = half(frame, tcp + 2);
			Tap tap = middle.map(h -> h.tap).orElse(null);
			if (tap != null && wanted == tap.port) {
				Host host = middle.get();
				int key = from.number << 16 | port;
				// The start of a connection.
				if ((frame[tcp + 13] & 0x12) == 2) host.tapped.put(key, new long[] {word(frame, 30), wanted});
				if (host.tapped.containsKey(key)) {
					redirect(frame, 30, host.ip(), tcp + 2, tap.listener);
					System.arraycopy(host.mac(), 0, frame, 0, 6);
					host.deliver(frame);
					return;
				}
			}
			// The answer comes from whom it was meant for.
			long[] meant = from.tap != null && port == from.tap.listener ? from.tapped.get(to.number << 16 | wanted) : null;
			if (meant != null) {
				redirect(frame, 26, (int) meant[0], tcp, (int) meant[1]);
				System.arraycopy(mac((int) meant[0]), 0, frame, 6, 6);
			}
		}
		to.deliver(frame);
	}

	/** Changes an address and a port of a TCP packet, and both checksums with them. */
	private static void redirect(byte[] frame, int ipAt, int ip, int portAt, int port) {
		int tcp = 14 + (frame[14] & 15) * 4;
		int address = (~half(frame, ipAt) & 0xffff) + (~half(frame, ipAt + 2) & 0xffff) + (ip >>> 16) + (ip & 0xffff);
		int both = address + (~half(frame, portAt) & 0xffff) + port;
		Tcp.put(frame, 24, Gateway.fold((~half(frame, 24) & 0xffff) + address), 2);
		Tcp.put(frame, tcp + 16, Gateway.fold((~half(frame, tcp + 16) & 0xffff) + both), 2);
		Tcp.put(frame, ipAt, ip, 4);
		Tcp.put(frame, portAt, port, 2);
	}

	/**
	 * A computer's word to its own chip, by UDP. T, a port and a listener: pass everything on, and
	 * give me the connections to that port; to be repeated. Q, an address and a port: whom did that
	 * one want? Port 0 stops it.
	 */
	private void control(Host host, byte[] frame) {
		int udp = 14 + (frame[14] & 15) * 4, data = udp + 8;
		if (frame[23] != 17 || udp < 34 || data + 5 > frame.length || (half(frame, 20) & 0x3fff) != 0) return;
		byte[] answer;
		if (frame[data] == 'T') {
			int port = half(frame, data + 1), listener = half(frame, data + 3);
			boolean before = host.tap != null;
			host.tap = port == 0 || listener == 0 ? null : new Tap(port, listener, System.nanoTime() + TAP_NANOS);
			if (before != (host.tap != null)) changed();
			answer = new byte[] {(byte) host.cables.size()};
		} else if (frame[data] == 'Q' && data + 7 <= frame.length) {
			long[] meant = host.tapped.get((word(frame, data + 1) & 0xffff) << 16 | half(frame, data + 5));
			answer = new byte[6];
			if (meant != null) {
				Tcp.put(answer, 0, (int) meant[0], 4);
				Tcp.put(answer, 4, (int) meant[1], 2);
			}
		} else {
			return;
		}
		byte[] body = new byte[8 + answer.length];
		Tcp.put(body, 0, half(frame, udp + 2), 2);
		Tcp.put(body, 2, half(frame, udp), 2);
		Tcp.put(body, 4, body.length, 2);
		System.arraycopy(answer, 0, body, 8, answer.length);
		gateway.reply(host, CHIP, 17, body);
	}

	@Override
	public void close() {
		List.copyOf(hosts.values()).forEach(Host::close);
		gateway.close();
	}
}
