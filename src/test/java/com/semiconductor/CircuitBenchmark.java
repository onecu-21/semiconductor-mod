package com.semiconductor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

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

	private static Circuit build(Netlist net, int[] clock) {
		if (!Boolean.getBoolean("semiconductor.aot")) return Circuit.compile(net, clock).jit();
		Circuit circuit = Circuit.hybrid(net, clock);
		if (!circuit.awaitNative()) throw new AssertionError("No working native compiler");
		return circuit;
	}

	public static void main(String[] args) {
		measure("128 counters", build(counters(128), new int[] {2}), null);
		for (String name : List.of("seq", "screen")) {
			Netlist net = SimulationTest.chip(name).netlist();
			Circuit circuit = build(net, net.port("clk").bits());
			if (name.equals("seq")) {
				var inputs = net.ports().stream().filter(Netlist.Port::input).map(Netlist.Port::name).toList();
				circuit.setInput(inputs.indexOf("en"), 1);
				circuit.setInput(inputs.indexOf("we"), 1);
				circuit.setInput(inputs.indexOf("din"), 42);
				measure(name, circuit, null);
			} else {
				int[] pixels = new int[1024];
				measure(name, circuit, pixels);
				if (Arrays.stream(pixels).allMatch(pixel -> pixel == 0)) {
					throw new AssertionError("No pixels written");
				}
			}
		}
	}

	private static void measure(String name, Circuit circuit, int[] pixels) {
		if (!circuit.compiled()) {
			throw new AssertionError(name);
		}
		int[] counts = new int[11];
		for (int i = -10; i < counts.length; i++) {
			long deadline = System.nanoTime() + 40_000_000;
			int cycles = pixels == null ? circuit.run(Integer.MAX_VALUE, deadline)
					: circuit.runFrame(Integer.MAX_VALUE, deadline, 0, pixels);
			if (i >= 0) {
				counts[i] = cycles;
			}
		}
		Arrays.sort(counts);
		System.out.printf("%s  %,d cycles / 40 ms (median)%n", name, counts[counts.length / 2]);
	}
}
