package com.semiconductor.sim;

import java.util.List;
import java.util.Map;

/** Lower validated slots to C. Only numeric literals and fixed tokens enter the source. */
final class NativeSource {
	private static final String PRELUDE = """
			#include <stdint.h>
			typedef uint64_t U;
			typedef int64_t I;
			static inline U shl(U x,U n){return n<64 ? x<<n : 0;}
			static inline U shr(U x,U n){return n<64 ? x>>n : 0;}
			static inline U sar(U x,U n){return (I)x >> (n<64 ? n : 63);}
			static inline U shift(U x,U n){return (I)n<0 ? shl(x,0-n) : shr(x,n);}
			static inline U load(U *m,U n,U a){return a<n ? m[a] : 0;}
			static inline U byte_at(uint8_t *m,U n,U a){return a<n ? m[a] : 0;}
			static inline U divide(U x,U y,int sign,int floor,int mod){
			    if(!y) return 0;
			    if(!sign) return mod ? x%y : x/y;
			    if(x==(1ULL<<63) && y==UINT64_MAX) return mod ? 0 : x;
			    U q=(I)x/(I)y, r=(I)x%(I)y;
			    if(floor && r && (I)(x^y)<0){q--; r+=y;}
			    return mod ? r : q;
			}
			void simulate(U *restrict v,U *restrict ram,uint8_t *restrict rom,uint32_t *pixels,int port,int count){
			""";

	static String generate(Circuit.Builder b) {
		StringBuilder c = new StringBuilder(PRELUDE);
		Map<Netlist.Cell, Circuit.Ff> async = new java.util.IdentityHashMap<>();
		int index = 0;
		for (var cell : b.netlist.cells()) {
			if (Circuit.FLIP_FLOPS.contains(cell.type())) {
				async.put(cell, b.ffs.get(index++));
			}
		}
		// Every slot is a local, so that the compiler can keep it in a register or drop it.
		// Only inputs and registers live outside a batch; the caller settles the logic again.
		boolean[] loaded = new boolean[b.slots];
		for (int slot : b.inputSlots) loaded[slot] = true;
		for (var ff : b.ffs) loaded[ff.stateSlot] = true;
		for (int i = 1; i < b.slots; i++) {
			c.append("U s").append(i);
			if (loaded[i]) c.append("=v[").append(i).append(']');
			c.append(";\n");
		}
		c.append("while(count--){\n");
		for (int i : b.sorted) {
			var cell = b.origins.get(i);
			var reads = b.reads.get(i);
			int out = b.writes.get(i)[0];
			String value;
			switch (cell.type()) {
				case "$mem_v2" -> {
					var m = b.memories.getFirst();
					value = "load(ram," + m.words.length + "," + read(reads.getFirst()) + "-" + literal(m.offset) + ")";
				}
				case "$rom" -> value = "byte_at(rom," + cell.data().length + "," + read(reads.getFirst()) + ")";
				case "$adff", "$adffe" -> {
					var ff = async.get(cell);
					value = "(" + read(ff.asyncReset) + "==" + literal(ff.asyncOn) + "?" + literal(ff.asyncValue)
							+ ":s" + ff.stateSlot + ")";
				}
				default -> {
					if (reads.size() > 129) return null;
					value = gate(cell, reads);
					if (value == null) return null;
					value = "((U)(" + value + ") & " + literal(Signal.mask(cell.pin("Y").length)) + ")";
				}
			}
			c.append('s').append(out).append('=').append(value).append(";\n");
			if (c.length() > 2_000_000) return null;
		}
		c.append("if(pixels) switch(port){\n");
		for (int i = 0; i < b.outputs.length; i++) {
			Signal output = b.outputs[i];
			if (output.width != 35 && output.width != 41) continue;
			int bits = output.width - 25;
			c.append("case ").append(i).append(":{U p=").append(read(output)).append("; if(p>>")
					.append(output.width - 1).append(") pixels[(p>>24)&").append(Signal.mask(bits))
					.append("]=p&0xffffff; break;}\n");
		}
		c.append("}\n");
		for (var ff : b.ffs) {
			String d = read(ff.d);
			String old = "s" + ff.stateSlot;
			String enabled = ff.enable == null ? "1" : read(ff.enable) + "==" + literal(ff.enableOn);
			if (ff.enable != null) d = "(" + enabled + "?" + d + ":" + old + ")";
			if (ff.syncReset != null) {
				String reset = read(ff.syncReset) + "==" + literal(ff.syncOn);
				if (ff.enableGatesReset) reset += "&&" + enabled;
				d = "(" + reset + "?" + literal(ff.syncValue) + ":" + d + ")";
			}
			if (ff.asyncReset != null) {
				d = "(" + read(ff.asyncReset) + "==" + literal(ff.asyncOn) + "?" + literal(ff.asyncValue) + ":" + d + ")";
			}
			c.append("U next").append(ff.stateSlot).append('=').append(d).append(";\n");
			if (c.length() > 2_000_000) return null;
		}
		for (var m : b.memories) {
			for (int p = 0; p < m.writeEnable.length; p++) {
				c.append("{U en=").append(read(m.writeEnable[p])).append(",a=").append(read(m.writeAddress[p]))
						.append('-').append(literal(m.offset)).append("; if(en && a<").append(m.words.length)
						.append(") ram[a]=(ram[a]&~en)|(").append(read(m.writeData[p]))
						.append("&en);}\n");
			}
		}
		for (var ff : b.ffs) {
			c.append('s').append(ff.stateSlot).append("=next").append(ff.stateSlot).append(";\n");
		}
		c.append("}\n");
		for (var ff : b.ffs) {
			c.append("v[").append(ff.stateSlot).append("]=s").append(ff.stateSlot).append(";\n");
		}
		return c.append("}\n").toString();
	}

