package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;

/** The compiled circuit has to do exactly what the interpreter does. */
class JitTest {
	@Test
	void compiledCircuitsMatchTheInterpreter() {
		for (String name : new String[] {"ops", "seq", "counter4", "inverter", "screen", "wide", "rom", "keys"}) {
			ChipFile file = SimulationTest.chip(name);
			Netlist netlist = file.netlist();
			int[] clock = file.spec().pins().stream().filter(p -> p.clock())
					.flatMapToInt(p -> java.util.Arrays.stream(netlist.port(p.name()).bits())).toArray();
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
