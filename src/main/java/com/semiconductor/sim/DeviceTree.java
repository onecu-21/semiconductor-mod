package com.semiconductor.sim;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Describes the {@link Rv32#linux} machine to the kernel, as a flattened device tree. */
final class DeviceTree {
	private final ByteArrayOutputStream structure = new ByteArrayOutputStream();
	private final DataOutputStream out = new DataOutputStream(structure);
	private final ByteArrayOutputStream strings = new ByteArrayOutputStream();
	private final Map<String, Integer> names = new LinkedHashMap<>();

	private DeviceTree() {
	}

	static byte[] build(long ramBytes, String commandLine, boolean sv32, int initrd, int length, boolean disk, boolean nic) {
		try {
			return new DeviceTree().machine(ramBytes, commandLine, sv32, initrd, length, disk, nic);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private byte[] machine(long ramBytes, String commandLine, boolean sv32, int initrd, int length, boolean disk, boolean nic) throws IOException {
		begin("");
		cells("#address-cells", 1);
		cells("#size-cells", 1);
		text("compatible", "semiconductor,rv32");
		text("model", "Semiconductor RV32IMA");
		begin("chosen");
		text("bootargs", commandLine);
		if (length > 0) {
			cells("linux,initrd-start", initrd);
			cells("linux,initrd-end", initrd + length);
		}
		text("stdout-path", "/soc/serial@10000000");
		end();
		begin("memory@80000000");
		text("device_type", "memory");
		cells("reg", Rv32.LINUX_BASE, (int) ramBytes);
		end();
		begin("cpus");
		cells("#address-cells", 1);
		cells("#size-cells", 0);
		cells("timebase-frequency", 1_000_000);
		begin("cpu@0");
		text("device_type", "cpu");
		cells("reg", 0);
		text("status", "okay");
		text("compatible", "riscv");
		text("riscv,isa", "rv32ima_zicsr_zifencei");
		text("mmu-type", sv32 ? "riscv,sv32" : "riscv,none");
		begin("interrupt-controller");
		cells("#interrupt-cells", 1);
		property("interrupt-controller", new byte[0]);
		text("compatible", "riscv,cpu-intc");
		cells("phandle", 1);
		end();
		end();
		end();
		begin("soc");
		cells("#address-cells", 1);
		cells("#size-cells", 1);
		text("compatible", "simple-bus");
		property("ranges", new byte[0]);
		begin("serial@10000000");
		text("compatible", "ns16550a");
		cells("reg", 0x10000000, 0x100);
		cells("clock-frequency", 1_843_200);
		end();
		if (disk || nic) {
			begin("interrupt-controller@11200000");
			text("compatible", "sifive,plic-1.0.0");
			cells("reg", Devices.PLIC, Devices.PLIC_BYTES);
			cells("#address-cells", 0);
			cells("#interrupt-cells", 1);
			property("interrupt-controller", new byte[0]);
			// The supervisor's external interrupt.
			cells("interrupts-extended", 1, 9);
			cells("riscv,ndev", 2);
			cells("phandle", 3);
			end();
		}
		for (int i = 0; i < 2; i++) {
			if (!(i == 0 ? disk : nic)) continue;
			int address = i == 0 ? Devices.DISK : Devices.NET;
			begin("virtio@" + Integer.toHexString(address));
			text("compatible", "virtio,mmio");
			cells("reg", address, 0x1000);
			cells("interrupt-parent", 3);
			cells("interrupts", i + 1);
			end();
		}
		begin("clint@11000000");
		text("compatible", "sifive,clint0", "riscv,clint0");
		cells("reg", 0x11000000, 0x10000);
		cells("interrupts-extended", 1, 3, 1, 7);
		end();
		begin("syscon@11100000");
		text("compatible", "syscon");
		cells("reg", 0x11100000, 0x1000);
		cells("phandle", 2);
		end();
		for (String action : new String[] {"poweroff", "reboot"}) {
			begin(action);
			text("compatible", "syscon-" + action);
			cells("regmap", 2);
			cells("offset", 0);
			cells("value", action.equals("reboot") ? Rv32.REBOOT : Rv32.POWER_OFF);
			end();
		}
		end();
		end();
		out.writeInt(9);

		// Header, an empty reservation map, the structure and the strings.
		var file = new ByteArrayOutputStream();
		var header = new DataOutputStream(file);
		int size = structure.size();
		for (int word : new int[] {0xd00dfeed, 56 + size + strings.size(), 56, 56 + size, 40, 17, 16, 0, strings.size(), size}) {
			header.writeInt(word);
		}
		header.write(new byte[16]);
		structure.writeTo(header);
		strings.writeTo(header);
		return file.toByteArray();
	}

	private void begin(String name) throws IOException {
		out.writeInt(1);
		padded((name + "\0").getBytes(StandardCharsets.US_ASCII));
	}

	private void end() throws IOException {
		out.writeInt(2);
	}

	private void text(String name, String... values) throws IOException {
		property(name, (String.join("\0", values) + "\0").getBytes(StandardCharsets.US_ASCII));
	}

	private void cells(String name, int... values) throws IOException {
		var bytes = java.nio.ByteBuffer.allocate(values.length * 4);
		bytes.asIntBuffer().put(values);
		property(name, bytes.array());
	}

	private void property(String name, byte[] value) throws IOException {
		Integer at = names.get(name);
		if (at == null) {
			at = strings.size();
			names.put(name, at);
			strings.writeBytes((name + "\0").getBytes(StandardCharsets.US_ASCII));
		}
		out.writeInt(3);
		out.writeInt(value.length);
		out.writeInt(at);
		padded(value);
	}

	private void padded(byte[] bytes) throws IOException {
		out.write(bytes);
		out.write(new byte[-bytes.length & 3]);
	}
}
