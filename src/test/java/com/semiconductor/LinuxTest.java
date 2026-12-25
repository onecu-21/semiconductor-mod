package com.semiconductor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.BoardDesign.Connector;
import com.semiconductor.board.BoardDesign.PinRef;
import com.semiconductor.board.Terminal;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Rv32;
import com.semiconductor.sim.SimException;
import com.semiconductor.world.Keys;

class LinuxTest {
	/** src/test/riscv/linux.s */
	private static final byte[] PROGRAM = Base64.getDecoder().decode("NwQAELcEABGXAgAAk4KCEnOQUjADowUAtxP+7ZODA91jEnMQFwkAABMJCRWTAlAALyNZAK8jWeAvLgkQEw4eAK8uyRkvL8kZgy8J"
			+ "ABMF0ABjmq8MY5gODGMGDwwPEAAAgyIZADcDAERjnmIKlwIAAJOCQgFzkBI0cxAAMHMAIDBzAAAA/////xMFsAQjAKQAt0IAALOC"
			+ "kgA30wEAEwMDTCOgYgAjogIAEwMACHMQQzBzAFAQc2AEMHNwBDDjign+EwVABSMApACDQlQAk/ISAGOMAgADRQQAEwMQB2MMZQIj"
			+ "AKQAb/Bf/rfCABGTgoL/A6MCALcjAACTgwNxMwNzALdCABEjoGIAI6ICAHMAUBBv8J/7twIQETdTAAATA1NVI6BiABMFYAQjAKQA"
			+ "b/Cf//MiIDRjxAICk4ICAyMAVADzIhA0k4JCAHOQEjSTAjAAk5KyAHOgAjBzACAwkwkQALdCAACzgpIAEwPw/yOiYgBzACAwBwAA"
			+ "AEQAAAA=");

	private static long deadline() {
		return System.nanoTime() + 2_000_000_000L;
	}

	private static ChipFile chip(int ram) throws Exception {
		var bytes = new ByteArrayOutputStream();
		try (var zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write("""
					{"format":2,"name":"Linux","top":"linux","process":"3nm","package":"QFP144","ram":%d,"cmdline":"console=ttyS0"}
					""".formatted(ram).getBytes(StandardCharsets.UTF_8));
			zip.putNextEntry(new ZipEntry("program.bin"));
			zip.write(PROGRAM);
		}
		return ChipFile.read(bytes.toByteArray());
	}

	@Test
	void privilegedMachine() {
		Rv32 cpu = Rv32.linux(PROGRAM, "", 1 << 20);
		assertEquals(0, cpu.drain().length);
		cpu.run(10_000, deadline());
		cpu.run(10_000, deadline());
		// The timer is due at 120 ms, in the third tick.
		assertEquals("82K", new String(cpu.drain(), StandardCharsets.US_ASCII));
		cpu.run(10_000, deadline());
		assertEquals("T", new String(cpu.drain(), StandardCharsets.US_ASCII));
	}

	@Test
	void consoleSurvivesSavingAndPowersOff() throws Exception {
		ChipFile chip = chip(1);
		List<String> pins = chip.spec().pins().stream().map(ChipSpec.Pin::name).toList();
		BoardDesign design = BoardDesign.EMPTY.withChip(0, chip.spec())
				.withConnector(1, new Connector(1, new PinRef(0, pins.indexOf("keys")), 0, 64))
				.withConnector(3, new Connector(3, new PinRef(0, pins.indexOf("screen")), 0, 41));
		Board board = Board.link(design, spec -> chip);
		int[][] frames = {new int[65536]};
		for (int i = 0; i < 4; i++) board.runProcessors(frames, deadline());
		press(board, frames, 1L << Keys.SLASH | 1L << Keys.SHIFT);
		assertEquals("82KT?", board.processors().getFirst().console().line(0));
		// The first row of '8' is three lit pixels.
		assertEquals(0xcccccc, frames[0][0]);
		assertEquals(0, frames[0][3]);

		long[] state = board.saveState();
		Board restored = Board.link(design, spec -> chip);
		restored.loadState(state);
		assertArrayEquals(state, restored.saveState());
		press(restored, frames, 1L << Keys.A);
		assertEquals("82KT?a", restored.processors().getFirst().console().line(0));
		press(restored, frames, 1L << Keys.A + 'q' - 'a');
		assertEquals(Rv32.Stop.POWER_OFF, restored.processors().getFirst().core().stop());
		assertThrows(SimException.class, () -> chip(512));
	}

	private static void press(Board board, int[][] frames, long keys) {
		for (long held : new long[] {keys, 0}) {
			board.circuit().setInput(0, held);
			board.runProcessors(frames, deadline());
		}
	}

	private static String type(Terminal terminal, long keys) {
		return new String(terminal.type(keys), StandardCharsets.US_ASCII);
	}

	@Test
	void terminalSequencesAndKeys() {
		Terminal terminal = new Terminal();
		terminal.write("one\r\ntwo\033[1;2Hxx\033[2;1H\033[2P\033[31m!".getBytes(StandardCharsets.US_ASCII));
		assertEquals("oxx", terminal.line(0));
		assertEquals("!", terminal.line(1));
		terminal.write(("\033[H" + "a".repeat(64) + "\r\nb").getBytes(StandardCharsets.US_ASCII));
		assertEquals("b", terminal.line(1));
		terminal.write("\033[999;999H\n\033[6n".getBytes(StandardCharsets.US_ASCII));
		assertEquals("b", terminal.line(0));
		assertEquals("\033[32;64R", type(terminal, 0));
		long c = 1L << Keys.A + 2;
		assertEquals("\003", type(terminal, c | 1L << Keys.CONTROL));
		assertEquals("", type(terminal, 0));
		var held = new StringBuilder();
		for (int i = 0; i < 13; i++) held.append(type(terminal, c));
		assertEquals("ccc", held.toString());
	}
}
