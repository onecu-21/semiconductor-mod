package com.semiconductor.chip;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipInputStream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;
import com.semiconductor.sim.SimException;

/**
 * A validated {@code .chip} file. Nothing in it is trusted: the spec is derived
 * from the netlist here, and the netlist must compile.
 */
public record ChipFile(ChipSpec spec, Netlist netlist) {
	public static final int MAX_BYTES = 1 << 23;
	private static final int MAX_UNPACKED = 32 << 20;

	public static ChipFile read(byte[] data) {
		if (data.length > MAX_BYTES) {
			throw new SimException("the file is larger than 8 MiB");
		}
		String manifest = null;
		String json = null;
		byte[] rom = null;
		int budget = MAX_UNPACKED;
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				byte[] bytes = zip.readNBytes(budget + 1);
				budget -= bytes.length;
				if (budget < 0) {
					throw new SimException("the unpacked file is too large");
				}
				if (entry.getName().equals("manifest.json")) {
					manifest = new String(bytes, StandardCharsets.UTF_8);
				} else if (entry.getName().equals("rom.bin")) {
					rom = bytes;
				} else if (entry.getName().equals("netlist.json")) {
					json = new String(bytes, StandardCharsets.UTF_8);
				}
			}
		} catch (IOException | IllegalArgumentException e) {
			throw new SimException("not a .chip file");
		}
		if (manifest == null || json == null) {
			throw new SimException("not a .chip file");
		}
		try {
			return read(JsonParser.parseString(manifest).getAsJsonObject(), json, rom, hash(data));
		} catch (SimException e) {
			throw e;
		} catch (RuntimeException | StackOverflowError e) {
			throw new SimException("malformed manifest");
		}
	}

	private static ChipFile read(JsonObject manifest, String json, byte[] rom, String hash) {
		if (manifest.get("format").getAsInt() != 1) {
			throw new SimException("unsupported .chip format; update the mod or chipc");
		}
		String name = manifest.get("name").getAsString();
		if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) {
			throw new SimException("bad chip name");
		}
		Process process = Process.of(manifest.get("process").getAsString());
		ChipPackage chipPackage = ChipPackage.of(manifest.get("package").getAsString());
		Netlist netlist = Netlist.parse(json, manifest.get("top").getAsString()).withRom(rom);
		String clock = manifest.has("clock") && !manifest.get("clock").isJsonNull() ? manifest.get("clock").getAsString() : "";

		List<ChipSpec.Pin> pins = new ArrayList<>();
		int used = 0;
		for (Netlist.Port port : netlist.ports()) {
			int width = port.bits().length;
			if (width < 1 || width > 64 || port.name().length() > 64) {
				throw new SimException("port widths must be 1 to 64 bits");
			}
			used += width;
			boolean isClock = port.name().equals(clock);
			if (isClock && (!port.input() || width != 1)) {
				throw new SimException("the clock must be a 1-bit input");
			}
			pins.add(new ChipSpec.Pin(port.name(), port.input(), width, isClock));
		}
		if (used > chipPackage.pins) {
			throw new SimException(chipPackage.id + " has only " + chipPackage.pins + " pins");
		}
		if (!clock.isEmpty() && pins.stream().noneMatch(ChipSpec.Pin::clock)) {
			throw new SimException("the clock is not a port");
		}
		int[] clockNets = clock.isEmpty() ? new int[0] : netlist.port(clock).bits();
		Circuit circuit = Circuit.compile(netlist, clockNets);

		long gates = CellCosts.gates(netlist);
		int depth = Math.max(1, circuit.depth());
		int area = (int) Math.min(Integer.MAX_VALUE, Math.round(gates * process.gateArea));
		int cycles = (int) Math.max(1, Math.min(process.maxCycles, (long) process.speed * chipPackage.speed / 100 / depth));
		if (manifest.has("cycles")) {
			cycles = Math.max(1, Math.min(cycles, manifest.get("cycles").getAsInt()));
		}
		int cost = (int) Math.min(Integer.MAX_VALUE, chipPackage.cost + (gates * process.cost + 999) / 1000);
		ChipSpec spec = new ChipSpec(hash, name, process.id, chipPackage.id, pins, netlist.cells().size(), area, cycles, cost);
		return new ChipFile(spec, netlist);
	}

	private static String hash(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}
}
