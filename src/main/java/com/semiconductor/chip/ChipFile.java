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
import java.util.stream.IntStream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.semiconductor.sim.Circuit;
import com.semiconductor.sim.Netlist;
import com.semiconductor.sim.Rv32;
import com.semiconductor.sim.SimException;

/**
 * A validated {@code .chip} file. Nothing in it is trusted: the spec is derived
 * from the netlist here, and the netlist must compile.
 */
public record ChipFile(ChipSpec spec, Netlist netlist, Firmware firmware, long dramBytes, byte[] bitcode, long diskBytes, boolean nic) {
	/**
	 * What a processor runs. An RV32IM chip has a program at address 0 and optional data
	 * higher up. Console chips carry a command line. Sv32 gets its RAM from the board.
	 */
	public record Firmware(byte[] program, byte[] data, int dataAddress, long ramBytes, String commandLine, boolean sv32) {
		public boolean console() {
			return commandLine != null;
		}
	}

	public ChipFile(ChipSpec spec, Netlist netlist) {
		this(spec, netlist, null, 0, null, 0, false);
	}

	// Firmware chips have a fixed interface. Never take CPU wiring from an uploaded netlist.
	private static final List<ChipSpec.Pin> CPU_PINS = List.of(
			new ChipSpec.Pin("gpio_in", true, 4, false),
			new ChipSpec.Pin("gpio_out", false, 4, false),
			new ChipSpec.Pin("keys", true, 64, false),
			new ChipSpec.Pin("screen", false, 41, false),
			new ChipSpec.Pin("status", false, 4, false));
	public static final int MAX_BYTES = 1 << 23;
	private static final int MAX_UNPACKED = 32 << 20;

