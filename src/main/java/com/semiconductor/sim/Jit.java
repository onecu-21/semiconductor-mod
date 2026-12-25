package com.semiconductor.sim;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Turns a circuit into a JVM class, so that HotSpot compiles the logic to
 * machine code instead of calling a lambda per cell. Every cell becomes a few
 * bytecodes on the value array; the code is cut into methods small enough for
 * the JIT, which does not compile methods over 8000 bytes.
 */
final class Jit {
	/** The compiled circuit. {@code refs} holds the memory and ROM arrays. */
	public interface Kernel {
		void settle(long[] values, Object[] refs);

		void clock(long[] values, long[] next, Object[] refs);

		/** Execute a positive number of edges, settling after each edge. */
		void batch(long[] values, long[] next, Object[] refs, int cycles);
	}

	/** Larger circuits stay interpreted. */
	private static final int MAX_CHUNKS = 2000;
	private static final int CHUNK_BYTES = 6000;

	private static final ClassDesc LONGS = ConstantDescs.CD_long.arrayType();
	private static final ClassDesc OBJECTS = ConstantDescs.CD_Object.arrayType();
	private static final ClassDesc LONG = ClassDesc.of("java.lang.Long");
	private static final ClassDesc GATES = Gates.class.describeConstable().orElseThrow();
	private static final ClassDesc KERNEL = Kernel.class.describeConstable().orElseThrow();
	private static final ClassDesc THIS = ClassDesc.of("com.semiconductor.sim.CompiledCircuit");

	/** Local variables of the generated methods, all static: values, next, refs. */
	private static final int V = 0;
	private static final int NEXT = 1;
	private static final int REFS = 2;
	private static final MethodTypeDesc SETTLE = MethodTypeDesc.of(ConstantDescs.CD_void, LONGS, OBJECTS);
	private static final MethodTypeDesc CHUNK = MethodTypeDesc.of(ConstantDescs.CD_void, LONGS, LONGS, OBJECTS);

	/** One piece of straight-line code with a rough upper bound of its size. */
	record Unit(int bytes, Consumer<Emitter> code) {
	}

	/** Helpers for writing the code of one method. */
	static final class Emitter {
		final CodeBuilder code;

		private Emitter(CodeBuilder code) {
			this.code = code;
		}

		/** Pushes the value of a signal as a long. */
		void read(Signal s) {
			if (s.broadcast()) {
				copy(s.slot[0]);
				if (s.from(0) != 0) {
					code.loadConstant(s.from(0)).lushr();
				}
				// Zero or one becomes zero or all ones, trimmed to bus width.
				code.lconst_1().land().lneg();
				if (s.width < 64) {
					code.ldc(Signal.mask(s.width)).land();
				}
				return;
			}
			boolean first = true;
			if (s.constant() != 0 || s.runs() == 0) {
				code.ldc(s.constant());
				first = false;
			}
			for (int i = 0; i < s.runs(); i++) {
				code.aload(V).loadConstant(s.slot[i]).laload();
				if (s.from(i) != 0) {
					code.loadConstant(s.from(i)).lushr();
				}
				if (s.runMask(i) != -1L) {
					code.ldc(s.runMask(i)).land();
				}
				if (s.to(i) != 0) {
					code.loadConstant(s.to(i)).lshl();
				}
				if (!first) {
					code.lor();
				}
				first = false;
			}
		}

		void readSigned(Signal s) {
			read(s);
			if (s.width != 0 && s.width != 64) {
				code.loadConstant(64 - s.width).lshl().loadConstant(64 - s.width).lshr();
			}
		}

		void read(Signal s, boolean signed) {
			if (signed) {
				readSigned(s);
			} else {
				read(s);
			}
		}

		/** {@code values[slot] = expression & mask} */
		void store(int slot, long mask, Runnable expression) {
			code.aload(V).loadConstant(slot);
			expression.run();
			if (mask != -1L) {
				code.ldc(mask).land();
			}
			code.lastore();
		}

		void copy(int from) {
			code.aload(V).loadConstant(from).laload();
		}

		void ref(int index, ClassDesc type) {
			code.aload(REFS).loadConstant(index).aaload().checkcast(type);
		}

