package com.semiconductor.board;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.semiconductor.chip.ChipSpec;

/**
 * Chips in slots, wires between their pins and one connector per block face.
 * A wire only says that two pins are the same net.
 */
public record BoardDesign(List<Placed> chips, List<Wire> wires, List<Connector> connectors) {
	public static final int SLOTS = 8;
	public static final int SIDES = 6;
	public static final int MAX_WIRES = 256;
	public static final BoardDesign EMPTY = new BoardDesign(List.of(), List.of(), List.of());

	/** {@code {we, y[4:0], x[4:0], rgb[23:0]}} */
	public static final int DISPLAY_WIDTH = 35;
	/** Like {@link #DISPLAY_WIDTH} with 8-bit coordinates, for panels up to 256 pixels. */
	public static final int WIDE_DISPLAY_WIDTH = 41;

	/** An input this wide reads a keyboard: {down, character} of the latest key. */
	public static final int KEY_WIDTH = 9;
	/** An input this wide reads a keyboard: one bit for every key. */
	public static final int KEYS_WIDTH = 64;

	public static boolean isKeyboard(int width) {
		return width == KEY_WIDTH || width == KEYS_WIDTH;
	}

	public static boolean isDisplay(int width) {
		return width == DISPLAY_WIDTH || width == WIDE_DISPLAY_WIDTH;
	}

	public record Placed(int slot, ChipSpec spec) {
		public static final Codec<Placed> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.intRange(0, SLOTS - 1).fieldOf("slot").forGetter(Placed::slot),
				ChipSpec.CODEC.fieldOf("spec").forGetter(Placed::spec)
		).apply(i, Placed::new));
	}

	public record PinRef(int slot, int pin) {
		public static final Codec<PinRef> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.INT.fieldOf("slot").forGetter(PinRef::slot),
				Codec.INT.fieldOf("pin").forGetter(PinRef::pin)
		).apply(i, PinRef::new));
	}

	public record Wire(PinRef a, PinRef b) {
		public static final Codec<Wire> CODEC = RecordCodecBuilder.create(i -> i.group(
				PinRef.CODEC.fieldOf("a").forGetter(Wire::a),
				PinRef.CODEC.fieldOf("b").forGetter(Wire::b)
		).apply(i, Wire::new));
	}

	/**
	 * Joins a block face to {@code width} bits of a pin starting at {@code bit}.
	 * One bit is plain on/off redstone, four bits are the signal strength and
	 * {@link #DISPLAY_WIDTH} bits drive a display block next to the face.
	 */
	public record Connector(int side, PinRef pin, int bit, int width) {
		public static final Codec<Connector> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.intRange(0, SIDES - 1).fieldOf("side").forGetter(Connector::side),
				PinRef.CODEC.fieldOf("pin").forGetter(Connector::pin),
				Codec.intRange(0, 63).fieldOf("bit").forGetter(Connector::bit),
				Codec.intRange(1, KEYS_WIDTH).fieldOf("width").forGetter(Connector::width)
		).apply(i, Connector::new));
	}

	public static final Codec<BoardDesign> CODEC = RecordCodecBuilder.create(i -> i.group(
			Placed.CODEC.listOf(0, SLOTS).fieldOf("chips").forGetter(BoardDesign::chips),
			Wire.CODEC.listOf(0, MAX_WIRES).fieldOf("wires").forGetter(BoardDesign::wires),
			Connector.CODEC.listOf(0, SIDES).fieldOf("connectors").forGetter(BoardDesign::connectors)
	).apply(i, BoardDesign::new));

	public Optional<ChipSpec> chip(int slot) {
		return chips.stream().filter(c -> c.slot() == slot).map(Placed::spec).findFirst();
	}

	/** The pin a reference points at, if it exists. */
	public Optional<ChipSpec.Pin> pin(PinRef ref) {
		return chip(ref.slot()).filter(s -> ref.pin() >= 0 && ref.pin() < s.pins().size()).map(s -> s.pins().get(ref.pin()));
	}

	public Optional<Connector> connector(int side) {
		return connectors.stream().filter(c -> c.side() == side).findFirst();
	}

	public BoardDesign withChip(int slot, ChipSpec spec) {
		List<Placed> list = new ArrayList<>(chips);
		list.removeIf(c -> c.slot() == slot);
		list.add(new Placed(slot, spec));
		return new BoardDesign(List.copyOf(list), wires, connectors);
	}

	/** Removes a chip together with its wires and connectors. */
	public BoardDesign withoutChip(int slot) {
		return new BoardDesign(
				chips.stream().filter(c -> c.slot() != slot).toList(),
				wires.stream().filter(w -> w.a().slot() != slot && w.b().slot() != slot).toList(),
				connectors.stream().filter(c -> c.pin().slot() != slot).toList());
	}

	/** Adds a wire; the same wire again is ignored. */
	public BoardDesign withWire(PinRef a, PinRef b) {
		boolean known = wires.stream().anyMatch(w -> w.a().equals(a) && w.b().equals(b) || w.a().equals(b) && w.b().equals(a));
		if (known || a.equals(b) || wires.size() >= MAX_WIRES || pin(a).isEmpty() || pin(b).isEmpty()) {
			return this;
		}
		List<Wire> list = new ArrayList<>(wires);
		list.add(new Wire(a, b));
		return new BoardDesign(chips, List.copyOf(list), connectors);
	}

	/** Removes every wire and connector that touches the pin. */
	public BoardDesign withoutPin(PinRef ref) {
		return new BoardDesign(chips,
				wires.stream().filter(w -> !w.a().equals(ref) && !w.b().equals(ref)).toList(),
				connectors.stream().filter(c -> !c.pin().equals(ref)).toList());
	}

	/** Sets or, with a null connector, clears the connector of a face. */
	public BoardDesign withConnector(int side, Connector connector) {
		List<Connector> list = new ArrayList<>(connectors);
		list.removeIf(c -> c.side() == side);
		if (connector != null && pin(connector.pin()).isPresent()) {
			list.add(connector);
		}
		return new BoardDesign(chips, wires, List.copyOf(list));
	}
}
