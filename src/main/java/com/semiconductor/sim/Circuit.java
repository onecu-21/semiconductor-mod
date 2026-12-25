package com.semiconductor.sim;

import java.lang.classfile.Label;
import java.lang.constant.ConstantDescs;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Cycle-based simulator of a word-level netlist with a single clock. Cells are
 * evaluated once per cycle in topological order. Not thread safe: exactly one
 * thread may use a circuit at a time.
 */
public final class Circuit {
	private static final int MAX_MEMORY_BITS = 1 << 23;
	public static final int MAX_ROM_BYTES = 1 << 23;
	static final Set<String> FLIP_FLOPS = Set.of("$dff", "$dffe", "$adff", "$adffe", "$sdff", "$sdffe", "$sdffce");

	private interface Node {
		void eval(long[] v);

		Jit.Unit unit();
	}

	private static Node node(Consumer<long[]> eval, int bytes, Consumer<Jit.Emitter> code) {
		Jit.Unit unit = new Jit.Unit(bytes, code);
		return new Node() {
			@Override
			public void eval(long[] v) {
				eval.accept(v);
			}

			@Override
			public Jit.Unit unit() {
				return unit;
			}
		};
	}

	/** A rough upper bound of the bytecode that reading the signals takes. */
	private static int size(List<Signal> signals) {
		int size = 64;
		for (Signal signal : signals) {
			size += 32 + 24 * signal.runs();
		}
		return size;
	}

	static final class Ff {
		int stateSlot;
		int width;
		Signal d;
		Signal enable;
		Signal syncReset;
		Signal asyncReset;
		long enableOn;
		long syncOn;
		long asyncOn;
		long syncValue;
		long asyncValue;
		/** $sdffce: reset is gated by enable. */
		boolean enableGatesReset;

		List<Signal> inputs() {
			List<Signal> reads = new ArrayList<>();
			reads.add(d);
			if (enable != null) reads.add(enable);
			if (syncReset != null) reads.add(syncReset);
			if (asyncReset != null) reads.add(asyncReset);
			return reads;
		}
	}

	static final class Memory {
		long[] words;
		long offset;
		Signal[] writeEnable;
		Signal[] writeAddress;
		Signal[] writeData;
	}

	private final long[] values;
	private final Node[] nodes;
	private final Ff[] ffs;
	private final long[] next;
	private final Memory[] memories;
	private final List<byte[]> roms;
	private final int[] inputSlots;
	private final Signal[] outputs;
	private final int depth;
	private Jit.Kernel kernel;
	private Object[] refs;
	private CompletableFuture<Aot> nativeCode;
	private Binding[] inputBindings, outputBindings;

	/** A PCB connector selects bits of an input or output in the original chip ABI. */
	public record Binding(int port, int bit, int width) {}

	public static Circuit packaged(Netlist netlist, int[] clocks, byte[] bitcode, Binding[] inputs, Binding[] outputs) {
		Circuit circuit = hybrid(netlist, clocks, bitcode);
		circuit.inputBindings = inputs.clone();
		circuit.outputBindings = outputs.clone();
		return circuit;
	}

	/** Share only immutable code. Slot arrays, RAM and ROM references belong to each instance. */
	public static Circuit hybrid(Netlist netlist, int[] clocks) {
		return hybrid(netlist, clocks, null);
	}

	public static Circuit hybrid(Netlist netlist, int[] clocks, byte[] bitcode) {
		Builder b = new Builder(netlist, clocks);
		Circuit circuit = new Circuit(b);
		Aot.prepare(netlist, clocks, b, circuit, bitcode);
		return circuit;
	}

	Jit.Kernel kernel() {
		return kernel;
	}

	void install(Jit.Kernel shared, CompletableFuture<Aot> compiled) {
		kernel = shared;
		refs = refArrays();
		nativeCode = compiled;
	}

	/** For offline benchmarking and verification. Game ticks never wait here. */
	public boolean awaitNative() {
		return nativeCode != null && nativeCode.join() != null;
	}

	Circuit(Builder b) {
		values = b.values;
		nodes = b.order.toArray(Node[]::new);
		ffs = b.ffs.toArray(Ff[]::new);
		next = new long[ffs.length];
		memories = b.memories.toArray(Memory[]::new);
		roms = b.roms;
		inputSlots = b.inputSlots;
		outputs = b.outputs;
		depth = b.depth;
	}

