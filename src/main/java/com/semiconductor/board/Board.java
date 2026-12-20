package com.semiconductor.board;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;
import com.semiconductor.sim.SimException;

/**
 * All chips of a board merged into one circuit that shares a clock. Circuit
 * inputs and outputs are the board's connectors, in the order of
 * {@link #inputs} and {@link #outputs}.
 */
public record Board(Circuit circuit, List<BoardDesign.Connector> inputs, List<BoardDesign.Connector> outputs, int cyclesPerTick) {

	public static Board link(BoardDesign design, Function<ChipSpec, ChipFile> library) {
		List<Problem> problems = Drc.check(design);
		for (Problem problem : problems) {
			if (problem.error()) {
				throw new SimException(problem.describe());
			}
		}
		if (design.chips().isEmpty()) {
			throw new SimException("the board is empty");
		}

		// Renumber every chip's nets into one space.
		Map<Integer, ChipFile> files = new HashMap<>();
		Map<Integer, Integer> offsets = new HashMap<>();
		int next = 2;
		int cycles = Integer.MAX_VALUE;
		for (BoardDesign.Placed placed : design.chips()) {
			ChipFile file = library.apply(placed.spec());
			// The item is not trusted: it has to describe the stored design.
			if (!file.spec().pins().equals(placed.spec().pins())) {
				throw new SimException("the chip " + placed.spec().name() + " does not match its design");
			}
			files.put(placed.slot(), file);
			offsets.put(placed.slot(), next - 2);
			int max = 1;
			for (Netlist.Port port : file.netlist().ports()) {
				for (int bit : port.bits()) {
					max = Math.max(max, bit);
				}
			}
			for (Netlist.Cell cell : file.netlist().cells()) {
				for (int[] bits : cell.pins().values()) {
					for (int bit : bits) {
						max = Math.max(max, bit);
					}
				}
			}
			next += max - 1;
			cycles = Math.min(cycles, file.spec().cyclesPerTick());
			if (next >= Netlist.MAX_BITS) {
				throw new SimException("the board is too large");
			}
		}

		// What drives each chip input bit: a chip output, a connector or nothing.
		Map<Integer, Integer> driver = new HashMap<>();
		List<Netlist.Port> ports = new ArrayList<>();
		List<BoardDesign.Connector> inputs = new ArrayList<>();
		List<BoardDesign.Connector> outputs = new ArrayList<>();
		int clock = next++;
		for (List<BoardDesign.PinRef> net : Drc.nets(design)) {
			int[] source = null;
			for (BoardDesign.PinRef ref : net) {
				if (!design.pin(ref).orElseThrow().input()) {
					source = bits(files, offsets, ref);
				}
			}
			for (BoardDesign.Connector connector : design.connectors()) {
				if (!net.contains(connector.pin()) || !design.pin(connector.pin()).orElseThrow().input()) {
					continue;
				}
				int[] wire = new int[connector.width()];
				for (int i = 0; i < wire.length; i++) {
					wire[i] = next++;
				}
				ports.add(new Netlist.Port("side" + connector.side(), true, wire));
				inputs.add(connector);
				for (BoardDesign.PinRef ref : net) {
					int[] sink = bits(files, offsets, ref);
					for (int i = 0; i < wire.length; i++) {
						driver.put(sink[connector.bit() + i], wire[i]);
					}
				}
			}
			if (source != null) {
				for (BoardDesign.PinRef ref : net) {
					if (design.pin(ref).orElseThrow().input()) {
						int[] sink = bits(files, offsets, ref);
						for (int i = 0; i < sink.length; i++) {
							driver.put(sink[i], source[i]);
						}
					}
				}
			}
		}
		// Unconnected inputs read as zero; clock inputs all share one net.
		for (BoardDesign.Placed placed : design.chips()) {
			for (int p = 0; p < placed.spec().pins().size(); p++) {
				ChipSpec.Pin pin = placed.spec().pins().get(p);
				if (!pin.input()) {
					continue;
				}
				for (int bit : bits(files, offsets, new BoardDesign.PinRef(placed.slot(), p))) {
					if (pin.clock()) {
						driver.put(bit, clock);
					} else {
						driver.putIfAbsent(bit, Netlist.ZERO);
					}
				}
			}
		}

		List<Netlist.Cell> cells = new ArrayList<>();
		Map<Integer, Integer> init = new HashMap<>();
		for (BoardDesign.Placed placed : design.chips()) {
			ChipFile file = files.get(placed.slot());
			int offset = offsets.get(placed.slot());
			for (Netlist.Cell cell : file.netlist().cells()) {
				Map<String, int[]> pins = new HashMap<>();
				cell.pins().forEach((key, bits) -> pins.put(key, resolve(shift(bits, offset), driver)));
				cells.add(new Netlist.Cell(placed.slot() + ":" + cell.name(), cell.type(), pins, cell.params(), cell.data()));
			}
			file.netlist().init().forEach((bit, value) -> init.put(bit + offset, value));
		}
		if (cells.size() > Netlist.MAX_CELLS) {
			throw new SimException("too many cells on one board (limit " + Netlist.MAX_CELLS + ")");
		}
		for (BoardDesign.Connector connector : design.connectors()) {
			if (design.pin(connector.pin()).orElseThrow().input()) {
				continue;
			}
			int[] pin = bits(files, offsets, connector.pin());
			int[] wire = new int[connector.width()];
			System.arraycopy(pin, connector.bit(), wire, 0, wire.length);
			ports.add(new Netlist.Port("side" + connector.side(), false, resolve(wire, driver)));
			outputs.add(connector);
		}
		Circuit circuit = Circuit.compile(new Netlist(ports, cells, init), new int[] {clock}).jit();
		return new Board(circuit, inputs, outputs, cycles);
	}

	private static int[] bits(Map<Integer, ChipFile> files, Map<Integer, Integer> offsets, BoardDesign.PinRef ref) {
		ChipFile file = files.get(ref.slot());
		String name = file.spec().pins().get(ref.pin()).name();
		return shift(file.netlist().port(name).bits(), offsets.get(ref.slot()));
	}

	private static int[] shift(int[] bits, int offset) {
		int[] result = new int[bits.length];
		for (int i = 0; i < bits.length; i++) {
			result[i] = bits[i] > Netlist.ONE ? bits[i] + offset : bits[i];
		}
		return result;
	}

	/** Follows wires until reaching a net that something on the board drives. */
	private static int[] resolve(int[] bits, Map<Integer, Integer> driver) {
		int[] result = new int[bits.length];
		for (int i = 0; i < bits.length; i++) {
			int bit = bits[i];
			for (int steps = 0; driver.containsKey(bit) && driver.get(bit) != bit; steps++) {
				if (steps > driver.size()) {
					throw new SimException("the wiring forms a loop with no logic in it");
				}
				bit = driver.get(bit);
			}
			result[i] = bit;
		}
		return result;
	}
}