	private static String literal(long value) {
		return "0x" + Long.toHexString(value) + "ULL";
	}

	private static String read(Signal s) {
		StringBuilder value = new StringBuilder("(").append(literal(s.constant()));
		if (s.broadcast()) {
			return "((0ULL-((s" + s.slot[0] + ">>" + s.from(0) + ")&1))&" + literal(Signal.mask(s.width)) + ")";
		}
		for (int i = 0; i < s.runs(); i++) {
			value.append("|(((s").append(s.slot[i]).append(">>").append(s.from(i)).append(")&")
					.append(literal(s.runMask(i))).append(")<<").append(s.to(i)).append(')');
		}
		return value.append(')').toString();
	}

	private static String extend(Signal s, boolean signed) {
		if (!signed || s.width == 0 || s.width == 64) return read(s);
		int shift = 64 - s.width;
		return "sar(" + read(s) + "<<" + shift + "," + shift + ")";
	}

	private static String gate(Netlist.Cell cell, List<Signal> inputs) {
		String type = cell.type();
		if (type.equals("$mux") || type.equals("$pmux")) {
			StringBuilder expr = new StringBuilder("(");
			for (int i = 1; i < inputs.size(); i += 2) {
				expr.append(read(inputs.get(i))).append('?').append(read(inputs.get(i + 1))).append(':');
			}
			return expr.append(read(inputs.getFirst())).append(')').toString();
		}
		if (type.equals("$bmux")) {
			StringBuilder expr = new StringBuilder("((U[]){");
			for (int i = 1; i < inputs.size(); i++) expr.append(read(inputs.get(i))).append(',');
			return expr.append("})[").append(read(inputs.getFirst())).append(']').toString();
		}
		Signal a = inputs.getFirst();
		Signal b = inputs.size() == 2 ? inputs.get(1) : null;
		boolean sa = cell.flag("A_SIGNED"), sb = cell.flag("B_SIGNED");
		boolean signed = sa && (b == null || sb);
		String x = extend(a, signed), y = b == null ? "" : extend(b, signed);
		String wide = literal(Signal.mask(Math.max(a.width, cell.pin("Y").length)));
		String cast = signed ? "(I)" : "";
		return switch (type) {
			case "$not" -> "~" + x;
			case "$pos" -> x;
			case "$neg" -> "-" + x;
			case "$and" -> x + "&" + y;
			case "$or" -> x + "|" + y;
			case "$xor" -> x + "^" + y;
			case "$xnor" -> "~(" + x + "^" + y + ")";
			case "$reduce_and" -> read(a) + "==" + literal(Signal.mask(a.width));
			case "$reduce_or", "$reduce_bool" -> "!!" + read(a);
			case "$reduce_xor", "$reduce_xnor" -> "__builtin_parityll(" + read(a) + ")" + (type.endsWith("xnor") ? "^1" : "");
			case "$logic_not" -> "!" + read(a);
			case "$logic_and" -> x + "&&" + y;
			case "$logic_or" -> x + "||" + y;
			case "$add" -> x + "+" + y;
			case "$sub" -> x + "-" + y;
			case "$mul" -> x + "*" + y;
			case "$div", "$divfloor", "$mod", "$modfloor" -> "divide(" + x + "," + y + "," + (signed ? 1 : 0)
					+ "," + (type.endsWith("floor") ? 1 : 0) + "," + (type.startsWith("$mod") ? 1 : 0) + ")";
			case "$eq", "$eqx" -> x + "==" + y;
			case "$ne", "$nex" -> x + "!=" + y;
			case "$lt" -> cast + x + "<" + cast + y;
			case "$le" -> cast + x + "<=" + cast + y;
			case "$gt" -> cast + x + ">" + cast + y;
			case "$ge" -> cast + x + ">=" + cast + y;
			case "$shl", "$sshl" -> "shl(" + extend(a, sa) + "," + read(b) + ")";
			case "$shr", "$sshr" -> (sa && type.equals("$sshr") ? "sar(" + extend(a, true)
					: "shr(" + extend(a, sa) + "&" + wide) + "," + read(b) + ")";
			case "$shift", "$shiftx" -> (sb ? "shift(" : "shr(")
					+ (sa && type.equals("$shift") ? extend(a, true) + "&" + wide : read(a)) + "," + extend(b, sb) + ")";
			default -> null;
		};
	}
}