	/** Longest combinational path in gate delays. */
	public int depth() {
		return depth;
	}

	public void setInput(int index, long value) {
		if (inputBindings == null) {
			values[inputSlots[index]] = value;
		} else {
			Binding b = inputBindings[index];
			int slot = inputSlots[b.port];
			long mask = Signal.mask(b.width) << b.bit;
			values[slot] = (values[slot] & ~mask) | (value << b.bit & mask);
		}
	}

	public long output(int index) {
		if (outputBindings == null) return outputs[index].read(values);
		Binding b = outputBindings[index];
		return outputs[b.port].read(values) >>> b.bit & Signal.mask(b.width);
	}

	/** Propagates the inputs and register values through the logic. */
	public void settle() {
		if (kernel != null) {
			kernel.settle(values, refs);
			return;
		}
		for (Node node : nodes) {
			node.eval(values);
		}
	}

	/** One rising clock edge. The logic must be settled; it is settled again afterwards. */
	public void clock() {
		long[] v = values;
		if (kernel != null) {
			kernel.clock(v, next, refs);
			kernel.settle(v, refs);
			return;
		}
		for (int i = 0; i < ffs.length; i++) {
			next[i] = nextState(ffs[i], v);
		}
		// Memory writes use the values from before the edge, like the registers.
		for (Memory m : memories) {
			for (int port = 0; port < m.writeEnable.length; port++) {
				long enable = m.writeEnable[port].read(v);
				if (enable == 0) {
					continue;
				}
				long address = m.writeAddress[port].read(v) - m.offset;
				if (address >= 0 && address < m.words.length) {
					int a = (int) address;
					m.words[a] = (m.words[a] & ~enable) | (m.writeData[port].read(v) & enable);
				}
			}
		}
		for (int i = 0; i < ffs.length; i++) {
			v[ffs[i].stateSlot] = next[i];
		}
		settle();
	}

	private static long nextState(Ff ff, long[] v) {
		boolean enabled = ff.enable == null || ff.enable.read(v) == ff.enableOn;
		if (ff.asyncReset != null && ff.asyncReset.read(v) == ff.asyncOn) {
			return ff.asyncValue;
		}
		if (ff.syncReset != null && ff.syncReset.read(v) == ff.syncOn && (enabled || !ff.enableGatesReset)) {
			return ff.syncValue;
		}
		return enabled ? ff.d.read(v) : v[ff.stateSlot];
	}

