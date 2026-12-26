package com.semiconductor.board;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import com.semiconductor.world.Keys;

/** The console of a Linux chip: serial bytes to 64 by 32 characters on a 256 by 256 screen, and keys to bytes. */
public final class Terminal {
	public static final int COLS = 64;
	public static final int ROWS = 32;
	private static final int CELLS = COLS * ROWS;
	private static final int PLAIN = 7 << 8 | ' ';
	/** Ticks before a held key repeats, and between repeats. */
	private static final int REPEAT_DELAY = 10;
	private static final int REPEAT_TICKS = 2;
	private static final int[] COLORS = {
			0x000000, 0xcc3333, 0x33aa33, 0xbb8822, 0x4466dd, 0xaa44aa, 0x33aaaa, 0xcccccc,
			0x777777, 0xff6666, 0x66ee66, 0xffff66, 0x7799ff, 0xff77ff, 0x66ffff, 0xffffff};
	/** ' ' to '~', 3 by 7 pixels: one octal digit per row from the top. */
	private static final int[] FONT = {
			0000000, 02220200, 05500000, 05757500, 02763720, 05124500, 02525300, 02200000,
			01222100, 04222400, 00525000, 00272000, 00000240, 00070000, 00000200, 01122400,
			07555700, 02622700, 07174700, 07131700, 05571100, 07471700, 07475700, 07112200,
			07575700, 07571700, 00202000, 00202400, 01242100, 00707000, 04212400, 07120200,
			02574300, 02575500, 06565600, 03444300, 06555600, 07464700, 07464400, 03455300,
			05575500, 07222700, 01115200, 05565500, 04444700, 05775500, 06555500, 02555200,
			06564400, 02555210, 06565500, 03421600, 07222200, 05555700, 05555200, 05577500,
			05525500, 05522200, 07124700, 06444600, 04422100, 03111300, 02500000, 00000070,
			04200000, 00355300, 04655600, 00344300, 01355300, 00256300, 01272200, 00355316,
			04655500, 02062700, 01011152, 04566500, 06222700, 00775500, 00655500, 00255200,
			00655644, 00355311, 00564400, 00363600, 02722100, 00555300, 00555200, 00557700,
			00522500, 00555316, 00736700, 01262100, 02222220, 04232400, 00174000};
	private static final String SYMBOLS = ",.-/;='[]\\`";
	private static final String SHIFTED = "<>_?:+\"{}|~";
	private static final String SHIFTED_DIGITS = ")!@#$%^&*(";

	/** Character, then foreground at bit 8 and background at bit 12. */
	private final int[] cells = new int[CELLS];
	private final ByteArrayOutputStream replies = new ByteArrayOutputStream();
	private int x, y, savedX, savedY;
	private int foreground = 7, background;
	private boolean bold, inverse, hidden;
	private int top, bottom = ROWS - 1;
	/** 0 outside a sequence, 1 after ESC, 2 inside CSI, 3 inside OSC, 4 before a charset name. */
	private int state;
	private final int[] args = new int[8];
	private int count;
	private boolean query;
	private long held;
	private int repeating = -1, repeatIn;

	public Terminal() {
		Arrays.fill(cells, PLAIN);
	}

	/** What the held keys send this tick, plus the terminal's own replies. */
	public byte[] type(long keys) {
		long pressed = keys & ~held;
		held = keys;
		for (int key = 0; key < Keys.COUNT; key++) {
			if ((pressed >>> key & 1) != 0 && send(key, keys)) {
				repeating = key;
				repeatIn = REPEAT_DELAY;
			}
		}
		if (repeating >= 0) {
			if ((keys >>> repeating & 1) == 0) {
				repeating = -1;
			} else if ((pressed >>> repeating & 1) == 0 && --repeatIn <= 0) {
				send(repeating, keys);
				repeatIn = REPEAT_TICKS;
			}
		}
		byte[] bytes = replies.toByteArray();
		replies.reset();
		return bytes;
	}

	private boolean send(int key, long keys) {
		boolean shift = (keys >>> Keys.SHIFT & 1) != 0;
		boolean control = (keys >>> Keys.CONTROL & 1) != 0;
		int symbol = key >= Keys.COMMA && key < Keys.COUNT ? key - Keys.COMMA : -1;
		if (key < Keys.DIGIT_0) {
			replies.write(control ? key + 1 : (shift ? 'A' : 'a') + key);
		} else if (key < Keys.SPACE) {
			replies.write(shift ? SHIFTED_DIGITS.charAt(key - Keys.DIGIT_0) : '0' + key - Keys.DIGIT_0);
		} else if (symbol >= 0) {
			char c = (shift ? SHIFTED : SYMBOLS).charAt(symbol);
			// Ctrl+[ is Escape, which the game keeps for itself.
			replies.write(control && c >= '[' && c <= '_' ? c & 31 : c);
		} else {
			switch (key) {
				case Keys.SPACE -> replies.write(' ');
				case Keys.ENTER -> replies.write('\r');
				case Keys.BACKSPACE -> replies.write(127);
				case Keys.TAB -> replies.write('\t');
				case Keys.UP -> reply("\033[A");
				case Keys.DOWN -> reply("\033[B");
				case Keys.RIGHT -> reply("\033[C");
				case Keys.LEFT -> reply("\033[D");
				default -> {
					return false;
				}
			}
		}
		return true;
	}

