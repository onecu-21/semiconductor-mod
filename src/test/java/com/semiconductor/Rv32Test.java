package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.BoardDesign.Connector;
import com.semiconductor.board.BoardDesign.PinRef;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Rv32;
import com.semiconductor.sim.SimException;

class Rv32Test {
	private static long deadline() {
		return System.nanoTime() + 2_000_000_000L;
	}

	private static Rv32 machine(int... instructions) {
		var image = ByteBuffer.allocate(instructions.length * 4).order(ByteOrder.LITTLE_ENDIAN);
		image.asIntBuffer().put(instructions);
		return new Rv32(image.array(), 1024);
	}

	@Test
	void loopMemoryMultiplyAndReturn() {
		// Sum 150..1, multiply high, divide by zero, access mixed widths, call a subroutine.
		Rv32 cpu = machine(0x09600293, 0x00000313, 0x00530333, 0xfff28293, 0xfe029ce3,
				0xfff00393, 0x00200e13, 0x03c3beb3, 0x0273af33, 0x03c39fb3, 0x0203c533, 0x0203e5b3,
				0x10000413, 0x00642023, 0x00740123, 0xffc41f23, 0x00240603, 0x00244683, 0xffe41703,
				0x00042783, 0x008000ef, 0x00100073, 0x02a00813, 0x00008067);
		assertEquals(0, cpu.run(500, System.nanoTime() - 1));
		assertEquals(256, cpu.run(256, deadline()));
		assertEquals(214, cpu.run(256, deadline()));
		assertEquals(Rv32.Stop.BREAKPOINT, cpu.stop());
		assertEquals(84, cpu.pc());
		assertEquals(11325, cpu.register(6));
		assertEquals(1, cpu.register(29));
		for (int r : new int[] {30, 31, 10, 11, 12}) assertEquals(-1, cpu.register(r));
		assertEquals(255, cpu.register(13));
		assertEquals(2, cpu.register(14));
		assertEquals(0xff0000 | 11325, cpu.register(15));
		assertEquals(42, cpu.register(16));
		assertEquals(0, cpu.run(1, deadline()));
	}

	@Test
	void trapsDoNotRetireOrCorruptRegisters() {
		List<Rv32.Stop> reasons = List.of(Rv32.Stop.ILLEGAL, Rv32.Stop.ECALL, Rv32.Stop.MISALIGNED,
				Rv32.Stop.LOAD_FAULT, Rv32.Stop.STORE_FAULT, Rv32.Stop.MISALIGNED);
		int[] bad = {0xffffffff, 0x73, 0x002000ef, 0xffc02083, 0x40002023, 0x00102083};
		for (int i = 0; i < bad.length; i++) {
			Rv32 cpu = machine(bad[i]);
			assertEquals(0, cpu.run(1, deadline()));
			assertEquals(reasons.get(i), cpu.stop());
			assertEquals(0, cpu.pc());
			assertEquals(0, cpu.register(1));
		}
		Rv32 jump = machine(0x40000067);
		assertEquals(1, jump.run(2, deadline()));
		assertEquals(Rv32.Stop.FETCH_FAULT, jump.stop());
	}

	@Test
	void sparseRamYieldAndSavedPages() {
		// Write 42 near 1 GiB, read it back, then give up the turn twice.
		int[] program = {0x400002b7, 0x02a00313, 0x0062a023, 0x0002a383, 0x000c0e37, 0xfe0e2423, 0xfe0e2423, 0x00100073};
		var image = ByteBuffer.allocate(program.length * 4).order(ByteOrder.LITTLE_ENDIAN);
		image.asIntBuffer().put(program);
		Rv32 cpu = new Rv32(image.array(), Rv32.MAX_ADDRESS_BYTES);
		assertEquals(6, cpu.run(100, deadline()));
		assertEquals(Rv32.Stop.RUNNING, cpu.stop());
		assertEquals(42, cpu.register(7));
		long[] state = new long[cpu.stateSize()];
		cpu.save(state, 0);
		Rv32 other = new Rv32(image.array(), Rv32.MAX_ADDRESS_BYTES);
		assertEquals(state.length, other.savedSize(state, 0));
		other.restore(state, 0);
		assertEquals(42, other.word(0x40000000));
		assertEquals(1, other.run(100, deadline()));
		assertEquals(0, other.run(100, deadline()));
		assertEquals(Rv32.Stop.BREAKPOINT, other.stop());
		assertEquals(-1, new Rv32(image.array(), 1024).savedSize(state, 0));
	}

	private static PinRef pin(ChipFile file, int slot, String name) {
		return new PinRef(slot, file.spec().pins().stream().map(ChipSpec.Pin::name).toList().indexOf(name));
	}

	@Test
	void firmwareDrivesLogicAndResumesFromBoardState() {
		ChipFile cpu = SimulationTest.chip("rv32");
		ChipFile inv = SimulationTest.chip("inverter");
		BoardDesign design = BoardDesign.EMPTY.withChip(0, cpu.spec()).withChip(1, inv.spec())
				.withWire(pin(cpu, 0, "gpio_out"), pin(inv, 1, "a"))
				.withConnector(0, new Connector(0, pin(cpu, 0, "gpio_in"), 0, 4))
				.withConnector(1, new Connector(1, pin(cpu, 0, "keys"), 0, 64))
				.withConnector(2, new Connector(2, pin(inv, 1, "y"), 0, 4))
				.withConnector(3, new Connector(3, pin(cpu, 0, "screen"), 0, 41));
		Board board = Board.link(design, spec -> spec.equals(cpu.spec()) ? cpu : inv);
		int[][] frames = {null, new int[65536]};
		board.circuit().setInput(0, 6);
		for (int i = 0; i < 80; i++) board.runProcessors(frames, deadline());
		board.circuit().settle();
		assertEquals(9, board.circuit().output(0));
		assertEquals(0xffff55, frames[1][65535]);
		assertEquals(Rv32.Stop.RUNNING, board.processors().getFirst().core().stop());
		long[] snapshot = board.saveState();
		Board restored = Board.link(design, spec -> spec.equals(cpu.spec()) ? cpu : inv);
		restored.loadState(snapshot);
		assertArrayEquals(snapshot, restored.saveState());
		assertEquals(9, restored.circuit().output(0));
		restored.circuit().setInput(0, 6);
		restored.circuit().setInput(1, 1);
		restored.runProcessors(frames, deadline());
		restored.circuit().settle();
		assertEquals(6, restored.circuit().output(0));
		assertEquals(0x120055, frames[1][18]);
		assertThrows(SimException.class, () -> Board.link(design.withConnector(3,
				new Connector(3, pin(cpu, 0, "screen"), 0, 4)), spec -> spec.equals(cpu.spec()) ? cpu : inv));
	}
}
