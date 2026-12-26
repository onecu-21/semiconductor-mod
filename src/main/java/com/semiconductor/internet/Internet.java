package com.semiconductor.internet;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import com.semiconductor.sim.Nic;
import com.semiconductor.sim.SimException;

/** Joins every network chip in a world. Computers send each other plain IPv4; the {@link Gateway} does the rest. */
public final class Internet implements AutoCloseable {
	/** 10.0.0.1 */
	static final int GATEWAY = 0x0a000001;
	private static final int MAX_HOSTS = 65534;
	private static final int QUEUED_FRAMES = 1024;
	private static final Map<MinecraftServer, Internet> WORLDS = new WeakHashMap<>();

	/** One computer's connection. */
	final class Host implements Nic {
		final String id;
		final int number;
		private final BlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(QUEUED_FRAMES);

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
			if (hosts.remove(number, this)) gateway.dropped(this);
		}
	}

	private final Path file;
	/** The id of computer 2 comes first. */
	private final List<String> ids = new ArrayList<>();
	final Map<Integer, Host> hosts = new ConcurrentHashMap<>();
	private final Gateway gateway;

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
		return host;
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
			if (target == GATEWAY && half(frame, 20) == 1) {
				byte[] reply = frame.clone();
				System.arraycopy(from.mac(), 0, reply, 0, 6);
				System.arraycopy(mac(GATEWAY), 0, reply, 6, 6);
				reply[21] = 2;
				System.arraycopy(mac(GATEWAY), 0, reply, 22, 6);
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
			if (to == GATEWAY) gateway.receive(from, frame);
			else forward(from, to, frame);
		}
	}

	private void forward(Host from, int ip, byte[] frame) {
		Host to = ip >>> 16 == 10 << 8 ? hosts.get(ip & 0xffff) : null;
		if (to != null && to != from) to.deliver(frame);
	}

	@Override
	public void close() {
		List.copyOf(hosts.values()).forEach(Host::close);
		gateway.close();
	}
}
