package com.semiconductor.world;

/** The keys a keyboard reports, each with its bit in the 64-bit pin. */
public final class Keys {
	public static final int A = 0;
	public static final int DIGIT_0 = 26;
	public static final int SPACE = 36;
	public static final int ENTER = 37;
	public static final int BACKSPACE = 38;
	public static final int UP = 39;
	public static final int DOWN = 40;
	public static final int LEFT = 41;
	public static final int RIGHT = 42;
	public static final int SHIFT = 43;
	public static final int CONTROL = 44;
	public static final int TAB = 45;
	public static final int COMMA = 46;
	public static final int PERIOD = 47;
	public static final int MINUS = 48;
	public static final int SLASH = 49;
	public static final int SEMICOLON = 50;
	public static final int EQUALS = 51;
	public static final int APOSTROPHE = 52;
	public static final int LEFT_BRACKET = 53;
	public static final int RIGHT_BRACKET = 54;
	public static final int BACKSLASH = 55;
	public static final int GRAVE = 56;
	public static final int COUNT = 57;

	private static final int[] CODES = {32, 13, 8, 0x80, 0x81, 0x82, 0x83, 0, 0, 9, ',', '.', '-', '/', ';', '=', '\'', '[', ']', '\\', '`'};

	private Keys() {
	}

	/** The character a key stands for, or 0; arrows are 0x80 to 0x83. */
	public static int character(int key, boolean shift) {
		if (key < 0 || key >= COUNT) {
			return 0;
		}
		if (key < DIGIT_0) {
			return (shift ? 'A' : 'a') + key;
		}
		return key < SPACE ? '0' + key - DIGIT_0 : CODES[key - SPACE];
	}
}
