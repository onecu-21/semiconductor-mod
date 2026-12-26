package com.semiconductor;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.BoardDesign.Connector;
import com.semiconductor.board.BoardDesign.PinRef;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.Disk;
import com.semiconductor.sim.SimException;
import com.semiconductor.world.Keys;

class SsdTest {
	private static final long GIB = 1L << 30;

	private static ChipFile ssd(int mib) throws IOException {
		var bytes = new ByteArrayOutputStream();
		try (var zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("manifest.json"));
			zip.write("{\"format\":2,\"name\":\"SSD\",\"top\":\"ssd\",\"process\":\"3nm\",\"package\":\"DIP8\",\"size\":%d}".formatted(mib).getBytes(StandardCharsets.UTF_8));
		}
		return ChipFile.read(bytes.toByteArray());
	}

	private static PinRef pin(ChipFile file, int slot, String name) {
		return new PinRef(slot, file.spec().pins().stream().map(ChipSpec.Pin::name).toList().indexOf(name));
	}

	private record Computer(BoardDesign design, Function<ChipSpec, ChipFile> library) {
		static Computer of(ChipFile cpu) throws IOException {
			ChipFile dram = SimulationTest.chip("dram");
			ChipFile ssd = ssd(1024);
			var design = BoardDesign.EMPTY.withChip(0, cpu.spec()).withChip(1, dram.spec()).withChip(2, ssd.spec().withDisk("a"))
					.withWire(pin(cpu, 0, "dram"), pin(dram, 1, "dram")).withWire(pin(dram, 1, "dram"), pin(ssd, 2, "bus"))
					.withConnector(0, new Connector(0, pin(cpu, 0, "keys"), 0, 64))
					.withConnector(1, new Connector(1, pin(cpu, 0, "screen"), 0, 41));
			return new Computer(design, spec -> spec.hash().equals(cpu.spec().hash()) ? cpu
					: spec.hash().equals(dram.spec().hash()) ? dram : ssd);
		}

		Board start(Path file) {
			BiFunction<ChipSpec, Long, Disk> storage = (spec, bytes) -> {
				assertEquals("a", spec.disk());
				return Disk.open(file, bytes);
			};
			return Board.link(design, library, storage);
		}
	}

	@Test
	void sizesAndWiring(@TempDir Path dir) throws Exception {
		assertEquals(GIB, ssd(1024).diskBytes());
		assertThrows(SimException.class, () -> ssd(1025));
		assertThrows(SimException.class, () -> ssd(15));
		ChipFile cpu = SimulationTest.chip("sv32");
		var computer = Computer.of(cpu);
		Path file = dir.resolve("disk.img");
		assertThrows(SimException.class, () -> Board.link(computer.design, computer.library));
		var loose = new Computer(computer.design.withoutPin(new PinRef(2, 0)), computer.library);
		assertThrows(SimException.class, () -> loose.start(file));
		assertFalse(Files.exists(file));
		try (Board board = computer.start(file)) {
			// The same SSD cannot be in two computers, and trying must not disturb the first.
			assertThrows(SimException.class, () -> computer.start(file));
			assertThrows(SimException.class, () -> computer.start(file));
			assertEquals(1, board.disks().size());
		}
		computer.start(file).close();
	}

	/** Types a line, then runs until the text shows up. */
	private static void shell(Board board, String line, String expected) {
		var console = board.processors().getFirst().console();
		int[][] frames = {new int[65536]};
		int sent = 0;
		for (int tick = 0; tick < 4000; tick++) {
			long pressed = 0;
			if (sent < line.length() && tick % 2 == 0) pressed = keys(line.charAt(sent++));
			board.circuit().setInput(0, pressed);
			board.runProcessors(frames, System.nanoTime() + 40_000_000);
			if (sent < line.length()) continue;
			for (int row = 0; row < 32; row++) if (console.line(row).equals(expected)) return;
		}
		var text = new StringBuilder();
		for (int row = 0; row < 32; row++) text.append(console.line(row)).append('\n');
		fail(line + "\n" + text);
	}

	private static long keys(char c) {
		long shift = 1L << Keys.SHIFT;
		return switch (c) {
			case ' ' -> 1L << Keys.SPACE;
			case '\r' -> 1L << Keys.ENTER;
			case '/' -> 1L << Keys.SLASH;
			case ';' -> 1L << Keys.SEMICOLON;
			case '-' -> 1L << Keys.MINUS;
			case '=' -> 1L << Keys.EQUALS;
			case '>' -> shift | 1L << Keys.PERIOD;
			case '&' -> shift | 1L << Keys.DIGIT_0 + 7;
			case '|' -> shift | 1L << Keys.BACKSLASH;
			default -> 1L << (c >= 'a' ? c - 'a' : Keys.DIGIT_0 + c - '0');
		};
	}

	/** The GPL kernel and root filesystem are built locally, outside the test fixtures. */
	@Test
	void linuxKeepsFiles(@TempDir Path dir) throws Exception {
		Path path = Path.of("examples/sv32-linux/LinuxSv32.chip");
		Assumptions.assumeTrue(Files.isRegularFile(path));
		var computer = Computer.of(ChipFile.read(Files.readAllBytes(path)));
		Path file = dir.resolve("disk.img");
		long start = System.nanoTime();
		long[] state;
		long[] stamps;
		try (Board board = computer.start(file)) {
			if (Boolean.getBoolean("semiconductor.aot")) assertTrue(board.processors().getFirst().core().awaitNative());
			shell(board, "", "sv32 #");
			shell(board, "clear;df -m /mnt | grep -c 100\r", "1");
			shell(board, "clear;dd if=/bin/busybox of=/mnt/big;sync;echo ok1\r", "ok1");
			shell(board, "clear;echo hello > /mnt/a;sync;cat /mnt/a\r", "hello");
			state = board.saveState();
			stamps = board.stamps();
			assertTrue(board.unchanged(stamps));
		}
		System.out.printf("SSD: first boot %.1f s, %d KiB on disk%n", (System.nanoTime() - start) / 1e9,
				Long.parseLong(new String(new ProcessBuilder("du", "-k", file.toString()).start().inputReader().readLine().split("\\s")[0])));
		// Going on from a saved world: the disk is as it was, and so are its registers.
		try (Board board = computer.start(file)) {
			assertTrue(board.unchanged(stamps));
			board.loadState(state);
			assertArrayEquals(state, board.saveState());
			shell(board, "clear;echo more > /mnt/b;sync;cat /mnt/b\r", "more");
			// That write is not in the saved RAM.
			assertFalse(board.unchanged(stamps));
		}
		// Power off and on.
		try (Board board = computer.start(file)) {
			assertFalse(board.unchanged(stamps));
			shell(board, "", "sv32 #");
			shell(board, "clear;cat /mnt/a\r", "hello");
			shell(board, "clear;cat /mnt/b\r", "more");
			shell(board, "clear;cmp /mnt/big /bin/busybox && echo same=1\r", "same=1");
		}
	}
}
