package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;

/** The compiled circuit has to do exactly what the interpreter does. */
class JitTest {
	@Test
	void simultaneousRegisterAndMemoryWritesReadOldValues() {
		int[] clk = {2};
		int[] a = {3};
		int[] b = {4};
		int[] enable = new int[64];
		Arrays.fill(enable, 4);
		var cells = List.of(
				new Netlist.Cell("left", "$dff", Map.of("CLK", clk, "Q", a, "D", b), Map.of("CLK_POLARITY", "1")),
				new Netlist.Cell("right", "$dff", Map.of("CLK", clk, "Q", b, "D", a), Map.of("CLK_POLARITY", "1")),
				new Netlist.Cell("ram", "$mem_v2", Map.of("RD_DATA", new int[0], "WR_CLK", clk,
						"WR_EN", enable, "WR_ADDR", a, "WR_DATA", enable),
						Map.of("WIDTH", "1000000", "SIZE", "10", "ABITS", "1", "WR_PORTS", "1")));
		var net = new Netlist(List.of(new Netlist.Port("clk", true, clk)), cells, Map.of(4, 1));
		Circuit circuit = Circuit.compile(net, clk).jit();
		assertTrue(circuit.compiled());
		circuit.settle();
		circuit.clock();
		assertArrayEquals(new long[] {1, 0, -1, 0}, circuit.saveState());
		circuit.clock();
		assertArrayEquals(new long[] {0, 1, -1, 0}, circuit.saveState());
	}

	@Test
	void registerEnablesAcrossChunksMatchInterpreter() {
		Netlist net = CircuitBenchmark.counters(128);
		int[] clock = net.port("clk").bits();
		Circuit slow = Circuit.compile(net, clock);
		Circuit fast = Circuit.compile(net, clock).jit();
		assertTrue(fast.compiled());
		slow.run(4096, System.nanoTime() + 60_000_000_000L);
		fast.run(4096, System.nanoTime() + 60_000_000_000L);
		assertArrayEquals(slow.saveState(), fast.saveState());
	}

	@Test
	void compiledCircuitsMatchTheInterpreter() {
		for (String name : new String[] {"ops", "seq", "counter4", "inverter", "screen", "wide", "rom", "keys"}) {
			ChipFile file = SimulationTest.chip(name);
			Netlist netlist = file.netlist();
			int[] clock = file.spec().pins().stream().filter(p -> p.clock())
					.flatMapToInt(p -> Arrays.stream(netlist.port(p.name()).bits())).toArray();
			Circuit slow = Circuit.compile(netlist, clock);
			Circuit fast = Circuit.compile(netlist, clock).jit();
			assertTrue(fast.compiled(), name);
			long inputs = netlist.ports().stream().filter(Netlist.Port::input).count();
			long outputs = netlist.ports().size() - inputs;
			Random random = new Random(7);
			slow.settle();
			fast.settle();
			for (int cycle = 0; cycle < 20_000; cycle++) {
				// Change the inputs now and then, so that enables and resets get held.
				if (cycle % 3 == 0) {
					for (int i = 0; i < inputs; i++) {
						long value = random.nextInt(4) == 0 ? random.nextInt(2) : random.nextLong();
						int width = netlist.ports().stream().filter(Netlist.Port::input).toList().get(i).bits().length;
						value &= width >= 64 ? -1L : (1L << width) - 1;
						slow.setInput(i, value);
						fast.setInput(i, value);
					}
					slow.settle();
					fast.settle();
				}
				for (int i = 0; i < outputs; i++) {
					assertEquals(slow.output(i), fast.output(i), name + " output " + i + " cycle " + cycle);
				}
				slow.clock();
				fast.clock();
			}
			assertArrayEquals(slow.saveState(), fast.saveState(), name);
		}
	}
}
