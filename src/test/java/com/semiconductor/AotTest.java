package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;

class AotTest {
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
	@EnabledIfSystemProperty(named = "semiconductor.aot", matches = "true")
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
