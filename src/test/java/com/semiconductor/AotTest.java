package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;

class AotTest {
	static boolean nativeEnabled() {
		return Boolean.getBoolean("semiconductor.aot") || Boolean.getBoolean("semiconductor.jit");
	}

	@Test
	void cachedCodeDoesNotShareState() {
		Netlist net = CircuitBenchmark.counters(16);
		int[] clock = net.port("clk").bits();
		Circuit a = Circuit.hybrid(net, clock);
		Circuit b = Circuit.hybrid(net, clock);
		a.run(101, System.nanoTime() + 1_000_000_000L);
		assertEquals(101, a.saveState()[0]);
		assertEquals(0, b.saveState()[0]);
	}

	@Test
	@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "semiconductor.jit", matches = "true")
	void liveBoardRetainsJitAfterCacheEviction() {
		int[] clock = {2};
		Circuit first = Circuit.hybrid(CircuitBenchmark.counters(1), clock);
		assertTrue(first.awaitNative());
		for (int lanes = 2; lanes <= 34; lanes++) {
			assertTrue(Circuit.hybrid(CircuitBenchmark.counters(lanes), clock).awaitNative());
		}
		System.gc();
		assertEquals(12345, first.run(12345, System.nanoTime() + 1_000_000_000L));
		assertEquals(12345, first.saveState()[0]);
	}

	@Test
	void idleDisplayStillDrawsAndCallbacksRunEveryCycle() {
		int[] port = new int[35];
		port[34] = port[24] = port[0] = 1; // write color 1 at (1, 0)
		var net = new Netlist(List.of(new Netlist.Port("screen", false, port)), List.of(), Map.of());
		Circuit circuit = Circuit.hybrid(net, new int[0]);
		if (nativeEnabled()) assertTrue(circuit.awaitNative());
		int[] pixels = new int[1024];
		Arrays.fill(pixels, -1);
		long deadline = System.nanoTime() + 1_000_000_000L;
		assertEquals(0, circuit.runFrame(0, deadline, 0, pixels));
		assertEquals(-1, pixels[1]);
		assertEquals(10_000, circuit.runFrame(10_000, deadline, 0, pixels));
		assertEquals(1, pixels[1]);
		assertEquals(-1, pixels[0]);
		int[] calls = {0};
		circuit.run(257, deadline, () -> calls[0]++);
		assertEquals(257, calls[0]);
	}

	@Test
	void memoryOnlyChangesPreventSkipping() {
		int[] clock = {2};
		var ram = new Netlist.Cell("ram", "$mem_v2", Map.of("RD_DATA", new int[0], "WR_CLK", clock,
				"WR_EN", new int[] {1, 0}, "WR_ADDR", new int[] {0}, "WR_DATA", new int[] {3, 1}),
				Map.of("WIDTH", "10", "SIZE", "1", "ABITS", "1", "WR_PORTS", "1"));
		var net = new Netlist(List.of(new Netlist.Port("data", true, new int[] {3})), List.of(ram), Map.of());
		Circuit circuit = Circuit.hybrid(net, clock);
		if (nativeEnabled()) assertTrue(circuit.awaitNative());
		for (long data : new long[] {1, 1, 0, 0, 1}) {
			circuit.setInput(0, data);
			assertEquals(8193, circuit.run(8193, System.nanoTime() + 1_000_000_000L));
			assertArrayEquals(new long[] {data}, circuit.saveState());
		}
	}

	@Test
	void periodicCounterWrapsAcrossBatchBoundaries() {
		Netlist net = SimulationTest.chip("counter4").netlist();
		Circuit circuit = Circuit.hybrid(net, net.port("clk").bits());
		if (nativeEnabled()) assertTrue(circuit.awaitNative());
		assertEquals(8195, circuit.run(8195, System.nanoTime() + 1_000_000_000L));
		assertEquals(3, circuit.output(0));
	}

	/** Skipping cycles must not be visible: compare with stepping one edge at a time. */
	@Test
	void idleCircuitsMatchSteppingEveryCycle() {
		for (String name : new String[] {"seq", "counter4", "screen", "rom", "keys"}) {
			var chip = SimulationTest.chip(name);
			Netlist net = chip.netlist();
			int[] clock = chip.spec().pins().stream().filter(p -> p.clock())
					.flatMapToInt(p -> Arrays.stream(net.port(p.name()).bits())).toArray();
			Circuit reference = Circuit.compile(net, clock);
			Circuit fast = Circuit.hybrid(net, clock);
			if (nativeEnabled()) assertTrue(fast.awaitNative(), name);
			int inputs = (int) net.ports().stream().filter(Netlist.Port::input).count();
			Random random = new Random(3);
			for (int i = 0; i < 200; i++) {
				for (int input = 0; input < inputs; input++) {
					long value = random.nextBoolean() ? 0 : random.nextInt(4) == 0 ? -1L : random.nextLong();
					reference.setInput(input, value);
					fast.setInput(input, value);
				}
				reference.settle();
				for (int cycle = 0; cycle < 300; cycle++) reference.clock();
				assertEquals(300, fast.run(300, System.nanoTime() + 1_000_000_000L), name);
				assertArrayEquals(reference.saveState(), fast.saveState(), name);
				for (int output = 0; output < net.ports().size() - inputs; output++) {
					assertEquals(reference.output(output), fast.output(output), name);
				}
			}
		}
	}

	@Test
	@EnabledIf("nativeEnabled")
	void batchesMatchInterpreterAcrossInputChangesAndRestores() {
		for (String name : new String[] {"ops", "seq", "counter4", "inverter", "screen", "wide", "rom", "keys"}) {
			var chip = SimulationTest.chip(name);
			Netlist net = chip.netlist();
			int[] clock = chip.spec().pins().stream().filter(p -> p.clock())
					.flatMapToInt(p -> Arrays.stream(net.port(p.name()).bits())).toArray();
			Circuit reference = Circuit.compile(net, clock);
			Circuit fast = Circuit.hybrid(net, clock);
			assertTrue(fast.awaitNative(), name);
			int inputs = (int) net.ports().stream().filter(Netlist.Port::input).count();
			int size = name.equals("screen") ? 1024 : name.equals("wide") ? 65536 : 0;
			int[] pixels = new int[size];
			int[] expected = new int[size];
			Random random = new Random(12);
			for (int i = 0; i < 100; i++) {
				for (int input = 0; input < inputs; input++) {
					long value = random.nextLong();
					reference.setInput(input, value);
					fast.setInput(input, value);
				}
				int count = 1 + random.nextInt(200);
				long deadline = System.nanoTime() + 1_000_000_000L;
				if (size == 0) {
					reference.run(count, deadline);
					assertEquals(count, fast.run(count, deadline), name);
				} else {
					reference.runFrame(count, deadline, 0, expected);
					assertEquals(count, fast.runFrame(count, deadline, 0, pixels), name);
					assertArrayEquals(expected, pixels, name);
				}
				assertArrayEquals(reference.saveState(), fast.saveState(), name);
				for (int output = 0; output < net.ports().size() - inputs; output++) {
					assertEquals(reference.output(output), fast.output(output), name);
				}
				if (i == 50) {
					long[] state = reference.saveState();
					fast = Circuit.hybrid(net, clock);
					fast.loadState(state);
				}
			}
		}
	}
}
