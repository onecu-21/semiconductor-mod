package com.semiconductor.chip;

import com.semiconductor.sim.Netlist;

/** Gate-equivalent count of each cell, by type and bit width. */
final class CellCosts {
	private CellCosts() {
	}

	static long gates(Netlist netlist) {
		long total = 0;
		for (Netlist.Cell cell : netlist.cells()) {
			total += gates(cell);
		}
		return total;
	}

	private static long gates(Netlist.Cell cell) {
		if (cell.type().equals("$mem_v2")) {
			return cell.number("SIZE", 0) * cell.number("WIDTH", 0);
		}
		if (cell.type().equals("$rom")) {
			return cell.number("SIZE", 0) / 8;
		}
		int[] out = cell.pins().containsKey("Q") ? cell.pin("Q") : cell.pin("Y");
		long w = out.length;
		if (cell.pins().containsKey("A")) {
			w = Math.max(w, Math.min(64, cell.pin("A").length));
		}
		return switch (cell.type()) {
			case "$add", "$sub", "$neg" -> 6 * w;
			case "$mul" -> 6 * w * w;
			case "$div", "$mod", "$divfloor", "$modfloor" -> 12 * w * w;
			case "$eq", "$ne", "$eqx", "$nex" -> 3 * w;
			case "$lt", "$le", "$gt", "$ge" -> 4 * w;
			case "$shl", "$shr", "$sshl", "$sshr", "$shift", "$shiftx" -> 18 * w;
			case "$mux" -> 3 * w;
			case "$pmux" -> 3 * w * cell.pin("S").length;
			case "$bmux" -> 3L * cell.pin("A").length;
			case "$dff", "$dffe", "$adff", "$adffe", "$sdff", "$sdffe", "$sdffce" -> 6 * w;
			default -> w;
		};
	}
}