	/**
	 * Whether the next edge would change no register and no memory word. With
	 * fixed inputs, no later edge would either. The logic must be settled.
	 */
	private boolean still() {
		long[] v = values;
		for (Ff ff : ffs) {
			if (nextState(ff, v) != v[ff.stateSlot]) {
				return false;
			}
		}
		for (Memory m : memories) {
			for (int port = 0; port < m.writeEnable.length; port++) {
				long enable = m.writeEnable[port].read(v);
				long address = m.writeAddress[port].read(v) - m.offset;
				if (enable != 0 && address >= 0 && address < m.words.length
						&& ((m.writeData[port].read(v) ^ m.words[(int) address]) & enable) != 0) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Compiles the logic to JVM code, which runs many times faster than the
	 * interpreter. Worth it for a circuit that is going to run, not for one
	 * that is only being measured.
	 */
	public Circuit jit() {
		if (kernel != null) {
			return this;
		}
		List<Jit.Unit> logic = new ArrayList<>();
		for (Node node : nodes) {
			logic.add(node.unit());
		}
		List<Jit.Unit> edge = new ArrayList<>();
		// Memory ports consume pre-edge values. Reads from RAM are already
		// settled into slots, so writes can precede all register updates.
		for (int i = 0; i < memories.length; i++) {
			for (int port = 0; port < memories[i].writeEnable.length; port++) {
				edge.add(write(memories[i], port, i));
			}
		}
		// Only stage registers whose old value a later register still needs.
		boolean[] needed = new boolean[values.length];
		boolean[] staged = new boolean[ffs.length];
		for (int i = ffs.length - 1; i >= 0; i--) {
			Ff ff = ffs[i];
			staged[i] = needed[ff.stateSlot];
			for (Signal signal : ff.inputs()) {
				for (int slot : signal.slot) {
					needed[slot] = true;
				}
			}
		}
		for (int i = 0; i < ffs.length; i++) {
			edge.add(edge(ffs[i], i, staged[i]));
		}
		for (int i = 0; i < ffs.length; i++) {
			if (!staged[i]) {
				continue;
			}
			int index = i;
			int slot = ffs[i].stateSlot;
			edge.add(new Jit.Unit(32, e -> e.code.aload(0).loadConstant(slot).aload(1).loadConstant(index).laload().lastore()));
		}
		kernel = Jit.compile(logic, edge);
		refs = refArrays();
		return this;
	}

	public boolean compiled() {
		return kernel != null;
	}

	private static Jit.Unit edge(Ff ff, int i, boolean staged) {
		return new Jit.Unit(size(ff.inputs()) + 64, e -> {
			Label end = e.code.newLabel();
			e.code.aload(staged ? 1 : 0).loadConstant(staged ? i : ff.stateSlot);
			if (ff.asyncReset != null) {
				Label no = e.code.newLabel();
				e.read(ff.asyncReset);
				e.code.ldc(ff.asyncOn).lcmp().ifne(no).ldc(ff.asyncValue).goto_(end).labelBinding(no);
			}
			if (ff.syncReset != null) {
				Label no = e.code.newLabel();
				e.read(ff.syncReset);
				e.code.ldc(ff.syncOn).lcmp().ifne(no);
				if (ff.enable != null && ff.enableGatesReset) {
					e.read(ff.enable);
					e.code.ldc(ff.enableOn).lcmp().ifne(no);
				}
				e.code.ldc(ff.syncValue).goto_(end).labelBinding(no);
			}
			if (ff.enable != null) {
				Label no = e.code.newLabel();
				e.read(ff.enable);
				e.code.ldc(ff.enableOn).lcmp().ifne(no);
				e.read(ff.d);
				e.code.goto_(end).labelBinding(no);
				e.copy(ff.stateSlot);
			} else {
				e.read(ff.d);
			}
			e.code.labelBinding(end).lastore();
		});
	}

	private static Jit.Unit write(Memory m, int port, int ref) {
		Signal enable = m.writeEnable[port];
		Signal address = m.writeAddress[port];
		Signal data = m.writeData[port];
		return new Jit.Unit(size(List.of(enable, address, data)), e -> {
			e.ref(ref, ConstantDescs.CD_long.arrayType());
			e.code.ldc(m.offset);
			e.read(enable);
			e.read(address);
			e.read(data);
			e.call("write", ConstantDescs.CD_void, ConstantDescs.CD_long.arrayType(), ConstantDescs.CD_long, ConstantDescs.CD_long,
					ConstantDescs.CD_long, ConstantDescs.CD_long);
		});
	}

	/** Memory words first, then the ROMs, matching the indices used in the code. */
	private Object[] refArrays() {
		List<Object> arrays = new ArrayList<>();
		for (Memory m : memories) {
			arrays.add(m.words);
		}
		arrays.addAll(roms);
		return arrays.toArray();
	}

	/** Runs up to {@code cycles} edges, stopping early at the deadline. */
	public int run(int cycles, long deadlineNanos) {
		return run(cycles, deadlineNanos, null);
	}

	/** Like {@link #run(int, long)}, calling {@code sample} on the settled logic of every cycle. */
	public int run(int cycles, long deadlineNanos, Runnable sample) {
		settle();
		if (sample == null) {
			// Probe a single edge at tick entry. Comparing whole batches would
			// mistake periodic circuits for idle ones and inhibit loop optimization.
			if (cycles > 1 && still()) return cycles;
			int done = nativeRun(cycles, deadlineNanos, -1, null);
			if (done > 0) return done;
			if (kernel != null) {
				while (done < cycles) {
					int count = Math.min(64, cycles - done);
					kernel.batch(values, next, refs, count);
					done += count;
					if (System.nanoTime() - deadlineNanos > 0) break;
				}
				return done;
			}
		}
		return runSettled(cycles, deadlineNanos, sample);
	}

	private int runSettled(int cycles, long deadlineNanos, Runnable sample) {
		for (int i = 0; i < cycles; i++) {
			if (sample != null) sample.run();
			clock();
			if ((i & 63) == 63 && System.nanoTime() - deadlineNanos > 0) return i + 1;
		}
		return cycles;
	}

	/** Capture a packed {we, y, x, rgb} port before each edge. */
	public int runFrame(int cycles, long deadlineNanos, int port, int[] pixels) {
		int width = outputBindings == null ? outputs[port].width : outputBindings[port].width;
		if ((width != 35 && width != 41) || pixels.length != 1 << (width - 25)) {
			throw new IllegalArgumentException("display buffer does not match port");
		}
		settle();
		if (cycles > 1 && still()) {
			drawPixel(port, width, pixels);
			return cycles;
		}
		int nativePort = outputBindings == null ? port : outputBindings[port].port;
		// Sliced display ports need a per-edge sample from the JVM.
		int done = outputs[nativePort].width == width ? nativeRun(cycles, deadlineNanos, nativePort, pixels) : 0;
		if (done > 0) return done;
		return runSettled(cycles, deadlineNanos, () -> drawPixel(port, width, pixels));
	}

	private void drawPixel(int port, int width, int[] pixels) {
		long value = output(port);
		if ((value >>> (width - 1)) != 0) {
			pixels[(int) (value >>> 24) & (pixels.length - 1)] = (int) value & 0xffffff;
		}
	}

	private int nativeRun(int cycles, long deadlineNanos, int port, int[] pixels) {
		if (nativeCode != null && cycles > 0) {
			Aot code = nativeCode.getNow(null);
			if (code != null) {
				int done = code.run(values, memories, roms, cycles, deadlineNanos, port, pixels);
				settle();
				return done;
			}
		}
		return 0;
	}

	/** Whether clock edges can change anything. */
	public boolean clocked() {
		return ffs.length > 0 || memories.length > 0;
	}

	/** Register and memory contents, for saving. */
	public long[] saveState() {
		int size = ffs.length;
		for (Memory m : memories) {
			size += m.words.length;
		}
		long[] state = new long[size];
		int at = 0;
		for (Ff ff : ffs) {
			state[at++] = values[ff.stateSlot];
		}
		for (Memory m : memories) {
			System.arraycopy(m.words, 0, state, at, m.words.length);
			at += m.words.length;
		}
		return state;
	}

	/** Restores a state from {@link #saveState}; ignored if it does not fit. */
	public void loadState(long[] state) {
		if (state.length != saveState().length) {
			return;
		}
		int at = 0;
		for (Ff ff : ffs) {
			values[ff.stateSlot] = state[at++] & Signal.mask(ff.width);
		}
		for (Memory m : memories) {
			System.arraycopy(state, at, m.words, 0, m.words.length);
			at += m.words.length;
		}
		settle();
	}

	/**
	 * Compiles a netlist. Ports keep their order: {@link #setInput} indexes the
	 * input ports and {@link #output} the output ports. A clock port is just an
	 * input that nothing may read except flip-flop and memory clock pins.
	 */
	public static Circuit compile(Netlist netlist, int[] clockNets) {
		return new Circuit(new Builder(netlist, clockNets));
	}

	/** Builder state; a separate class so that the circuit keeps none of it. */
	static final class Builder {
		// Keep the source cell and its evaluation order for native lowering.
		final List<Netlist.Cell> origins = new ArrayList<>();
		final List<Integer> sorted = new ArrayList<>();
		Netlist.Cell current;
		final Netlist netlist;
		final int[] source;
		int slots = 1;
		long[] values;
		final List<Ff> ffs = new ArrayList<>();
		final List<Memory> memories = new ArrayList<>();
		final List<byte[]> roms = new ArrayList<>();
		/** All memories of the netlist, known before the code is written. */
		int memoryCount;
		final List<Node> order = new ArrayList<>();
		/** Unordered combinational nodes with the slots they write and read. */
		final List<Node> comb = new ArrayList<>();
		final List<int[]> writes = new ArrayList<>();
		final List<List<Signal>> reads = new ArrayList<>();
		final List<Integer> delays = new ArrayList<>();
		int[] inputSlots;
		Signal[] outputs;
		int depth;
		final Set<Integer> clocks = new java.util.HashSet<>();

		Builder(Netlist netlist, int[] clockNets) {
			this.netlist = netlist;
			for (int net : clockNets) {
				clocks.add(net);
			}
			int max = 1;
			for (Netlist.Port port : netlist.ports()) {
				for (int bit : port.bits()) {
					max = Math.max(max, bit);
				}
			}
			for (Netlist.Cell cell : netlist.cells()) {
				for (int[] bits : cell.pins().values()) {
					for (int bit : bits) {
						max = Math.max(max, bit);
					}
				}
			}
			source = new int[max + 1];
			java.util.Arrays.fill(source, -1);

			// 1. Give every driver a slot, so that signals can be compiled.
			List<Integer> inputs = new ArrayList<>();
			for (Netlist.Port port : netlist.ports()) {
				if (port.input()) {
					inputs.add(drive(port.bits(), 0, Math.min(64, port.bits().length)));
				}
			}
			inputSlots = inputs.stream().mapToInt(Integer::intValue).toArray();
			List<int[]> outSlots = new ArrayList<>();
			for (Netlist.Cell cell : netlist.cells()) {
				outSlots.add(declare(cell));
			}

			// 2. Build the nodes.
			memoryCount = (int) netlist.cells().stream().filter(c -> c.type().equals("$mem_v2")).count();
			long memoryBits = 0;
			for (int i = 0; i < netlist.cells().size(); i++) {
				Netlist.Cell cell = netlist.cells().get(i);
				current = cell;
				if (cell.type().equals("$mem_v2")) {
					long size = cell.number("SIZE", 0);
					// Check the size alone first, so that the product cannot overflow.
					if (size < 0 || size > MAX_MEMORY_BITS || (memoryBits += size * cell.number("WIDTH", 0)) > MAX_MEMORY_BITS) {
						throw new SimException("memories are limited to " + MAX_MEMORY_BITS + " bits in total");
					}
					memory(cell, outSlots.get(i));
				} else if (cell.type().equals("$rom")) {
					rom(cell, outSlots.get(i));
				} else if (FLIP_FLOPS.contains(cell.type())) {
					flipFlop(cell, outSlots.get(i));
				} else {
					Gates.Gate gate = Gates.build(cell, this::signal, outSlots.get(i)[0]);
					int output = outSlots.get(i)[0];
					add(node(gate::eval, size(gate.reads()) + 96,
							e -> e.store(output, gate.mask(), () -> gate.code().emit(e))), output, gate.reads(), gate.delay());
				}
			}
			List<Signal> out = new ArrayList<>();
			for (Netlist.Port port : netlist.ports()) {
				if (!port.input()) {
					out.add(signal(port.bits(), 0, port.bits().length));
				}
			}
			outputs = out.toArray(Signal[]::new);
			long[] initial = values;
			values = new long[slots];
			if (initial != null) {
				System.arraycopy(initial, 0, values, 0, initial.length);
			}
			// Initial register values were recorded while building.
			for (int i = 0; i < ffs.size(); i++) {
				values[ffs.get(i).stateSlot] = initialValues.get(i);
			}
			sort();
		}

		final List<Long> initialValues = new ArrayList<>();

		private int drive(int[] bits, int offset, int width) {
			int slot = slots++;
			for (int i = 0; i < width; i++) {
				int net = bits[offset + i];
				if (net > Netlist.ONE) {
					if (source[net] >= 0) {
						throw new SimException("a net has more than one driver");
					}
					source[net] = slot << 6 | i;
				}
			}
			return slot;
		}

		private int[] declare(Netlist.Cell cell) {
			if (cell.type().equals("$mem_v2")) {
				int width = (int) cell.number("WIDTH", 0);
				int ports = (int) cell.number("RD_PORTS", 0);
				int[] data = cell.pin("RD_DATA");
				if (width < 1 || width > 64 || ports < 0 || data.length != (long) width * ports) {
					throw new SimException("memory words are limited to 64 bits");
				}
				int[] result = new int[ports];
				for (int p = 0; p < ports; p++) {
					result[p] = drive(data, p * width, width);
				}
				return result;
			}
			boolean ff = FLIP_FLOPS.contains(cell.type());
			int[] bits = cell.pin(ff ? "Q" : "Y");
			if (bits.length > 64) {
				throw new SimException("signals wider than 64 bits are not supported (" + cell.type() + ")");
			}
			return new int[] {drive(bits, 0, bits.length)};
		}

		Signal signal(int[] bits, int offset, int width) {
			if (offset < 0 || width < 0 || (long) offset + width > bits.length) {
				throw new SimException("malformed netlist: pin width mismatch");
			}
			for (int i = 0; i < width; i++) {
				if (clocks.contains(bits[offset + i])) {
					throw new SimException("the clock may only drive clock inputs");
				}
			}
			return new Signal(bits, offset, width, source);
		}

		private Signal bit(Netlist.Cell cell, String pin) {
			return signal(cell.pin(pin), 0, 1);
		}

		private void add(Node node, int output, List<Signal> inputs, int delay) {
			comb.add(node);
			origins.add(current);
			writes.add(new int[] {output});
			reads.add(inputs);
			delays.add(delay);
		}

		private void clocked(int net) {
			if (!clocks.contains(net)) {
				throw new SimException("every flip-flop must be clocked directly by the chip's clock pin");
			}
		}

		private void flipFlop(Netlist.Cell cell, int[] out) {
			String type = cell.type();
			int[] q = cell.pin("Q");
			Ff ff = new Ff();
			ff.width = q.length;
			clocked(cell.pin("CLK")[0]);
			if (!cell.flag("CLK_POLARITY")) {
				throw new SimException("negative-edge flip-flops are not supported");
			}
			ff.d = signal(cell.pin("D"), 0, ff.width);
			if (type.endsWith("ffe") || type.equals("$sdffce")) {
				ff.enable = bit(cell, "EN");
				ff.enableOn = cell.number("EN_POLARITY", 1);
			}
			if (type.startsWith("$sdff")) {
				ff.syncReset = bit(cell, "SRST");
				ff.syncOn = cell.number("SRST_POLARITY", 1);
				ff.syncValue = cell.number("SRST_VALUE", 0) & Signal.mask(ff.width);
				ff.enableGatesReset = type.equals("$sdffce");
			}
			long initial = 0;
			for (int i = 0; i < ff.width; i++) {
				initial |= (long) netlist.init().getOrDefault(q[i], 0) << i;
			}
			if (type.startsWith("$adff")) {
				ff.asyncReset = bit(cell, "ARST");
				ff.asyncOn = cell.number("ARST_POLARITY", 1);
				ff.asyncValue = cell.number("ARST_VALUE", 0) & Signal.mask(ff.width);
				// Q follows an asynchronous reset at once, so it is a logic node.
				ff.stateSlot = slots++;
				int output = out[0];
				add(node(v -> v[output] = ff.asyncReset.read(v) == ff.asyncOn ? ff.asyncValue : v[ff.stateSlot],
						size(List.of(ff.asyncReset)) + 64, e -> e.store(output, -1L, () -> {
							Label no = e.code.newLabel();
							Label end = e.code.newLabel();
							e.read(ff.asyncReset);
							e.code.ldc(ff.asyncOn).lcmp().ifne(no).ldc(ff.asyncValue).goto_(end).labelBinding(no);
							e.copy(ff.stateSlot);
							e.code.labelBinding(end);
						})), output, List.of(ff.asyncReset), 1);
			} else {
				ff.stateSlot = out[0];
			}
			ffs.add(ff);
			initialValues.add(initial);
		}

		private void memory(Netlist.Cell cell, int[] out) {
			int width = (int) cell.number("WIDTH", 0);
			int abits = (int) cell.number("ABITS", 0);
			int readPorts = (int) cell.number("RD_PORTS", 0);
			int writePorts = (int) cell.number("WR_PORTS", 0);
			if (abits < 0 || abits > 32 || writePorts < 0 || writePorts > 64) {
				throw new SimException("unsupported memory shape");
			}
			Memory m = new Memory();
			m.words = new long[(int) cell.number("SIZE", 0)];
			m.offset = cell.number("OFFSET", 0);
			String init = cell.params().getOrDefault("INIT", "");
			for (int i = 0; i < m.words.length; i++) {
				for (int b = 0; b < width; b++) {
					long at = init.length() - 1L - ((long) i * width + b);
					if (at >= 0 && init.charAt((int) at) == '1') {
						m.words[i] |= 1L << b;
					}
				}
			}
			String clockedReads = cell.params().getOrDefault("RD_CLK_ENABLE", "0");
			if (readPorts > 0 && clockedReads.contains("1")) {
				throw new SimException("synchronous memory read ports are not supported");
			}
			for (int p = 0; p < readPorts; p++) {
				Signal address = signal(cell.pin("RD_ADDR"), p * abits, abits);
				int output = out[p];
				// This memory is appended below, so its index is the current count.
				int ref = memories.size();
				add(node(v -> {
					long a = address.read(v) - m.offset;
					v[output] = a >= 0 && a < m.words.length ? m.words[(int) a] : 0;
				}, size(List.of(address)), e -> e.store(output, -1L, () -> {
					e.ref(ref, ConstantDescs.CD_long.arrayType());
					e.read(address);
					e.code.ldc(m.offset).lsub();
					e.call("load", ConstantDescs.CD_long, ConstantDescs.CD_long.arrayType(), ConstantDescs.CD_long);
				})), output, List.of(address), 4);
			}
			m.writeEnable = new Signal[writePorts];
			m.writeAddress = new Signal[writePorts];
			m.writeData = new Signal[writePorts];
			for (int p = 0; p < writePorts; p++) {
				clocked(cell.pin("WR_CLK")[p]);
				m.writeEnable[p] = signal(cell.pin("WR_EN"), p * width, width);
				m.writeAddress[p] = signal(cell.pin("WR_ADDR"), p * abits, abits);
				m.writeData[p] = signal(cell.pin("WR_DATA"), p * width, width);
			}
			memories.add(m);
		}

		/** Read-only bytes; unlike a memory it has no state to save. */
		private void rom(Netlist.Cell cell, int[] out) {
			byte[] data = cell.data();
			int[] address = cell.pin("ADDR");
			if (data == null || data.length > MAX_ROM_BYTES || address.length > 32 || cell.pin("Y").length != 8) {
				throw new SimException("unsupported ROM");
			}
			Signal at = signal(address, 0, address.length);
			int output = out[0];
			int rom = roms.size();
			roms.add(data);
			add(node(v -> {
				long a = at.read(v);
				v[output] = a >= 0 && a < data.length ? data[(int) a] & 0xFF : 0;
			}, size(List.of(at)), e -> e.store(output, -1L, () -> {
				// ROMs come after all the memories in the array list.
				e.ref(memoryCount + rom, ConstantDescs.CD_byte.arrayType());
				e.read(at);
				e.call("load", ConstantDescs.CD_long, ConstantDescs.CD_byte.arrayType(), ConstantDescs.CD_long);
			})), output, List.of(at), 4);
		}

		/** Topological order of the combinational nodes (Kahn). */
		private void sort() {
			int n = comb.size();
			int[] producer = new int[slots];
			java.util.Arrays.fill(producer, -1);
			for (int i = 0; i < n; i++) {
				for (int slot : writes.get(i)) {
					producer[slot] = i;
				}
			}
			List<List<Integer>> users = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				users.add(new ArrayList<>());
			}
			int[] waiting = new int[n];
			for (int i = 0; i < n; i++) {
				for (Signal signal : reads.get(i)) {
					for (int slot : signal.slot) {
						if (producer[slot] >= 0) {
							users.get(producer[slot]).add(i);
							waiting[i]++;
						}
					}
				}
			}
			ArrayDeque<Integer> ready = new ArrayDeque<>();
			int[] level = new int[n];
			for (int i = 0; i < n; i++) {
				if (waiting[i] == 0) {
					ready.add(i);
				}
			}
			while (!ready.isEmpty()) {
				int i = ready.poll();
				order.add(comb.get(i));
				sorted.add(i);
				int end = level[i] + delays.get(i);
				depth = Math.max(depth, end);
				for (int user : users.get(i)) {
					level[user] = Math.max(level[user], end);
					if (--waiting[user] == 0) {
						ready.add(user);
					}
				}
			}
			if (order.size() != n) {
				throw new SimException("the design has a combinational loop");
			}
		}
	}
}
