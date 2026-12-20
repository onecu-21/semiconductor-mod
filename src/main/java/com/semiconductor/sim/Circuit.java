package com.semiconductor.sim;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Cycle-based simulator of a word-level netlist with a single clock. Cells are
 * evaluated once per cycle in topological order. Not thread safe: exactly one
 * thread may use a circuit at a time.
 */
public final class Circuit {
	private static final int MAX_MEMORY_BITS = 1 << 23;
	public static final int MAX_ROM_BYTES = 1 << 23;
	private static final Set<String> FLIP_FLOPS = Set.of("$dff", "$dffe", "$adff", "$adffe", "$sdff", "$sdffe", "$sdffce");

	private interface Node {
		void eval(long[] v);
	}

	private static final class Ff {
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
	}

	private static final class Memory {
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
	private final int[] inputSlots;
	private final Signal[] outputs;
	private final int depth;

	private Circuit(Builder b) {
		values = b.values;
		nodes = b.order.toArray(Node[]::new);
		ffs = b.ffs.toArray(Ff[]::new);
		next = new long[ffs.length];
		memories = b.memories.toArray(Memory[]::new);
		inputSlots = b.inputSlots;
		outputs = b.outputs;
		depth = b.depth;
	}

	/** Longest combinational path in gate delays. */
	public int depth() {
		return depth;
	}

	public void setInput(int index, long value) {
		values[inputSlots[index]] = value;
	}

	public long output(int index) {
		return outputs[index].read(values);
	}

	/** Propagates the inputs and register values through the logic. */
	public void settle() {
		for (Node node : nodes) {
			node.eval(values);
		}
	}

	/** One rising clock edge. The logic must be settled; it is settled again afterwards. */
	public void clock() {
		long[] v = values;
		for (int i = 0; i < ffs.length; i++) {
			Ff ff = ffs[i];
			long state = v[ff.stateSlot];
			boolean enabled = ff.enable == null || ff.enable.read(v) == ff.enableOn;
			if (ff.asyncReset != null && ff.asyncReset.read(v) == ff.asyncOn) {
				state = ff.asyncValue;
			} else if (ff.syncReset != null && ff.syncReset.read(v) == ff.syncOn && (enabled || !ff.enableGatesReset)) {
				state = ff.syncValue;
			} else if (enabled) {
				state = ff.d.read(v);
			}
			next[i] = state;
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

	/** Runs up to {@code cycles} edges, stopping early at the deadline. */
	public int run(int cycles, long deadlineNanos) {
		return run(cycles, deadlineNanos, null);
	}

	/** Like {@link #run(int, long)}, calling {@code sample} on the settled logic of every cycle. */
	public int run(int cycles, long deadlineNanos, Runnable sample) {
		settle();
		for (int i = 0; i < cycles; i++) {
			if (sample != null) {
				sample.run();
			}
			clock();
			if ((i & 63) == 63 && System.nanoTime() - deadlineNanos > 0) {
				return i + 1;
			}
		}
		return cycles;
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
	private static final class Builder {
		final Netlist netlist;
		final int[] source;
		int slots = 1;
		long[] values;
		final List<Ff> ffs = new ArrayList<>();
		final List<Memory> memories = new ArrayList<>();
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
			long memoryBits = 0;
			for (int i = 0; i < netlist.cells().size(); i++) {
				Netlist.Cell cell = netlist.cells().get(i);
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
					add(v -> gate.eval(v), outSlots.get(i)[0], gate.reads(), gate.delay());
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
				add(v -> v[output] = ff.asyncReset.read(v) == ff.asyncOn ? ff.asyncValue : v[ff.stateSlot],
						output, List.of(ff.asyncReset), 1);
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
				add(v -> {
					long a = address.read(v) - m.offset;
					v[output] = a >= 0 && a < m.words.length ? m.words[(int) a] : 0;
				}, output, List.of(address), 4);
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
			add(v -> {
				long a = at.read(v);
				v[output] = a >= 0 && a < data.length ? data[(int) a] & 0xFF : 0;
			}, output, List.of(at), 4);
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
