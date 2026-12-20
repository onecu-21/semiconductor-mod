package com.semiconductor.sim;

import java.util.ArrayList;
import java.util.List;

/** The combinational Yosys cells, evaluated on longs. */
final class Gates {
	interface Op {
		long apply(long[] v);
	}

	/** A compiled cell: what it reads, how slow it is and how to evaluate it. */
	record Gate(int output, long mask, Op op, List<Signal> reads, int delay) {
		void eval(long[] v) {
			v[output] = op.apply(v) & mask;
		}
	}

	interface Signals {
		Signal of(int[] bits, int offset, int width);
	}

	private Gates() {
	}

	private static int log2(int n) {
		return 32 - Integer.numberOfLeadingZeros(Math.max(1, n - 1));
	}

	static Gate build(Netlist.Cell c, Signals signals, int output) {
		String type = c.type();
		int width = c.pin("Y").length;
		List<Signal> reads = new ArrayList<>();
		Signals in = (bits, offset, w) -> {
			Signal s = signals.of(bits, offset, w);
			reads.add(s);
			return s;
		};
		Op op;
		int delay = 1;
		if (type.equals("$mux") || type.equals("$pmux")) {
			Signal a = in.of(c.pin("A"), 0, width);
			int[] select = c.pin("S");
			Signal[] s = new Signal[select.length];
			Signal[] b = new Signal[select.length];
			for (int i = 0; i < select.length; i++) {
				s[i] = in.of(select, i, 1);
				b[i] = in.of(c.pin("B"), i * width, width);
			}
			op = v -> {
				for (int i = 0; i < s.length; i++) {
					if (s[i].read(v) != 0) {
						return b[i].read(v);
					}
				}
				return a.read(v);
			};
			delay = 1 + log2(select.length);
		} else if (type.equals("$bmux")) {
			int[] select = c.pin("S");
			if (select.length > 12) {
				throw new SimException("multiplexer is too wide");
			}
			Signal s = in.of(select, 0, select.length);
			Signal[] a = new Signal[1 << select.length];
			for (int i = 0; i < a.length; i++) {
				a[i] = in.of(c.pin("A"), i * width, width);
			}
			op = v -> a[(int) s.read(v)].read(v);
			delay = 1 + select.length;
		} else {
			int[] aBits = c.pin("A");
			Signal a = in.of(aBits, 0, aBits.length);
			boolean binary = c.pins().containsKey("B");
			Signal b = binary ? in.of(c.pin("B"), 0, c.pin("B").length) : null;
			boolean aSigned = c.flag("A_SIGNED");
			boolean bSigned = c.flag("B_SIGNED");
			// Yosys treats a binary operation as signed only if both sides are.
			boolean signed = binary ? aSigned && bSigned : aSigned;
			Op x = signed ? a::readSigned : a::read;
			Op y = !binary ? null : signed ? b::readSigned : b::read;
			Op shifted = aSigned ? a::readSigned : a::read;
			int w = Math.max(width, a.width);
			long wide = Signal.mask(w);
			boolean needsB = switch (type) {
				case "$not", "$pos", "$neg", "$reduce_and", "$reduce_or", "$reduce_bool", "$reduce_xor", "$reduce_xnor", "$logic_not" -> false;
				default -> true;
			};
			if (needsB != binary) {
				throw new SimException("malformed cell " + type);
			}
			switch (type) {
				case "$not" -> op = v -> ~x.apply(v);
				case "$pos" -> op = x;
				case "$neg" -> {
					op = v -> -x.apply(v);
					delay = 2 + log2(width);
				}
				case "$and" -> op = v -> x.apply(v) & y.apply(v);
				case "$or" -> op = v -> x.apply(v) | y.apply(v);
				case "$xor" -> op = v -> x.apply(v) ^ y.apply(v);
				case "$xnor" -> op = v -> ~(x.apply(v) ^ y.apply(v));
				case "$reduce_and" -> {
					long all = Signal.mask(a.width);
					op = v -> a.read(v) == all ? 1 : 0;
					delay = log2(a.width);
				}
				case "$reduce_or", "$reduce_bool" -> {
					op = v -> a.read(v) != 0 ? 1 : 0;
					delay = log2(a.width);
				}
				case "$reduce_xor" -> {
					op = v -> Long.bitCount(a.read(v)) & 1;
					delay = log2(a.width);
				}
				case "$reduce_xnor" -> {
					op = v -> ~Long.bitCount(a.read(v)) & 1;
					delay = log2(a.width);
				}
				case "$logic_not" -> {
					op = v -> a.read(v) == 0 ? 1 : 0;
					delay = log2(a.width);
				}
				case "$logic_and" -> op = v -> a.read(v) != 0 && b.read(v) != 0 ? 1 : 0;
				case "$logic_or" -> op = v -> a.read(v) != 0 || b.read(v) != 0 ? 1 : 0;
				case "$add" -> {
					op = v -> x.apply(v) + y.apply(v);
					delay = 2 + log2(width);
				}
				case "$sub" -> {
					op = v -> x.apply(v) - y.apply(v);
					delay = 2 + log2(width);
				}
				case "$mul" -> {
					op = v -> x.apply(v) * y.apply(v);
					delay = 4 + 2 * log2(width);
				}
				case "$div", "$mod", "$divfloor", "$modfloor" -> {
					boolean floor = type.endsWith("floor");
					boolean mod = type.startsWith("$mod");
					op = v -> {
						long n = x.apply(v);
						long d = y.apply(v);
						if (d == 0) {
							return 0;
						}
						if (!signed) {
							return mod ? Long.remainderUnsigned(n, d) : Long.divideUnsigned(n, d);
						}
						if (floor) {
							return mod ? Math.floorMod(n, d) : Math.floorDiv(n, d);
						}
						return mod ? n % d : n / d;
					};
					delay = 3 * a.width;
				}
				case "$eq", "$eqx", "$ne", "$nex" -> {
					boolean invert = type.startsWith("$n");
					op = v -> (x.apply(v) == y.apply(v)) != invert ? 1 : 0;
					delay = 1 + log2(a.width);
				}
				case "$lt", "$le", "$gt", "$ge" -> {
					op = v -> {
						long l = x.apply(v);
						long r = y.apply(v);
						int cmp = signed ? Long.compare(l, r) : Long.compareUnsigned(l, r);
						return switch (type) {
							case "$lt" -> cmp < 0 ? 1 : 0;
							case "$le" -> cmp <= 0 ? 1 : 0;
							case "$gt" -> cmp > 0 ? 1 : 0;
							default -> cmp >= 0 ? 1 : 0;
						};
					};
					delay = 2 + log2(a.width);
				}
				case "$shl", "$sshl" -> {
					op = v -> {
						long n = b.read(v);
						return Long.compareUnsigned(n, 64) < 0 ? shifted.apply(v) << n : 0;
					};
					delay = 1 + log2(width);
				}
				case "$shr", "$sshr" -> {
					boolean arithmetic = type.equals("$sshr") && aSigned;
					op = v -> {
						long n = b.read(v);
						boolean inRange = Long.compareUnsigned(n, 64) < 0;
						if (arithmetic) {
							return a.readSigned(v) >> (inRange ? n : 63);
						}
						return inRange ? (shifted.apply(v) & wide) >>> n : 0;
					};
					delay = 1 + log2(width);
				}
				case "$shift", "$shiftx" -> {
					boolean extend = type.equals("$shift") && aSigned;
					op = v -> {
						long n = bSigned ? b.readSigned(v) : b.read(v);
						long value = extend ? a.readSigned(v) & wide : a.read(v);
						if (bSigned && n < 0) {
							return n > -64 ? value << -n : 0;
						}
						return Long.compareUnsigned(n, 64) < 0 ? value >>> n : 0;
					};
					delay = 1 + log2(a.width);
				}
				default -> throw new SimException("unsupported cell type " + type);
			}
		}
		return new Gate(output, Signal.mask(width), op, reads, Math.max(1, delay));
	}
}