	private void reply(String text) {
		replies.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
	}

	public void write(byte[] bytes) {
		for (byte b : bytes) {
			write(b & 255);
		}
	}

	private void write(int c) {
		if (c == 27) {
			state = 1;
		} else if (c < 32) {
			if (state == 3 && c == 7) state = 0;
			else control(c);
		} else if (state == 1) {
			escape(c);
		} else if (state == 2) {
			if (c >= '0' && c <= '9') args[count] = Math.min(9999, args[count] * 10 + c - '0');
			else if (c == ';') count = Math.min(count + 1, args.length - 1);
			else if (c == '?') query = true;
			else if (c >= '@') {
				state = 0;
				if (query) {
					if (args[0] == 25) hidden = c == 'l';
				} else {
					sequence(c);
				}
			}
		} else if (state == 4) {
			state = 0;
		} else if (state == 0 && c != 127) {
			// The cursor waits past the last column, so a full line does not leave a blank one.
			if (x == COLS) {
				x = 0;
				lineFeed();
			}
			int fore = foreground | (bold ? 8 : 0);
			cells[y * COLS + x++] = (inverse ? background << 8 | fore << 12 : fore << 8 | background << 12) | (c < 127 ? c : '?');
		}
	}

	private void control(int c) {
		switch (c) {
			case '\r' -> x = 0;
			case '\n' -> lineFeed();
			case '\b' -> x = Math.max(0, Math.min(x, COLS - 1) - 1);
			case '\t' -> x = Math.min(COLS - 1, (x | 7) + 1);
			default -> { }
		}
	}

	private void escape(int c) {
		state = 0;
		switch (c) {
			case '[' -> {
				state = 2;
				count = 0;
				query = false;
				Arrays.fill(args, 0);
			}
			case ']' -> state = 3;
			case '(', ')' -> state = 4;
			case '7' -> saveCursor();
			case '8' -> restoreCursor();
			case 'D' -> lineFeed();
			case 'M' -> {
				if (y == top) scroll(top, bottom, -1);
				else y = Math.max(0, y - 1);
			}
			case 'c' -> {
				Arrays.fill(cells, PLAIN);
				x = y = top = 0;
				bottom = ROWS - 1;
				attribute(0);
			}
			default -> { }
		}
	}

	private void saveCursor() {
		savedX = x;
		savedY = y;
	}

	private void restoreCursor() {
		x = savedX;
		y = savedY;
	}

	private void sequence(int c) {
		int n = Math.max(1, args[0]);
		int column = Math.min(x, COLS - 1);
		int line = y * COLS;
		switch (c) {
			case 'A' -> y = Math.max(0, y - n);
			case 'B', 'e' -> y = Math.min(ROWS - 1, y + n);
			case 'C', 'a' -> x = Math.min(COLS - 1, column + n);
			case 'D' -> x = Math.max(0, column - n);
			case 'G', '`' -> x = Math.min(COLS, n) - 1;
			case 'd' -> y = Math.min(ROWS, n) - 1;
			case 'H', 'f' -> {
				y = Math.min(ROWS, n) - 1;
				x = Math.min(COLS, Math.max(1, args[1])) - 1;
			}
			case 'J' -> clear(args[0] == 0 ? line + column : 0, args[0] == 1 ? line + column + 1 : CELLS);
			case 'K' -> clear(args[0] == 0 ? line + column : line, args[0] == 1 ? line + column + 1 : line + COLS);
			case 'X' -> clear(line + column, line + Math.min(COLS, column + n));
			case 'P' -> shift(line, column, -Math.min(n, COLS - column));
			case '@' -> shift(line, column, Math.min(n, COLS - column));
			case 'L' -> {
				if (y >= top && y <= bottom) scroll(y, bottom, -n);
			}
			case 'M' -> {
				if (y >= top && y <= bottom) scroll(y, bottom, n);
			}
			case 'S' -> scroll(top, bottom, n);
			case 'T' -> scroll(top, bottom, -n);
			case 'r' -> {
				int last = args[1] == 0 ? ROWS : Math.min(ROWS, args[1]);
				if (n < last) {
					top = n - 1;
					bottom = last - 1;
					x = y = 0;
				}
			}
			case 's' -> saveCursor();
			case 'u' -> restoreCursor();
			case 'm' -> {
				for (int i = 0; i <= count; i++) attribute(args[i]);
			}
			case 'n' -> {
				if (args[0] == 6) reply("\033[" + (y + 1) + ";" + (column + 1) + "R");
			}
			case 'c' -> reply("\033[?6c");
			default -> { }
		}
	}

