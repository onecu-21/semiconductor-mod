package com.semiconductor.sim;

/** The network's side of a network chip. */
public interface Nic extends AutoCloseable {
	/** Six bytes. */
	byte[] mac();

	/** An Ethernet frame from the computer. */
	void send(byte[] frame);

	/** The next frame for the computer, or null. */
	byte[] receive();

	@Override
	void close();
}
