package com.semiconductor.sim;

import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_long;

import java.lang.classfile.Label;
import java.lang.classfile.instruction.SwitchCase;
import java.util.ArrayList;
import java.util.List;

/** The combinational Yosys cells, evaluated on longs. */
final class Gates {
	interface Op {
		long apply(long[] v);
	}

	/** Writes the bytecode that leaves the op's result on the stack. */
	interface Code {
		void emit(Jit.Emitter e);
	}

	/** A compiled cell: what it reads, how slow it is and how to evaluate it. */
	record Gate(int output, long mask, Op op, Code code, List<Signal> reads, int delay) {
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

	static long divide(long n, long d, boolean signed, boolean floor, boolean mod) {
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
	}

	static long shiftLeft(long value, long n) {
		return Long.compareUnsigned(n, 64) < 0 ? value << n : 0;
	}

	static long shiftRight(long value, long n) {
		return Long.compareUnsigned(n, 64) < 0 ? value >>> n : 0;
	}

	static long shiftArithmetic(long value, long n) {
		return value >> (Long.compareUnsigned(n, 64) < 0 ? n : 63);
	}

	static long shift(long value, long n, boolean signed) {
		if (signed && n < 0) {
			return n > -64 ? value << -n : 0;
		}
		return shiftRight(value, n);
	}

	static void write(long[] words, long offset, long enable, long address, long data) {
		long a = address - offset;
		if (enable != 0 && a >= 0 && a < words.length) {
			words[(int) a] = (words[(int) a] & ~enable) | (data & enable);
		}
	}

	static long load(long[] words, long a) {
		return a >= 0 && a < words.length ? words[(int) a] : 0;
	}

