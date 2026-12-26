package com.semiconductor.client;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.Terminal;
import com.semiconductor.world.ConsoleBlockEntity;

/** Turns console rows into styled text in the game's font, padded so that every character is equally wide. */
final class ConsoleText {
	static final int CELL_WIDTH = 6;
	static final int CELL_HEIGHT = 8;
	static final int WIDTH = Terminal.COLS * CELL_WIDTH;
	static final int HEIGHT = Terminal.ROWS * CELL_HEIGHT;
	private static final Style FONT = Style.EMPTY.withFont(new FontDescription.Resource(SemiconductorMod.id("console")));

	/** The font has blanks of -3 to 6 units around this character. */
	private static final char BLANK = '\uE010';

	interface Background {
		void fill(int left, int right, int rgb);
	}

	private ConsoleText() {
	}

	private static void pad(StringBuilder out, int units) {
		if (units != 0) out.append((char) (BLANK + units));
	}

	/** Centers the character in its cell. */
	private static void append(StringBuilder out, char c, Font font) {
		if (c == ' ') {
			out.append(c);
			return;
		}
		int spare = Math.clamp(CELL_WIDTH - font.width(Component.literal(String.valueOf(c)).withStyle(FONT)), -3, 6);
		pad(out, Math.max(0, spare / 2));
		out.append(c);
		pad(out, spare - Math.max(0, spare / 2));
	}

	/** The row's text, or null if it has none. */
	static FormattedCharSequence row(ConsoleBlockEntity console, int row, Font font) {
		MutableComponent line = Component.empty();
		boolean blank = true;
		for (int start = 0, end; start < Terminal.COLS; start = end) {
			int color = Terminal.foreground(console.cell(start, row));
			StringBuilder run = new StringBuilder();
			for (end = start; end < Terminal.COLS && Terminal.foreground(console.cell(end, row)) == color; end++) {
				append(run, Terminal.character(console.cell(end, row)), font);
			}
			blank &= run.toString().isBlank();
			line.append(Component.literal(run.toString()).withStyle(FONT.withColor(color)));
		}
		return blank ? null : line.getVisualOrderText();
	}

	/** Reports every stretch of the row that is not black. */
	static void backgrounds(ConsoleBlockEntity console, int row, Background out) {
		for (int start = 0, end; start < Terminal.COLS; start = end) {
			int color = Terminal.background(console.cell(start, row));
			end = start + 1;
			while (end < Terminal.COLS && Terminal.background(console.cell(end, row)) == color) end++;
			if (color != 0) out.fill(start * CELL_WIDTH, end * CELL_WIDTH, color);
		}
	}
}
