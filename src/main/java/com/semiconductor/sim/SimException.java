package com.semiconductor.sim;

/** A netlist that cannot be simulated; the message is shown to the player. */
public class SimException extends RuntimeException {
	public SimException(String message) {
		super(message);
	}
}
