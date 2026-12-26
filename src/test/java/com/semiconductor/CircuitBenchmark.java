package com.semiconductor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipInputStream;

import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;

/** Standalone throughput probe. Run with ./gradlew circuitBenchmark on an idle machine. */
public final class CircuitBenchmark {
	private static int[] word(int start) {
		return IntStream.range(start, start + 32).toArray();
	}

	// One 32-bit counter per lane. Each lane enables on a different bit of the first counter.
	static Netlist counters(int lanes) {
		var cells = new ArrayList<Netlist.Cell>();
		for (int i = 0; i < lanes; i++) {
			int[] q = word(3 + 64 * i);
			int[] d = word(35 + 64 * i);
			cells.add(new Netlist.Cell("add" + i, "$add", Map.of("A", q, "B", new int[] {1}, "Y", d), Map.of()));
			cells.add(new Netlist.Cell("ff" + i, "$dffe", Map.of("CLK", new int[] {2}, "Q", q, "D", d,
					"EN", new int[] {i == 0 ? 1 : 3 + i % 16}), Map.of("CLK_POLARITY", "1")));
		}
		return new Netlist(List.of(new Netlist.Port("clk", true, new int[] {2})), cells, Map.of());
	}

	// The history runner puts one revision of the simulator on the class path.
	// Read the same netlists directly, independent of that revision's chip metadata.
	private static Netlist fixture(String name) throws IOException {
		try (var zip = new ZipInputStream(CircuitBenchmark.class.getResourceAsStream("/chips/" + name + ".chip"))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				if (entry.getName().equals("netlist.json")) {
					return Netlist.parse(new String(zip.readAllBytes(), StandardCharsets.UTF_8), name);
				}
			}
		}
		throw new IOException("Missing netlist in " + name);
	}

	private static final boolean INTERPRET = Boolean.getBoolean("benchmark.interpret");
	private static final boolean CALLBACK = Boolean.getBoolean("benchmark.callback");

	private static Circuit build(Netlist net, int[] clock) {
		if (INTERPRET) return Circuit.compile(net, clock);
		if (!Boolean.getBoolean("semiconductor.aot") && !Boolean.getBoolean("semiconductor.jit")) return Circuit.compile(net, clock).jit();
		Circuit circuit = Circuit.hybrid(net, clock);
		if (!circuit.awaitNative()) throw new AssertionError("No working native compiler");
		return circuit;
	}

	public static void main(String[] args) throws IOException {
		measure("128 counters", build(counters(128), new int[] {2}), null);
		Netlist seq = fixture("seq");
		ticks("seq", seq, build(seq, seq.port("clk").bits()));
		if (Boolean.getBoolean("benchmark.noDisplay")) return;
		Netlist screen = fixture("screen");
		int[] pixels = new int[1024];
		measure("screen", build(screen, screen.port("clk").bits()), pixels);
		if (Arrays.stream(pixels).allMatch(pixel -> pixel == 0)) {
			throw new AssertionError("No pixels written");
		}
	}

	/** What the mod allows this chip: 28 nm in a BGA256 package. */
	static final int SEQ_CYCLES = Integer.getInteger("benchmark.seqCycles", 10000);
	/** The interpreter of the first releases takes milliseconds for a tick. */
	private static final int TICKS = Boolean.getBoolean("benchmark.interpret") ? 8 : 512;
	private static final int ROUNDS = 41;

	/**
	 * Runs seq as the game does: new inputs, then one tick's cycles. With inputs held for a whole
	 * measurement a compiler can drop most of the loop. Every tick's outputs are checked against
	 * the Verilog, written out below, but outside the timed part.
	 */
	static void ticks(String name, Netlist net, Circuit circuit) {
		if (!INTERPRET && !circuit.compiled()) {
			throw new AssertionError(name);
		}
		List<String> in = net.ports().stream().filter(Netlist.Port::input).map(Netlist.Port::name).toList();
		List<String> out = net.ports().stream().filter(p -> !p.input()).map(Netlist.Port::name).toList();
		String[] names = {"en", "we", "addr", "din"};
		int[] inputs = Arrays.stream(names).mapToInt(in::indexOf).toArray();
		String[] results = {"count", "areg", "q", "dout", "boot"};
		int[] outputs = Arrays.stream(results).mapToInt(out::indexOf).toArray();
		var random = new java.util.Random(11);
		int[] ram = new int[16];
		int count = 0, areg = 0, boot = 42;
		double[] times = new double[ROUNDS];
		for (int round = -20; round < ROUNDS; round++) {
			int[][] stimulus = new int[TICKS][];
			int[][] expected = new int[TICKS][];
			for (int i = 0; i < TICKS; i++) {
				int en = random.nextInt(4) == 0 ? 0 : 1, we = random.nextInt(2), addr = random.nextInt(16), din = random.nextInt(256);
				stimulus[i] = new int[] {en, we, addr, din};
				if (en != 0) {
					count = count + SEQ_CYCLES & 255;
					areg = din;
				}
				// The last edge reads what an earlier one stored.
				if (we != 0) ram[addr] = din;
				boot = boot + SEQ_CYCLES & 255;
				expected[i] = new int[] {count, areg, ram[addr], ram[addr], boot};
			}
			int[][] actual = new int[TICKS][results.length];
			long start = System.nanoTime();
			long deadline = start + 30_000_000_000L;
			for (int i = 0; i < TICKS; i++) {
				int[] tick = stimulus[i];
				for (int k = 0; k < inputs.length; k++) circuit.setInput(inputs[k], tick[k]);
				if (circuit.run(SEQ_CYCLES, deadline) != SEQ_CYCLES) throw new AssertionError("stopped early");
				circuit.settle();
				for (int k = 0; k < outputs.length; k++) actual[i][k] = (int) circuit.output(outputs[k]);
			}
			long elapsed = System.nanoTime() - start;
			for (int i = 0; i < TICKS; i++) {
				if (!Arrays.equals(expected[i], actual[i])) {
					throw new AssertionError(name + " tick " + i + ": " + Arrays.toString(actual[i]) + " instead of " + Arrays.toString(expected[i]));
				}
			}
			if (round >= 0) times[round] = (double) elapsed / TICKS;
		}
		Arrays.sort(times);
		System.out.printf("%s  %.0f ns / tick of %,d cycles, %.3f ns / cycle (median; quartiles %.0f to %.0f ns)%n", name,
				times[ROUNDS / 2], SEQ_CYCLES, times[ROUNDS / 2] / SEQ_CYCLES, times[ROUNDS / 4], times[ROUNDS * 3 / 4]);
	}

	private static void measure(String name, Circuit circuit, int[] pixels) {
		if (!INTERPRET && !circuit.compiled()) {
			throw new AssertionError(name);
		}
		Runnable sample = () -> {
			long value = circuit.output(0);
			if ((value >>> 34) != 0) pixels[(int) (value >>> 24) & 1023] = (int) value & 0xffffff;
		};
		int[] counts = new int[11];
		for (int i = -10; i < counts.length; i++) {
			long deadline = System.nanoTime() + 40_000_000;
			int cycles = pixels == null ? circuit.run(Integer.MAX_VALUE, deadline)
					: CALLBACK ? circuit.run(Integer.MAX_VALUE, deadline, sample)
					: circuit.runFrame(Integer.MAX_VALUE, deadline, 0, pixels);
			if (i >= 0) {
				counts[i] = cycles;
			}
		}
		Arrays.sort(counts);
		System.out.printf("%s  %,d cycles / 40 ms (median)%n", name, counts[counts.length / 2]);
	}
}
