package com.semiconductor;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.sim.ChipLlvm;

class ChipLlvmTest {
	private static Board wire(ChipFile chip) {
		var design = BoardDesign.EMPTY.withChip(0, chip.spec());
		var pins = chip.spec().pins().stream().map(p -> p.name()).toList();
		int side = 0;
		// Deliberately reorder ports and split din into two separately driven nibbles.
		for (String name : List.of("we", "din", "din", "en", "q", "count")) {
			var pin = new BoardDesign.PinRef(0, pins.indexOf(name));
			int width = switch (name) { case "din", "count" -> 4; case "q" -> 8; default -> 1; };
			int bit = side == 1 || name.equals("count") ? 4 : 0;
			design = design.withConnector(side, new BoardDesign.Connector(side, pin, bit, width));
			side++;
		}
		return Board.link(design, spec -> chip);
	}

	@Test
	void packagedKernelPreservesWiringAndState() {
		var chip = SimulationTest.chip("seq-llvm");
		assertArrayEquals(new byte[]{66, 67, (byte) 0xc0, (byte) 0xde}, java.util.Arrays.copyOf(chip.bitcode(), 4));
		var compiled = wire(chip);
		var legacy = wire(SimulationTest.chip("seq"));
		if (Boolean.getBoolean("semiconductor.jit")) assertTrue(compiled.circuit().awaitNative());
		for (int round = 0; round < 3; round++) {
			for (Board board : List.of(compiled, legacy)) {
				var c = board.circuit();
				c.setInput(0, 1);
				c.setInput(1, 10 + round);
				c.setInput(2, 5);
				c.setInput(3, 1);
				assertEquals(33, c.run(33, System.nanoTime() + 1_000_000_000L));
				assertEquals(0xa5 + 16 * round, c.output(0));
				assertEquals((round + 1) * 33 / 16, c.output(1));
			}
			assertArrayEquals(legacy.saveState(), compiled.saveState());
		}
	}

	@Test
	@EnabledIfSystemProperty(named = "semiconductor.jit", matches = "true")
	void compilerEmitsBitcode(@TempDir Path dir) throws Exception {
		var input = dir.resolve("netlist.json");
		var output = dir.resolve("simulate.bc");
		try (var zip = new java.util.zip.ZipInputStream(getClass().getResourceAsStream("/chips/counter4.chip"))) {
			for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
				if (e.getName().equals("netlist.json")) Files.copy(zip, input);
			}
		}
		ChipLlvm.main(new String[]{input.toString(), output.toString(), "counter4", "clk"});
		assertTrue(Files.size(output) > 4);
	}
}
