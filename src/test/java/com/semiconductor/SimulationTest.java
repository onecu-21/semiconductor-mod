package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.Drc;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;
import com.semiconductor.sim.SimException;

class SimulationTest {
	static ChipFile chip(String name) {
		try (var in = SimulationTest.class.getResourceAsStream("/chips/" + name + ".chip")) {
			return ChipFile.read(in.readAllBytes());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** A circuit with inputs and outputs addressed by port name. */
	private static final class Bench {
		final Circuit circuit;
		final List<String> inputs;
		final List<String> outputs;

		Bench(ChipFile file) {
			Netlist netlist = file.netlist();
			int[] clock = file.spec().pins().stream().filter(ChipSpec.Pin::clock)
					.flatMapToInt(p -> java.util.Arrays.stream(netlist.port(p.name()).bits())).toArray();
			circuit = Circuit.compile(netlist, clock);
			inputs = netlist.ports().stream().filter(Netlist.Port::input).map(Netlist.Port::name).toList();
			outputs = netlist.ports().stream().filter(p -> !p.input()).map(Netlist.Port::name).toList();
		}

		void set(String name, long value) {
			circuit.setInput(inputs.indexOf(name), value);
		}

		long get(String name) {
			return circuit.output(outputs.indexOf(name));
		}

		void tick() {
			circuit.settle();
			circuit.clock();
		}
	}

	private static int bit(boolean b) {
		return b ? 1 : 0;
	}

	@Test
	void operatorsMatchVerilog() {
		Bench bench = new Bench(chip("ops"));
		Random random = new Random(1);
		int[] corners = {0, 1, 2, 127, 128, 129, 254, 255};
		for (int i = 0; i < 20_000; i++) {
			int a = i < 512 ? corners[i / 8 % 8] : random.nextInt(256);
			int b = i < 512 ? corners[i % 8] : random.nextInt(256);
			int s = i < 512 ? i / 64 : random.nextInt(8);
			bench.set("a", a);
			bench.set("b", b);
			bench.set("s", s);
			bench.circuit.settle();
			int sa = (byte) a;
			int sb = (byte) b;
			Map<String, Integer> expected = Map.ofEntries(
					Map.entry("add", a + b & 511),
					Map.entry("sub", sa - sb & 511),
					Map.entry("mul", sa * sb & 0xFFFF),
					Map.entry("div", b == 0 ? 0 : a / b),
					Map.entry("mod", b == 0 ? 0 : a % b),
					Map.entry("sdiv", b == 0 ? 0 : sa / sb & 255),
					Map.entry("smod", b == 0 ? 0 : sa % sb & 255),
					Map.entry("bits", ((a & b) ^ (~a | (b & 15) << 4 | b >> 4)) & 255),
					Map.entry("red", bit(a == 255) << 5 | bit(a != 0) << 4 | (Integer.bitCount(a) & 1) << 3
							| (~Integer.bitCount(a) & 1) << 2 | bit(a == 0) << 1 | bit(a != 0 && b != 0)),
					Map.entry("cmp", bit(a == b) << 5 | bit(a != b) << 4 | bit(a < b) << 3 | bit(a <= b) << 2 | bit(a > b) << 1 | bit(a >= b)),
					Map.entry("scmp", bit(sa < sb) << 3 | bit(sa <= sb) << 2 | bit(sa > sb) << 1 | bit(sa >= sb)),
					Map.entry("shl", a << s & 0xFFFF),
					Map.entry("shr", a >> s),
					Map.entry("sar", sa >> s & 255),
					Map.entry("sel", (s & 1) != 0 ? a : b),
					Map.entry("idx", a >> s & 1),
					Map.entry("pm", switch (s) {
						case 0 -> a;
						case 1 -> b;
						case 2 -> -a & 255;
						case 5 -> a + 1 & 255;
						default -> 0x5a;
					}));
			for (var e : expected.entrySet()) {
				assertEquals((long) e.getValue(), bench.get(e.getKey()), e.getKey() + " a=" + a + " b=" + b + " s=" + s);
			}
		}
	}

	@Test
	void registersResetsAndMemory() {
		Bench bench = new Bench(chip("seq"));
		bench.circuit.settle();
		assertEquals(42, bench.get("boot"), "initial value");
		bench.set("rst", 1);
		bench.circuit.settle();
		assertEquals(0xA5, bench.get("areg"), "asynchronous reset acts without a clock edge");
		bench.tick();
		assertEquals(0, bench.get("count"));
		bench.set("rst", 0);
		bench.set("en", 1);
		bench.set("din", 7);
		for (int i = 0; i < 5; i++) {
			bench.tick();
		}
		assertEquals(5, bench.get("count"));
		assertEquals(7, bench.get("areg"));
		bench.set("en", 0);
		bench.tick();
		assertEquals(5, bench.get("count"), "clock enable");

		bench.set("we", 1);
		bench.set("addr", 3);
		bench.set("din", 99);
		bench.tick();
		assertEquals(99, bench.get("dout"));
		bench.set("din", 100);
		bench.tick();
		assertEquals(99, bench.get("q"), "a synchronous read sees the word before the write");
		assertEquals(100, bench.get("dout"));

		long[] state = bench.circuit.saveState();
		Bench other = new Bench(chip("seq"));
		other.circuit.loadState(state);
		other.set("addr", 3);
		other.circuit.settle();
		assertEquals(100, other.get("dout"));
		assertEquals(5, other.get("count"));
	}

	@Test
	void rejectsDerivedClocks() {
		SimException e = assertThrows(SimException.class, () -> chip("gated"));
		assertTrue(e.getMessage().contains("clock"), e.getMessage());
	}

	@Test
	void rejectsBadFiles() throws IOException {
		assertThrows(SimException.class, () -> ChipFile.read(new byte[] {1, 2, 3}));
		assertThrows(SimException.class, () -> ChipFile.read(new byte[ChipFile.MAX_BYTES + 1]));
		// A zip bomb: small on the wire, large when unpacked.
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("netlist.json"));
			zip.write(new byte[40 << 20]);
		}
		SimException e = assertThrows(SimException.class, () -> ChipFile.read(bytes.toByteArray()));
		assertTrue(e.getMessage().contains("too large"), e.getMessage());
		for (String manifest : List.of("[]", "{", "{\"format\":1}", "[".repeat(100_000))) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			try (ZipOutputStream zip = new ZipOutputStream(out)) {
				zip.putNextEntry(new ZipEntry("manifest.json"));
				zip.write(manifest.getBytes());
				zip.putNextEntry(new ZipEntry("netlist.json"));
				zip.write("{}".getBytes());
			}
			assertThrows(SimException.class, () -> ChipFile.read(out.toByteArray()));
		}
	}

	private static BoardDesign.PinRef ref(ChipFile file, int slot, String pin) {
		for (int i = 0; i < file.spec().pins().size(); i++) {
			if (file.spec().pins().get(i).name().equals(pin)) {
				return new BoardDesign.PinRef(slot, i);
			}
		}
		throw new AssertionError(pin);
	}

	@Test
	void boardLinksChips() {
		ChipFile counter = chip("counter4");
		ChipFile inverter = chip("inverter");
		BoardDesign design = BoardDesign.EMPTY.withChip(0, counter.spec()).withChip(1, inverter.spec()).withChip(5, inverter.spec())
				.withWire(ref(counter, 0, "out"), ref(inverter, 1, "a"))
				.withWire(ref(inverter, 1, "y"), ref(inverter, 5, "a"))
				.withConnector(1, new BoardDesign.Connector(1, ref(inverter, 1, "y"), 0, 4))
				.withConnector(2, new BoardDesign.Connector(2, ref(inverter, 5, "y"), 1, 1));
		assertTrue(Drc.check(design).isEmpty(), () -> Drc.check(design).toString());
		Board board = Board.link(design, spec -> spec.name().equals("counter4") ? counter : inverter);
		board.circuit().settle();
		for (int i = 0; i < 20; i++) {
			assertEquals(~i & 15, board.circuit().output(0));
			assertEquals(i >> 1 & 1, board.circuit().output(1));
			board.circuit().clock();
		}
	}

	@Test
	void romReturnsItsFile() {
		ChipFile rom = chip("rom");
		Circuit circuit = Circuit.compile(rom.netlist(), new int[0]);
		for (int address : new int[] {0, 1, 255, 299, 300, 511}) {
			circuit.setInput(0, address);
			circuit.settle();
			assertEquals(address < 300 ? (address * 7 + 3) % 256 : 0, circuit.output(0));
		}
		assertEquals(0, circuit.saveState().length);
	}

	@Test
	void boardReadsConnectors() {
		ChipFile inverter = chip("inverter");
		BoardDesign design = BoardDesign.EMPTY.withChip(0, inverter.spec())
				.withConnector(0, new BoardDesign.Connector(0, ref(inverter, 0, "a"), 0, 1))
				.withConnector(1, new BoardDesign.Connector(1, ref(inverter, 0, "y"), 0, 4));
		assertEquals("unconnected_input", Drc.check(design).get(0).key());
		Board board = Board.link(design, spec -> inverter);
		board.circuit().setInput(0, 1);
		board.circuit().settle();
		assertEquals(0b1110, board.circuit().output(0));
	}

	@Test
	void designRules() {
		ChipFile counter = chip("counter4");
		ChipFile ops = chip("ops");
		BoardDesign drivers = BoardDesign.EMPTY.withChip(0, counter.spec()).withChip(1, counter.spec())
				.withWire(ref(counter, 0, "out"), ref(counter, 1, "out"));
		assertEquals("multiple_drivers", Drc.check(drivers).get(0).key());
		BoardDesign widths = BoardDesign.EMPTY.withChip(0, counter.spec()).withChip(1, ops.spec())
				.withWire(ref(counter, 0, "out"), ref(ops, 1, "a"));
		assertTrue(Drc.check(widths).stream().anyMatch(p -> p.key().equals("width_mismatch")));
		assertThrows(SimException.class, () -> Board.link(widths, spec -> spec.name().equals("ops") ? ops : counter));
		assertEquals(0, drivers.withoutChip(1).wires().size());
	}
}
