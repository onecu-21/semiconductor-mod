package com.semiconductor.board;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.semiconductor.chip.ChipSpec;

/** Design rule check: finds what would make a board ambiguous or useless. */
public final class Drc {
	private Drc() {
	}

	/** Groups of pins joined by wires; a pin with a connector but no wire is a group of one. */
	public static List<List<BoardDesign.PinRef>> nets(BoardDesign design) {
		Map<BoardDesign.PinRef, BoardDesign.PinRef> parent = new LinkedHashMap<>();
		for (BoardDesign.Wire wire : design.wires()) {
			if (design.pin(wire.a()).isEmpty() || design.pin(wire.b()).isEmpty()) {
				continue;
			}
			parent.putIfAbsent(wire.a(), wire.a());
			parent.putIfAbsent(wire.b(), wire.b());
			parent.put(root(parent, wire.a()), root(parent, wire.b()));
		}
		for (BoardDesign.Connector connector : design.connectors()) {
			if (design.pin(connector.pin()).isPresent()) {
				parent.putIfAbsent(connector.pin(), connector.pin());
			}
		}
		Map<BoardDesign.PinRef, List<BoardDesign.PinRef>> groups = new LinkedHashMap<>();
		for (BoardDesign.PinRef ref : parent.keySet()) {
			groups.computeIfAbsent(root(parent, ref), k -> new ArrayList<>()).add(ref);
		}
		return List.copyOf(groups.values());
	}

	private static BoardDesign.PinRef root(Map<BoardDesign.PinRef, BoardDesign.PinRef> parent, BoardDesign.PinRef ref) {
		while (!parent.get(ref).equals(ref)) {
			ref = parent.get(ref);
		}
		return ref;
	}

	public static String name(BoardDesign design, BoardDesign.PinRef ref) {
		String chip = design.chip(ref.slot()).map(ChipSpec::name).orElse("?");
		return (ref.slot() + 1) + ":" + chip + "." + design.pin(ref).map(ChipSpec.Pin::name).orElse("?");
	}

	public static List<Problem> check(BoardDesign design) {
		List<Problem> problems = new ArrayList<>();
		// Bits of each input pin that something drives.
		Map<BoardDesign.PinRef, Long> driven = new HashMap<>();
		for (List<BoardDesign.PinRef> net : nets(design)) {
			List<BoardDesign.PinRef> outputs = net.stream().filter(r -> !design.pin(r).orElseThrow().input()).toList();
			if (outputs.size() > 1) {
				problems.add(new Problem("multiple_drivers", name(design, outputs.get(0)) + " + " + name(design, outputs.get(1)), true));
			}
			long widths = net.stream().map(r -> design.pin(r).orElseThrow().width()).distinct().count();
			if (widths > 1) {
				problems.add(new Problem("width_mismatch", name(design, net.get(0)), true));
			}
			if (net.stream().anyMatch(r -> design.pin(r).orElseThrow().clock())) {
				problems.add(new Problem("clock_wired", name(design, net.get(0)), true));
			}
			long bits = outputs.isEmpty() ? 0 : -1L;
			for (BoardDesign.Connector c : design.connectors()) {
				if (!net.contains(c.pin()) || !design.pin(c.pin()).orElseThrow().input()) {
					continue;
				}
				long mask = (c.width() == 64 ? -1L : (1L << c.width()) - 1) << c.bit();
				if ((bits & mask) != 0) {
					problems.add(new Problem("multiple_drivers", name(design, c.pin()), true));
				}
				bits |= mask;
			}
			for (BoardDesign.PinRef ref : net) {
				driven.put(ref, bits);
			}
		}
		for (BoardDesign.Connector c : design.connectors()) {
			ChipSpec.Pin pin = design.pin(c.pin()).orElse(null);
			if (pin == null || c.bit() + c.width() > pin.width() || BoardDesign.isDisplay(c.width()) && pin.input()
					|| BoardDesign.isKeyboard(c.width()) && !pin.input()) {
				problems.add(new Problem("bad_connector", pin == null ? "?" : name(design, c.pin()), true));
			}
		}
		for (BoardDesign.Placed placed : design.chips()) {
			for (int p = 0; p < placed.spec().pins().size(); p++) {
				ChipSpec.Pin pin = placed.spec().pins().get(p);
				BoardDesign.PinRef ref = new BoardDesign.PinRef(placed.slot(), p);
				long all = pin.width() == 64 ? -1L : (1L << pin.width()) - 1;
				if (pin.input() && !pin.clock() && (driven.getOrDefault(ref, 0L) & all) != all) {
					problems.add(new Problem("unconnected_input", name(design, ref), false));
				}
			}
		}
		return problems;
	}
}