	static long load(byte[] bytes, long a) {
		return a >= 0 && a < bytes.length ? bytes[(int) a] & 0xFF : 0;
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
		Code code;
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
			code = e -> {
				Label end = e.code.newLabel();
				for (int i = 0; i < s.length; i++) {
					Label next = e.code.newLabel();
					e.read(s[i]);
					e.code.lconst_0().lcmp().ifeq(next);
					e.read(b[i]);
					e.code.goto_(end).labelBinding(next);
				}
				e.read(a);
				e.code.labelBinding(end);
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
			code = e -> {
				Label end = e.code.newLabel();
				Label other = e.code.newLabel();
				List<SwitchCase> cases = new ArrayList<>();
				for (int i = 0; i < a.length; i++) {
					cases.add(SwitchCase.of(i, e.code.newLabel()));
				}
				e.read(s);
				e.code.l2i().tableswitch(0, a.length - 1, other, cases);
				for (int i = 0; i < a.length; i++) {
					e.code.labelBinding(cases.get(i).target());
					e.read(a[i]);
					e.code.goto_(end);
				}
				e.code.labelBinding(other).lconst_0().labelBinding(end);
			};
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
			Code cx = e -> e.read(a, signed);
			Code cy = e -> e.read(b, signed);
			Code cShifted = e -> e.read(a, aSigned);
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
				case "$not" -> {
					op = v -> ~x.apply(v);
					code = e -> {
						cx.emit(e);
						e.code.ldc(-1L).lxor();
					};
				}
				case "$pos" -> {
					op = x;
					code = cx;
				}
				case "$neg" -> {
					op = v -> -x.apply(v);
					code = e -> {
						cx.emit(e);
						e.code.lneg();
					};
					delay = 2 + log2(width);
				}
				case "$and" -> {
					op = v -> x.apply(v) & y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.land();
					};
				}
				case "$or" -> {
					op = v -> x.apply(v) | y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lor();
					};
				}
				case "$xor" -> {
					op = v -> x.apply(v) ^ y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lxor();
					};
				}
				case "$xnor" -> {
					op = v -> ~(x.apply(v) ^ y.apply(v));
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lxor().ldc(-1L).lxor();
					};
				}
				case "$reduce_and" -> {
					long all = Signal.mask(a.width);
					op = v -> a.read(v) == all ? 1 : 0;
					code = e -> e.bool(yes -> {
						e.read(a);
						e.code.ldc(all).lcmp().ifeq(yes);
					});
					delay = log2(a.width);
				}
				case "$reduce_or", "$reduce_bool" -> {
					op = v -> a.read(v) != 0 ? 1 : 0;
					code = e -> e.bool(yes -> {
						e.read(a);
						e.ifNonZero(yes);
					});
					delay = log2(a.width);
				}
				case "$reduce_xor" -> {
					op = v -> Long.bitCount(a.read(v)) & 1;
					code = e -> {
						e.read(a);
						e.bitCount();
						e.code.lconst_1().land();
					};
					delay = log2(a.width);
				}
				case "$reduce_xnor" -> {
					op = v -> ~Long.bitCount(a.read(v)) & 1;
					code = e -> {
						e.read(a);
						e.bitCount();
						e.code.ldc(-1L).lxor().lconst_1().land();
					};
					delay = log2(a.width);
				}
				case "$logic_not" -> {
					op = v -> a.read(v) == 0 ? 1 : 0;
					code = e -> e.bool(yes -> {
						e.read(a);
						e.code.lconst_0().lcmp().ifeq(yes);
					});
					delay = log2(a.width);
				}
				case "$logic_and" -> {
					op = v -> a.read(v) != 0 && b.read(v) != 0 ? 1 : 0;
					code = e -> e.bool(yes -> {
						Label no = e.code.newLabel();
						e.read(a);
						e.code.lconst_0().lcmp().ifeq(no);
						e.read(b);
						e.ifNonZero(yes);
						e.code.labelBinding(no);
					});
				}
				case "$logic_or" -> {
					op = v -> a.read(v) != 0 || b.read(v) != 0 ? 1 : 0;
					code = e -> e.bool(yes -> {
						e.read(a);
						e.ifNonZero(yes);
						e.read(b);
						e.ifNonZero(yes);
					});
				}
				case "$add" -> {
					op = v -> x.apply(v) + y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.ladd();
					};
					delay = 2 + log2(width);
				}
				case "$sub" -> {
					op = v -> x.apply(v) - y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lsub();
					};
					delay = 2 + log2(width);
				}
				case "$mul" -> {
					op = v -> x.apply(v) * y.apply(v);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lmul();
					};
					delay = 4 + 2 * log2(width);
				}
				case "$div", "$mod", "$divfloor", "$modfloor" -> {
					boolean floor = type.endsWith("floor");
					boolean mod = type.startsWith("$mod");
					op = v -> divide(x.apply(v), y.apply(v), signed, floor, mod);
					code = e -> {
						cx.emit(e);
						cy.emit(e);
						e.code.loadConstant(signed ? 1 : 0).loadConstant(floor ? 1 : 0).loadConstant(mod ? 1 : 0);
						e.call("divide", CD_long, CD_long, CD_long, CD_boolean, CD_boolean, CD_boolean);
					};
					delay = 3 * a.width;
				}
				case "$eq", "$eqx", "$ne", "$nex" -> {
					boolean invert = type.startsWith("$n");
					op = v -> (x.apply(v) == y.apply(v)) != invert ? 1 : 0;
					code = e -> e.bool(yes -> {
						cx.emit(e);
						cy.emit(e);
						e.code.lcmp();
						if (invert) {
							e.code.ifne(yes);
						} else {
							e.code.ifeq(yes);
						}
					});
					delay = 1 + log2(a.width);
				}
				case "$lt", "$le", "$gt", "$ge" -> {
					code = e -> e.bool(yes -> {
						cx.emit(e);
						cy.emit(e);
						if (signed) {
							e.code.lcmp();
						} else {
							e.compareUnsigned();
						}
						switch (type) {
							case "$lt" -> e.code.iflt(yes);
							case "$le" -> e.code.ifle(yes);
							case "$gt" -> e.code.ifgt(yes);
							default -> e.code.ifge(yes);
						}
					});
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
					op = v -> shiftLeft(shifted.apply(v), b.read(v));
					code = e -> {
						cShifted.emit(e);
						e.read(b);
						e.call("shiftLeft", CD_long, CD_long, CD_long);
					};
					delay = 1 + log2(width);
				}
				case "$shr", "$sshr" -> {
					if (type.equals("$sshr") && aSigned) {
						op = v -> shiftArithmetic(a.readSigned(v), b.read(v));
						code = e -> {
							e.readSigned(a);
							e.read(b);
							e.call("shiftArithmetic", CD_long, CD_long, CD_long);
						};
					} else {
						op = v -> shiftRight(shifted.apply(v) & wide, b.read(v));
						code = e -> {
							cShifted.emit(e);
							e.code.ldc(wide).land();
							e.read(b);
							e.call("shiftRight", CD_long, CD_long, CD_long);
						};
					}
					delay = 1 + log2(width);
				}
				case "$shift", "$shiftx" -> {
					boolean extend = type.equals("$shift") && aSigned;
					op = v -> shift(extend ? a.readSigned(v) & wide : a.read(v), bSigned ? b.readSigned(v) : b.read(v), bSigned);
					code = e -> {
						e.read(a, extend);
						if (extend) {
							e.code.ldc(wide).land();
						}
						e.read(b, bSigned);
						e.code.loadConstant(bSigned ? 1 : 0);
						e.call("shift", CD_long, CD_long, CD_long, CD_boolean);
					};
					delay = 1 + log2(a.width);
				}
				default -> throw new SimException("unsupported cell type " + type);
			}
		}
		return new Gate(output, Signal.mask(width), op, code, reads, Math.max(1, delay));
	}
}
