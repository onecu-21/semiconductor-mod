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
		for (String name : List.of("seq", "screen")) {
			if (name.equals("screen") && Boolean.getBoolean("benchmark.noDisplay")) continue;
			Netlist net = fixture(name);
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
