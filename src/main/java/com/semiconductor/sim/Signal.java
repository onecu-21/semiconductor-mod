package com.semiconductor.sim;

import java.util.ArrayList;
import java.util.List;

/** Reads up to 64 bits scattered over value slots into one long. */
final class Signal {
	final int width;
	private final long constant;
	/** Parallel arrays, one entry per contiguous run of bits. */
	final int[] slot;
	private final int[] from;
	private final int[] to;
	private final long[] mask;

	/** @param source for each net: slot in the upper bits, bit index in the low 6 */
	Signal(int[] bits, int offset, int width, int[] source) {
		if (width > 64) {
			throw new SimException("signals wider than 64 bits are not supported");
		}
		this.width = width;
		long constant = 0;
		List<int[]> runs = new ArrayList<>();
		for (int i = 0; i < width; i++) {
			int net = bits[offset + i];
			if (net == Netlist.ONE) {
				constant |= 1L << i;
				continue;
			}
			// Undriven nets read as zero.
			if (net == Netlist.ZERO || source[net] < 0) {
				continue;
			}
			int s = source[net] >>> 6;
			int bit = source[net] & 63;
			int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
			if (last != null && last[0] == s && last[1] + last[3] == bit && last[2] + last[3] == i) {
				last[3]++;
			} else {
				runs.add(new int[] {s, bit, i, 1});
			}
		}
		this.constant = constant;
		int n = runs.size();
		slot = new int[n];
		from = new int[n];
		to = new int[n];
		mask = new long[n];
		for (int i = 0; i < n; i++) {
			int[] run = runs.get(i);
			slot[i] = run[0];
			from[i] = run[1];
			to[i] = run[2];
			mask[i] = mask(run[3]);
		}
	}

	/** A single bit repeated across the whole bus, e.g. a RAM write enable. */
	boolean broadcast() {
		if (width < 2 || runs() != width) {
			return false;
		}
		for (int i = 1; i < width; i++) {
			if (slot[i] != slot[0] || from[i] != from[0]) {
				return false;
			}
		}
		return true;
	}

	int runs() {
		return slot.length;
	}

	long constant() {
		return constant;
	}

	int from(int run) {
		return from[run];
	}

	int to(int run) {
		return to[run];
	}

	long runMask(int run) {
		return mask[run];
	}

	static long mask(int width) {
		return width >= 64 ? -1L : (1L << width) - 1;
	}

	long read(long[] values) {
		long result = constant;
		for (int i = 0; i < slot.length; i++) {
			result |= ((values[slot[i]] >>> from[i]) & mask[i]) << to[i];
		}
		return result;
	}

	/** The value sign-extended to 64 bits. */
	long readSigned(long[] values) {
		long value = read(values);
		if (width == 0 || width == 64) {
			return value;
		}
		int shift = 64 - width;
		return value << shift >> shift;
	}
}