	public static ChipFile read(byte[] data) {
		if (data.length > MAX_BYTES) {
			throw new SimException("the file is larger than 8 MiB");
		}
		String manifest = null;
		String json = null;
		byte[] rom = null;
		byte[] program = null;
		byte[] blob = null;
		byte[] bitcode = null;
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
				} else if (entry.getName().equals("program.bin")) {
					program = bytes;
				} else if (entry.getName().equals("data.bin")) {
					blob = bytes;
				} else if (entry.getName().equals("rom.bin")) {
					rom = bytes;
				} else if (entry.getName().equals("simulate.bc")) {
					if (bitcode != null || bytes.length > 16 << 20) throw new SimException("invalid LLVM entry");
					bitcode = bytes;
				} else if (entry.getName().equals("netlist.json")) {
					json = new String(bytes, StandardCharsets.UTF_8);
				}
			}
		} catch (IOException | IllegalArgumentException e) {
			throw new SimException("not a .chip file");
		}
		if (manifest == null) {
			throw new SimException("not a .chip file");
		}
		try {
			ChipFile chip = read(JsonParser.parseString(manifest).getAsJsonObject(), json, rom, program, blob, hash(data));
			if (bitcode == null) return chip;
			if (chip.firmware != null || chip.dramBytes != 0 || chip.diskBytes != 0 || chip.nic || rom != null)
				throw new SimException("LLVM bitcode requires a Verilog chip");
			return new ChipFile(chip.spec, chip.netlist, null, 0, bitcode, 0, false);
		} catch (SimException e) {
			throw e;
		} catch (RuntimeException | StackOverflowError e) {
			throw new SimException("malformed manifest");
		}
	}

	private static ChipFile read(JsonObject manifest, String json, byte[] rom, byte[] program, byte[] blob, String hash) {
		int format = manifest.get("format").getAsInt();
		if (format != 1 && format != 2) {
			throw new SimException("unsupported .chip format; update the mod or chipc");
		}
		String name = manifest.get("name").getAsString();
		if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) {
			throw new SimException("bad chip name");
		}
		Process process = Process.of(manifest.get("process").getAsString());
		ChipPackage chipPackage = ChipPackage.of(manifest.get("package").getAsString());
		if (format == 2) {
			String top = manifest.get("top").getAsString();
			if (top.equals("dram")) {
				long mib = manifest.get("ram").getAsLong();
				if (mib < 4 || mib > 256 || program != null || blob != null || json != null || rom != null) {
					throw new SimException("DRAM needs 4 to 256 MiB and no firmware");
				}
				var pins = List.of(new ChipSpec.Pin("dram", false, 1, false));
				var net = new Netlist(List.of(new Netlist.Port("dram", false, new int[]{2})), List.of(), java.util.Map.of());
				var chip = packaged(manifest, hash, name, process, chipPackage, pins, net, null, 1024 * mib, process.maxCycles * 10);
				return new ChipFile(chip.spec(), net, null, mib << 20, null, 0, false);
			}
			boolean nic = top.equals("nic");
			if (top.equals("ssd") || nic) {
				long mib = nic ? 0 : manifest.get("size").getAsLong();
				if (!nic && (mib < 16 || mib > 1024) || program != null || blob != null || json != null || rom != null) {
					throw new SimException(nic ? "a network chip has no firmware" : "an SSD needs 16 to 1024 MiB and no firmware");
				}
				// An input, so that it can share the net that the DRAM drives.
				var pins = List.of(new ChipSpec.Pin("bus", true, 1, false));
				var net = new Netlist(List.of(new Netlist.Port("bus", true, new int[]{2})), List.of(), java.util.Map.of());
				var chip = packaged(manifest, hash, name, process, chipPackage, pins, net, null, nic ? 2048 : 128 * mib, process.maxCycles * 10);
				return new ChipFile(chip.spec(), net, null, 0, null, mib << 20, nic);
			}
			boolean sv32 = top.equals("sv32");
			boolean console = top.equals("linux") || sv32;
			if (!console && !top.equals("rv32im") || json != null || rom != null || program == null || program.length < 4
					|| (console ? !sv32 && blob != null : program.length > Rv32.IMAGE_LIMIT)) {
				throw new SimException("invalid processor firmware");
			}
			List<Netlist.Port> ports = new ArrayList<>();
			int next = 2;
			var pins = new ArrayList<>(CPU_PINS);
			if (sv32) pins.add(new ChipSpec.Pin("dram", true, 1, false));
			for (var pin : pins) {
				ports.add(new Netlist.Port(pin.name(), pin.input(), IntStream.range(next, next + pin.width()).toArray()));
				next += pin.width();
			}
			if (next - 2 > chipPackage.pins) throw new SimException(top + " needs " + (next - 2) + " pins");
			long ram = manifest.has("ram") ? manifest.get("ram").getAsLong() : 1;
			if (ram < 1 || ram > Rv32.MAX_ADDRESS_BYTES >> 20) throw new SimException("RV32IM RAM is 1 to 2048 MiB");
			ram <<= 20;
			String commandLine = null;
			if (console) {
				if (!sv32 && (ram > Rv32.MAX_USED_BYTES || program.length > ram / 2)) throw new SimException("Linux needs RAM of twice the kernel, up to 256 MiB");
				commandLine = manifest.get("cmdline").getAsString();
				if (!commandLine.matches("[ -~]{0,512}")) throw new SimException("bad kernel command line");
			}
			long address = 0;
			if (!sv32 && blob != null) {
				address = manifest.get("data_address").getAsLong();
				if ((address & 3) != 0 || address < Rv32.MEMORY_BYTES || address + blob.length > ram) {
					throw new SimException("RV32IM data must lie above the first MiB and inside RAM");
				}
			}
			// Fixed CPU macro plus ROM-equivalent storage, using the normal pricing rules.
			long gates = 16_000 + (program.length + (blob == null ? 0L : blob.length)) / 8;
			// An instruction is cheaper to simulate than a circuit's cycle; the time budget still applies.
			int cycles = process.maxCycles * 10;
			return packaged(manifest, hash, name, process, chipPackage, List.copyOf(pins),
					new Netlist(ports, List.of(), java.util.Map.of()), new Firmware(program, blob, (int) address, sv32 ? 0 : ram, commandLine, sv32), gates, cycles);
		}
		if (json == null || program != null || blob != null) throw new SimException("invalid circuit chip");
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

		int depth = Math.max(1, circuit.depth());
		int cycles = (int) Math.max(1, Math.min(process.maxCycles, (long) process.speed * chipPackage.speed / 100 / depth));
		return packaged(manifest, hash, name, process, chipPackage, pins, netlist, null, CellCosts.gates(netlist), cycles);
	}

	private static ChipFile packaged(JsonObject manifest, String hash, String name, Process process, ChipPackage chipPackage,
			List<ChipSpec.Pin> pins, Netlist netlist, Firmware firmware, long gates, int cycles) {
		int area = (int) Math.min(Integer.MAX_VALUE, Math.round(gates * process.gateArea));
		if (manifest.has("cycles")) {
			cycles = Math.max(1, Math.min(cycles, manifest.get("cycles").getAsInt()));
		}
		int cost = (int) Math.min(Integer.MAX_VALUE, chipPackage.cost + (gates * process.cost + 999) / 1000);
		ChipSpec spec = new ChipSpec(hash, name, process.id, chipPackage.id, pins, firmware == null ? netlist.cells().size() : 1, area, cycles, cost);
		return new ChipFile(spec, netlist, firmware, 0, null, 0, false);
	}

	private static String hash(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}
}
