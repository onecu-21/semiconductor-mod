package com.semiconductor.board;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Disk;
import com.semiconductor.sim.Netlist;
import com.semiconductor.sim.Nic;
import com.semiconductor.sim.Rv32;
import com.semiconductor.sim.SimException;

/**
 * RTL chips share one circuit and clock. RV32IM processors exchange signals at tick boundaries. Circuit
 * inputs and outputs are the board's connectors, in the order of
 * {@link #inputs} and {@link #outputs}.
 */
public record Board(Circuit circuit, List<BoardDesign.Connector> inputs, List<BoardDesign.Connector> outputs,
		int cyclesPerTick, List<Cpu> processors, List<Disk> disks, List<Nic> nics) implements AutoCloseable {

	/** CPU pins exchange values with the linked logic at tick boundaries. */
	public record Cpu(Rv32 core, Terminal console, int drive, int sense, List<Integer> displays) {
		private void sample(long keys, int gpio) {
			if (console != null) {
				core.type(console.type(keys));
				return;
			}
			core.setWord(Rv32.MILLIS, core.word(Rv32.MILLIS) + 50);
			core.setWord(Rv32.KEYS, (int) keys);
			core.setWord(Rv32.KEYS + 4, (int) (keys >>> 32));
			core.setWord(Rv32.GPIO_IN, gpio);
		}

		private void draw(int[] frame) {
			if (console != null) console.draw(frame);
			else core.copyPixels(Rv32.FRAMEBUFFER, frame);
		}

		private int stateSize() {
			return core.stateSize() + (console == null ? 0 : Terminal.STATE_SIZE);
		}

		private void publish(Circuit circuit) {
			circuit.setInput(drive, console != null ? 0 : core.word(Rv32.GPIO_OUT) & 15);
			circuit.setInput(drive + 1, core.stop().ordinal());
		}
	}

	/** The characters on a console chip's screen output, or null for any other output. */
	public int[] text(int output) {
		for (Cpu cpu : processors) {
			if (cpu.console != null && cpu.displays.contains(output)) return cpu.console.text();
		}
		return null;
	}

	public void runProcessors(int[][] frames, long deadline) {
		runProcessors(frames, new long[outputs.size()], deadline);
	}

	/** @param typed keys sent back by the console on each output, besides those on the keys pin */
	public void runProcessors(int[][] frames, long[] typed, long deadline) {
		if (processors.isEmpty()) return;
		circuit.settle();
		// All cores sample the same pre-tick state, independent of slot order.
		for (Cpu cpu : processors) {
			long keys = circuit.output(cpu.sense + 1);
			for (int index : cpu.displays) keys |= typed[index];
			cpu.sample(keys, (int) circuit.output(cpu.sense));
		}
		// Clocked logic runs after the CPUs, so it keeps one share of the time budget.
		int remaining = processors.size() + (circuit.clocked() ? 1 : 0);
		for (Cpu cpu : processors) {
			long now = System.nanoTime();
			cpu.core.run(cyclesPerTick, now + (deadline - now) / remaining--);
			if (cpu.console != null) cpu.console.write(cpu.core.drain());
			cpu.publish(circuit);
			for (int index : cpu.displays) cpu.draw(frames[index]);
		}
	}

	public long[] saveState() {
		long[] logic = circuit.saveState();
		if (processors.isEmpty()) return logic;
		int n = logic.length;
		for (Cpu cpu : processors) n += cpu.stateSize();
		long[] state = Arrays.copyOf(logic, n);
		int pos = logic.length;
		for (Cpu cpu : processors) {
			cpu.core.save(state, pos);
			pos += cpu.core.stateSize();
			if (cpu.console != null) {
				cpu.console.save(state, pos);
				pos += Terminal.STATE_SIZE;
			}
		}
		return state;
	}

	public void loadState(long[] state) {
		if (processors.isEmpty()) {
			circuit.loadState(state);
			return;
		}
		int pos = circuit.saveState().length;
		int end = pos;
		for (Cpu cpu : processors) {
			int size = cpu.core.savedSize(state, end);
			if (size < 0) return;
			end += size + (cpu.console == null ? 0 : Terminal.STATE_SIZE);
		}
		if (state.length != end) return;
		circuit.loadState(Arrays.copyOf(state, pos));
		for (Cpu cpu : processors) {
			cpu.core.restore(state, pos);
			pos += cpu.core.stateSize();
			if (cpu.console != null) {
				cpu.console.restore(state, pos);
				pos += Terminal.STATE_SIZE;
			}
			cpu.publish(circuit);
		}
		circuit.settle();
	}

	/** What a CPU finds on its memory bus. Null for what is not there. */
	private record Bus(long ram, ChipSpec disk, ChipSpec nic) {}

	/** A dedicated net joins one Sv32 CPU to its DRAM and, optionally, an SSD and a network chip. */
	private static Map<Integer, Bus> memoryLinks(BoardDesign design, Map<Integer, ChipFile> files) {
		Map<Integer, Bus> buses = new HashMap<>();
		int linked = 0;
		for (var net : Drc.nets(design)) {
			long ram = 0;
			ChipSpec disk = null, nic = null;
			BoardDesign.PinRef cpu = null;
			int memories = 0, others = 0;
			for (var pin : net) {
				ChipFile file = files.get(pin.slot());
				if (file.dramBytes() > 0) {
					memories++;
					ram = file.dramBytes();
				} else if (file.diskBytes() > 0) {
					memories++;
					if (disk != null) throw new SimException("a CPU can use one SSD");
					disk = design.chip(pin.slot()).orElseThrow();
				} else if (file.nic()) {
					memories++;
					if (nic != null) throw new SimException("a CPU can use one network chip");
					nic = design.chip(pin.slot()).orElseThrow();
				} else {
					others++;
					cpu = pin;
				}
			}
			if (memories == 0) continue;
			if (ram == 0) throw new SimException("an SSD or network chip shares the wire between an Sv32 CPU and its DRAM");
			if (others != 1 || design.connectors().stream().anyMatch(c -> net.contains(c.pin())))
				throw new SimException("DRAM needs a dedicated connection to one Sv32 CPU");
			var firmware = files.get(cpu.slot()).firmware();
			if (firmware == null || !firmware.sv32() || !design.pin(cpu).orElseThrow().name().equals("dram"))
				throw new SimException("connect DRAM to the dram pin of an Sv32 CPU");
			buses.put(cpu.slot(), new Bus(ram, disk, nic));
			linked += memories;
		}
		if (linked != files.values().stream().filter(f -> f.dramBytes() > 0 || f.diskBytes() > 0 || f.nic()).count())
			throw new SimException("unconnected DRAM, SSD or network chip");
		return buses;
	}

	public static Board link(BoardDesign design, Function<ChipSpec, ChipFile> library) {
		return link(design, library, (spec, bytes) -> {
			throw new SimException("this board has nowhere to keep an SSD");
		});
	}

	public static Board link(BoardDesign design, Function<ChipSpec, ChipFile> library, BiFunction<ChipSpec, Long, Disk> storage) {
		return link(design, library, storage, spec -> {
			throw new SimException("there is no network here");
		});
	}

	/**
	 * @param storage opens the contents of an SSD of the given size
	 * @param network connects a network chip
	 */
	public static Board link(BoardDesign design, Function<ChipSpec, ChipFile> library, BiFunction<ChipSpec, Long, Disk> storage,
			Function<ChipSpec, Nic> network) {
		Map<Rv32, Bus> wanted = new LinkedHashMap<>();
		Board board = link(design, library, wanted);
		// Last, so that no failure above leaves a file open.
		try {
			wanted.forEach((core, bus) -> {
				if (bus.disk != null) {
					Disk disk = storage.apply(bus.disk, library.apply(bus.disk).diskBytes());
					board.disks.add(disk);
					core.attach(disk);
				}
				if (bus.nic != null) {
					Nic nic = network.apply(bus.nic);
					board.nics.add(nic);
					core.attach(nic);
				}
			});
		} catch (RuntimeException e) {
			board.close();
			throw e;
		}
		return board;
	}

	/** Names what is on every SSD, to be kept with {@link #saveState}. */
	public long[] stamps() {
		return disks.stream().mapToLong(Disk::stamp).toArray();
	}

	/** Whether nothing was written to an SSD since these stamps. If something was, a saved RAM is out of date. */
	public boolean unchanged(long[] stamps) {
		if (disks.isEmpty()) return true;
		return stamps != null && Arrays.equals(stamps, stamps()) && Arrays.stream(stamps).noneMatch(s -> s == 0);
	}

	/** Lets another board use the SSDs and network chips. */
	@Override
	public void close() {
		nics.forEach(Nic::close);
		disks.forEach(Disk::close);
	}

	private static Board link(BoardDesign design, Function<ChipSpec, ChipFile> library, Map<Rv32, Bus> wanted) {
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

		var ram = memoryLinks(design, files);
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
		// Internal CPU ports follow all physical connectors, preserving their indices.
		List<Cpu> processors = new ArrayList<>();
		for (BoardDesign.Placed placed : design.chips()) {
			ChipFile file = files.get(placed.slot());
			ChipFile.Firmware firmware = file.firmware();
			if (firmware == null) continue;
			int offset = offsets.get(placed.slot());
			for (String name : List.of("gpio_out", "status")) {
				ports.add(new Netlist.Port(name, true, shift(file.netlist().port(name).bits(), offset)));
			}
			for (String name : List.of("gpio_in", "keys")) {
				ports.add(new Netlist.Port(name, false, resolve(shift(file.netlist().port(name).bits(), offset), driver)));
			}
			int screenIndex = file.spec().pins().stream().map(ChipSpec.Pin::name).toList().indexOf("screen");
			var screen = new BoardDesign.PinRef(placed.slot(), screenIndex);
			for (var wire : design.wires()) {
				if (screen.equals(wire.a()) || screen.equals(wire.b())) {
					throw new SimException("RV32IM screen needs a direct display connector");
				}
			}
			List<Integer> displays = new ArrayList<>();
			for (int i = 0; i < outputs.size(); i++) {
				if (screen.equals(outputs.get(i).pin())) {
					if (outputs.get(i).width() != BoardDesign.WIDE_DISPLAY_WIDTH) {
						throw new SimException("RV32IM screen needs a 41-bit display connector");
					}
					displays.add(i);
				}
			}
			int base = processors.size() * 2;
			Rv32 core;
			if (firmware.sv32()) {
				Bus bus = ram.get(placed.slot());
				if (bus == null) throw new SimException("Sv32 CPU needs a DRAM chip on its dram pin");
				long bytes = bus.ram();
				if (firmware.program().length > bytes / 2) throw new SimException("DRAM must fit twice the supervisor image");
				if (firmware.data() != null && firmware.program().length + (long) firmware.data().length + 65536 + 4095 > bytes)
					throw new SimException("DRAM cannot fit the supervisor image and initrd");
				core = Rv32.sv32(firmware.program(), firmware.commandLine(), bytes, firmware.data(), bus.disk() != null, bus.nic() != null);
				wanted.put(core, bus);
			} else if (firmware.console()) {
				core = Rv32.linux(firmware.program(), firmware.commandLine(), firmware.ramBytes());
			} else {
				core = new Rv32(firmware.program(), firmware.ramBytes());
			}
			if (!firmware.sv32() && firmware.data() != null) core.load(firmware.dataAddress(), firmware.data());
			core.accelerate();
			processors.add(new Cpu(core, firmware.console() ? new Terminal() : null, inputs.size() + base, outputs.size() + base, displays));
		}
		// Preserve the packaged kernel's original slots, including unused inputs and the clock.
		// Wiring chips together requires a new kernel for the entire linked circuit.
		if (files.size() == 1 && design.wires().isEmpty()) {
			ChipFile file = files.values().iterator().next();
			if (file.bitcode() != null) {
				var pins = file.spec().pins();
				int[] clockBits = pins.stream().filter(ChipSpec.Pin::clock)
						.flatMapToInt(p -> Arrays.stream(file.netlist().port(p.name()).bits())).toArray();
				Circuit circuit = Circuit.packaged(file.netlist(), clockBits, file.bitcode(),
						bindings(pins, inputs), bindings(pins, outputs));
				return new Board(circuit, inputs, outputs, cycles, processors, new ArrayList<>(), new ArrayList<>());
			}
		}
		Netlist linked = new Netlist(ports, cells, init);
		int[] clocks = {clock};
		Circuit circuit = cells.isEmpty() ? Circuit.compile(linked, clocks) : Circuit.hybrid(linked, clocks);
		return new Board(circuit, inputs, outputs, cycles, processors, new ArrayList<>(), new ArrayList<>());
	}

	private static Circuit.Binding[] bindings(List<ChipSpec.Pin> pins, List<BoardDesign.Connector> connectors) {
		return connectors.stream().map(c -> {
			int pin = c.pin().pin();
			boolean input = pins.get(pin).input();
			int port = (int) pins.subList(0, pin).stream().filter(p -> p.input() == input).count();
			return new Circuit.Binding(port, c.bit(), c.width());
		}).toArray(Circuit.Binding[]::new);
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