		/** Pushes 1 or 0 depending on whether the jump is taken. */
		void bool(Consumer<Label> jumpIfTrue) {
			Label yes = code.newLabel();
			Label end = code.newLabel();
			jumpIfTrue.accept(yes);
			code.lconst_0().goto_(end);
			code.labelBinding(yes).lconst_1();
			code.labelBinding(end);
		}

		/** Jumps when the long on the stack differs from zero. */
		void ifNonZero(Label target) {
			code.lconst_0().lcmp().ifne(target);
		}

		/** Calls a static helper in {@link Gates}. */
		void call(String name, ClassDesc result, ClassDesc... parameters) {
			code.invokestatic(GATES, name, MethodTypeDesc.of(result, parameters));
		}

		void compareUnsigned() {
			code.invokestatic(LONG, "compareUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
		}

		void bitCount() {
			code.invokestatic(LONG, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long)).i2l();
		}

		int local() {
			return code.allocateLocal(TypeKind.LONG);
		}
	}

	private Jit() {
	}

	private static List<List<Unit>> chunks(List<Unit> units) {
		List<List<Unit>> chunks = new ArrayList<>();
		List<Unit> chunk = new ArrayList<>();
		int size = 0;
		for (Unit unit : units) {
			if (!chunk.isEmpty() && size + unit.bytes() > CHUNK_BYTES) {
				chunks.add(chunk);
				chunk = new ArrayList<>();
				size = 0;
			}
			chunk.add(unit);
			size += unit.bytes();
		}
		if (!chunk.isEmpty()) {
			chunks.add(chunk);
		}
		return chunks;
	}

	/**
	 * @param settle the combinational cells in evaluation order
	 * @param edge   what happens on a clock edge, before the logic settles again
	 * @return null if the circuit is too large to compile
	 */
	static Kernel compile(List<Unit> settle, List<Unit> edge) {
		List<List<Unit>> logic = chunks(settle);
		List<List<Unit>> clocked = chunks(edge);
		if (logic.size() + clocked.size() > MAX_CHUNKS) {
			return null;
		}
		byte[] bytes = ClassFile.of().build(THIS, type -> {
			type.withInterfaceSymbols(KERNEL);
			type.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
					code -> code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
			for (var group : List.of(logic, clocked)) {
				String prefix = group == logic ? "logic" : "edge";
				for (int i = 0; i < group.size(); i++) {
					List<Unit> units = group.get(i);
					type.withMethodBody(prefix + i, CHUNK, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, code -> {
						Emitter emitter = new Emitter(code);
						units.forEach(unit -> unit.code().accept(emitter));
						code.return_();
					});
				}
			}
			type.withMethodBody("settle", SETTLE, ClassFile.ACC_PUBLIC, code -> {
				for (int i = 0; i < logic.size(); i++) {
					code.aload(1).aconst_null().aload(2).invokestatic(THIS, "logic" + i, CHUNK);
				}
				code.return_();
			});
			type.withMethodBody("clock", CHUNK, ClassFile.ACC_PUBLIC, code -> {
				for (int i = 0; i < clocked.size(); i++) {
					code.aload(1).aload(2).aload(3).invokestatic(THIS, "edge" + i, CHUNK);
				}
				code.return_();
			});
			// Keep both calls monomorphic even when many different boards run on one JVM.
			type.withMethodBody("batch", MethodTypeDesc.of(ConstantDescs.CD_void, LONGS, LONGS, OBJECTS, ConstantDescs.CD_int),
					ClassFile.ACC_PUBLIC, code -> {
						Label loop = code.newLabel();
						code.labelBinding(loop);
						code.aload(0).aload(1).aload(2).aload(3).invokevirtual(THIS, "clock", CHUNK);
						code.aload(0).aload(1).aload(3).invokevirtual(THIS, "settle", SETTLE);
						code.iinc(4, -1).iload(4).ifgt(loop).return_();
					});
		});
		try {
			Class<?> compiled = MethodHandles.lookup().defineHiddenClass(bytes, true).lookupClass();
			return (Kernel) compiled.getDeclaredConstructor().newInstance();
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}
}
