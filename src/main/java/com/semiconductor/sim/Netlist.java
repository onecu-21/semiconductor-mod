package com.semiconductor.sim;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * One flat module in Yosys {@code write_json} form. A bit is a net number;
 * {@link #ZERO} and {@link #ONE} are the constants (Yosys numbers nets from 2).
 */
public record Netlist(List<Port> ports, List<Cell> cells, Map<Integer, Integer> init) {
	public static final int ZERO = 0;
	public static final int ONE = 1;
	public static final int MAX_CELLS = 20_000;
	public static final int MAX_BITS = 1 << 20;

	public record Port(String name, boolean input, int[] bits) {
	}

	public record Cell(String name, String type, Map<String, int[]> pins, Map<String, String> params, byte[] data) {
		public Cell(String name, String type, Map<String, int[]> pins, Map<String, String> params) {
			this(name, type, pins, params, null);
		}

		public int[] pin(String key) {
			int[] bits = pins.get(key);
			if (bits == null) {
				throw new SimException("cell " + name + " (" + type + ") has no pin " + key);
			}
			return bits;
		}

		/** Numeric parameter; Yosys writes them as strings of bits, most significant first. */
		public long number(String key, long fallback) {
			String value = params.get(key);
			if (value == null) {
				return fallback;
			}
			return Long.parseUnsignedLong(value.substring(Math.max(0, value.length() - 64)).replace('x', '0').replace('z', '0'), 2);
		}

		public boolean flag(String key) {
			return number(key, 0) != 0;
		}
	}

	/** This netlist with the contents of its ROM cell filled in. */
	public Netlist withRom(byte[] rom) {
		boolean found = false;
		List<Cell> filled = new ArrayList<>(cells.size());
		for (Cell cell : cells) {
			if (cell.type().equals("$rom")) {
				if (found || rom == null || cell.number("SIZE", 0) != rom.length) {
					throw new SimException("the ROM contents do not match the chip");
				}
				found = true;
				cell = new Cell(cell.name(), cell.type(), cell.pins(), cell.params(), rom);
			}
			filled.add(cell);
		}
		if (rom != null && !found) {
			throw new SimException("the ROM contents do not match the chip");
		}
		return new Netlist(ports, filled, init);
	}

	public Port port(String name) {
		for (Port port : ports) {
			if (port.name().equals(name)) {
				return port;
			}
		}
		throw new SimException("no port " + name);
	}

	public static Netlist parse(String json, String top) {
		try {
			JsonObject module = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("modules").getAsJsonObject(top);
			if (module == null) {
				throw new SimException("netlist has no module " + top);
			}
			Parser parser = new Parser();
			List<Port> ports = new ArrayList<>();
			for (var entry : module.getAsJsonObject("ports").entrySet()) {
				JsonObject port = entry.getValue().getAsJsonObject();
				String direction = port.get("direction").getAsString();
				if (!direction.equals("input") && !direction.equals("output")) {
					throw new SimException("inout ports are not supported");
				}
				ports.add(new Port(entry.getKey(), direction.equals("input"), parser.bits(port.get("bits"))));
			}
			List<Cell> cells = new ArrayList<>();
			for (var entry : module.getAsJsonObject("cells").entrySet()) {
				JsonObject cell = entry.getValue().getAsJsonObject();
				String type = cell.get("type").getAsString();
				if (type.equals("$scopeinfo")) {
					continue;
				}
				Map<String, int[]> pins = new HashMap<>();
				for (var pin : cell.getAsJsonObject("connections").entrySet()) {
					pins.put(pin.getKey(), parser.bits(pin.getValue()));
				}
				Map<String, String> params = new HashMap<>();
				if (cell.has("parameters")) {
					for (var param : cell.getAsJsonObject("parameters").entrySet()) {
						var value = param.getValue().getAsJsonPrimitive();
						params.put(param.getKey(), value.isNumber() ? Long.toBinaryString(value.getAsLong()) : value.getAsString());
					}
				}
				cells.add(new Cell(entry.getKey(), type, pins, params));
				if (cells.size() > MAX_CELLS) {
					throw new SimException("too many cells (limit " + MAX_CELLS + ")");
				}
			}
			Map<Integer, Integer> init = new HashMap<>();
			if (module.has("netnames")) {
				for (var entry : module.getAsJsonObject("netnames").entrySet()) {
					JsonObject net = entry.getValue().getAsJsonObject();
					JsonObject attributes = net.getAsJsonObject("attributes");
					if (attributes == null || !attributes.has("init")) {
						continue;
					}
					String value = attributes.get("init").getAsString();
					int[] bits = parser.bits(net.get("bits"));
					for (int i = 0; i < bits.length && i < value.length(); i++) {
						char c = value.charAt(value.length() - 1 - i);
						if (bits[i] > ONE && (c == '0' || c == '1')) {
							init.put(bits[i], c - '0');
						}
					}
				}
			}
			return new Netlist(ports, cells, init);
		} catch (SimException e) {
			throw e;
		} catch (RuntimeException | StackOverflowError e) {
			throw new SimException("malformed netlist");
		}
	}

	private static final class Parser {
		private int total;

		int[] bits(JsonElement element) {
			var array = element.getAsJsonArray();
			total += array.size();
			if (total > MAX_BITS) {
				throw new SimException("netlist is too large");
			}
			int[] bits = new int[array.size()];
			for (int i = 0; i < bits.length; i++) {
				var value = array.get(i).getAsJsonPrimitive();
				if (value.isNumber()) {
					bits[i] = value.getAsInt();
					if (bits[i] < 2 || bits[i] >= MAX_BITS) {
						throw new SimException("bad net number");
					}
				} else {
					bits[i] = value.getAsString().equals("1") ? ONE : ZERO;
				}
			}
			return bits;
		}
	}
}