	private void attribute(int code) {
		if (code == 0) {
			foreground = 7;
			background = 0;
			bold = inverse = false;
		} else if (code == 1) bold = true;
		else if (code == 22) bold = false;
		else if (code == 7) inverse = true;
		else if (code == 27) inverse = false;
		else if (code >= 30 && code <= 37) foreground = code - 30;
		else if (code == 39) foreground = 7;
		else if (code >= 40 && code <= 47) background = code - 40;
		else if (code == 49) background = 0;
		else if (code >= 90 && code <= 97) foreground = code - 82;
		else if (code >= 100 && code <= 107) background = code - 92;
	}

	private void clear(int from, int to) {
		Arrays.fill(cells, from, to, 7 << 8 | background << 12 | ' ');
	}

	/** Moves the rest of the line right by n characters, or left if n is negative. */
	private void shift(int line, int column, int n) {
		int size = COLS - column - Math.abs(n);
		int at = line + column;
		if (n > 0) {
			System.arraycopy(cells, at, cells, at + n, size);
			clear(at, at + n);
		} else {
			System.arraycopy(cells, at - n, cells, at, size);
			clear(at + size, line + COLS);
		}
	}

	private void lineFeed() {
		if (y == bottom) scroll(top, bottom, 1);
		else y = Math.min(ROWS - 1, y + 1);
	}

	/** Moves lines up by n, or down if n is negative. */
	private void scroll(int first, int last, int n) {
		int lines = last - first + 1;
		int by = Math.min(Math.abs(n), lines);
		int kept = (lines - by) * COLS;
		int start = first * COLS;
		if (n > 0) {
			System.arraycopy(cells, start + by * COLS, cells, start, kept);
			clear(start + kept, start + lines * COLS);
		} else {
			System.arraycopy(cells, start, cells, start + by * COLS, kept);
			clear(start, start + by * COLS);
		}
	}

	/** One line of text, for tests. */
	public String line(int row) {
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < COLS; i++) text.append((char) (cells[row * COLS + i] & 255));
		return text.toString().stripTrailing();
	}

	/** Every cell with the cursor drawn in, for {@link #foreground(int)} and {@link #background(int)}. */
	public int[] text() {
		int[] text = cells.clone();
		if (!hidden) {
			int cursor = y * COLS + Math.min(x, COLS - 1);
			int cell = text[cursor];
			text[cursor] = cell & 255 | (cell >>> 12 & 15) << 8 | (cell >>> 8 & 15) << 12;
		}
		return text;
	}

	public static int[] blank() {
		int[] text = new int[CELLS];
		Arrays.fill(text, PLAIN);
		return text;
	}

	public static char character(int cell) {
		return (char) (cell(cell) & 255);
	}

	public static int foreground(int cell) {
		return COLORS[cell >>> 8 & 15];
	}

	public static int background(int cell) {
		return COLORS[cell >>> 12 & 15];
	}

	public void draw(int[] frame) {
		int cursor = hidden ? -1 : y * COLS + Math.min(x, COLS - 1);
		for (int i = 0; i < CELLS; i++) {
			int cell = cells[i];
			int on = COLORS[cell >>> 8 & 15];
			int off = COLORS[cell >>> 12 & 15];
			if (i == cursor) {
				int swap = on;
				on = off;
				off = swap;
			}
			int glyph = FONT[(cell & 255) - ' '];
			int at = i / COLS * 8 * 256 + i % COLS * 4;
			for (int row = 0; row < 8; row++, at += 256) {
				int bits = row < 7 ? glyph >>> (6 - row) * 3 & 7 : 0;
				for (int column = 0; column < 4; column++) {
					frame[at + column] = (bits << 1 >>> 3 - column & 1) != 0 ? on : off;
				}
			}
		}
	}

	/** Cells two to a long, then the cursor and attributes. Half a sequence and held keys are not kept. */
	public static final int STATE_SIZE = CELLS / 2 + 2;

	public void save(long[] to, int at) {
		for (int i = 0; i < CELLS; i += 2) to[at++] = (long) cells[i + 1] << 32 | cells[i];
		to[at++] = x | y << 8 | savedX << 16 | (long) savedY << 24 | (long) top << 32 | (long) bottom << 40;
		to[at] = foreground | background << 4 | (bold ? 256 : 0) | (inverse ? 512 : 0) | (hidden ? 1024 : 0);
	}

	public void restore(long[] from, int at) {
		for (int i = 0; i < CELLS; i += 2) {
			cells[i] = cell((int) from[at]);
			cells[i + 1] = cell((int) (from[at++] >>> 32));
		}
		long cursor = from[at++];
		x = Math.min(COLS, (int) cursor & 255);
		y = (int) (cursor >>> 8) & ROWS - 1;
		savedX = Math.min(COLS, (int) (cursor >>> 16) & 255);
		savedY = (int) (cursor >>> 24) & ROWS - 1;
		top = (int) (cursor >>> 32) & ROWS - 1;
		bottom = Math.max(top, (int) (cursor >>> 40) & ROWS - 1);
		int flags = (int) from[at];
		foreground = flags & 15;
		background = flags >>> 4 & 15;
		bold = (flags & 256) != 0;
		inverse = (flags & 512) != 0;
		hidden = (flags & 1024) != 0;
	}

	private static int cell(int value) {
		int c = value & 255;
		return c >= ' ' && c < 127 ? value & 0xffff : PLAIN;
	}
}
