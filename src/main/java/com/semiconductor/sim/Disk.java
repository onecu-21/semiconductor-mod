package com.semiconductor.sim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The contents of an SSD chip in a sparse file. Writes take effect at once, while the RAM of
 * the computer using it is only saved with the world. A stamp beside the file, dropped by the
 * first write after it, tells whether the two still belong together.
 */
public final class Disk implements AutoCloseable {
	private static final System.Logger LOG = System.getLogger(Disk.class.getName());
	private static final Map<Path, Disk> OPEN = new HashMap<>();

	private final Path file;
	private final Path stampFile;
	private final long bytes;
	private final FileChannel channel;
	/** 0 once something was written. */
	private long stamp;
	private boolean closed;

	private Disk(Path file, long bytes) throws IOException {
		this.file = file;
		this.bytes = bytes;
		stampFile = file.resolveSibling(file.getFileName() + ".stamp");
		Files.createDirectories(file.getParent());
		channel = Files.exists(file) ? FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)
				: FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.SPARSE, StandardOpenOption.READ, StandardOpenOption.WRITE);
		if (Files.exists(stampFile) && Files.size(stampFile) == 8) {
			stamp = ByteBuffer.wrap(Files.readAllBytes(stampFile)).getLong();
		}
	}

	/** Opens or creates the file. Only one computer may use it at a time. */
	public static Disk open(Path path, long bytes) {
		Path file = path.toAbsolutePath().normalize();
		synchronized (OPEN) {
			if (OPEN.containsKey(file)) throw new SimException("another board is using this SSD");
			try {
				Disk disk = new Disk(file, bytes);
				OPEN.put(file, disk);
				return disk;
			} catch (IOException e) {
				throw new SimException("cannot open the SSD: " + e.getMessage());
			}
		}
	}

	/** For a world that is gone, whatever its boards did. */
	public static void closeAll() {
		List<Disk> left;
		synchronized (OPEN) {
			left = List.copyOf(OPEN.values());
		}
		left.forEach(Disk::close);
	}

	public long bytes() {
		return bytes;
	}

	private boolean outside(long offset, int length) {
		return closed || offset < 0 || length < 0 || offset > bytes - length;
	}

	/** Fills the first bytes of the buffer. Space never written reads as zeros. */
	synchronized boolean read(long offset, byte[] data, int length) {
		if (outside(offset, length)) return false;
		try {
			var buffer = ByteBuffer.wrap(data, 0, length);
			while (buffer.hasRemaining()) {
				if (channel.read(buffer, offset + buffer.position()) < 0) break;
			}
			java.util.Arrays.fill(data, buffer.position(), length, (byte) 0);
			return true;
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "SSD read failed", e);
			return false;
		}
	}

	synchronized boolean write(long offset, byte[] data, int length) {
		if (outside(offset, length)) return false;
		try {
			// Formatting writes many zeros over space that is still a hole.
			if (zero(data, length)) {
				byte[] old = new byte[length];
				if (read(offset, old, length) && zero(old, length)) return true;
			}
			if (stamp != 0) {
				Files.deleteIfExists(stampFile);
				stamp = 0;
			}
			var buffer = ByteBuffer.wrap(data, 0, length);
			while (buffer.hasRemaining()) channel.write(buffer, offset + buffer.position());
			return true;
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "SSD write failed", e);
			return false;
		}
	}

	private static boolean zero(byte[] data, int length) {
		for (int i = 0; i < length; i++) {
			if (data[i] != 0) return false;
		}
		return true;
	}

	/** Names the current contents. The next write invalidates it. Never 0 unless the file cannot be written. */
	public synchronized long stamp() {
		if (stamp == 0 && !closed) {
			long next = ThreadLocalRandom.current().nextLong() | 1;
			try {
				Files.write(stampFile, ByteBuffer.allocate(8).putLong(next).array());
				stamp = next;
			} catch (IOException e) {
				LOG.log(System.Logger.Level.WARNING, "Cannot mark the SSD as saved", e);
			}
		}
		return stamp;
	}

	/** Keeps the stamp readable, for a save that follows. */
	@Override
	public synchronized void close() {
		if (closed) return;
		stamp();
		closed = true;
		try {
			channel.close();
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Cannot close the SSD", e);
		}
		synchronized (OPEN) {
			OPEN.remove(file);
		}
	}
}
