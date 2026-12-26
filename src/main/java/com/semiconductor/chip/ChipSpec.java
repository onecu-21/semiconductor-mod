package com.semiconductor.chip;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * What a chip item carries. The netlist itself stays on the server, stored
 * under {@code hash}. An SSD also has an id in {@code disk}, which names its contents,
 * and a network chip one that its address belongs to.
 */
public record ChipSpec(String hash, String name, String process, String chipPackage, List<Pin> pins,
		int cells, int area, int cyclesPerTick, int cost, String disk) {

	public ChipSpec(String hash, String name, String process, String chipPackage, List<Pin> pins,
			int cells, int area, int cyclesPerTick, int cost) {
		this(hash, name, process, chipPackage, pins, cells, area, cyclesPerTick, cost, "");
	}

	public ChipSpec withDisk(String id) {
		return new ChipSpec(hash, name, process, chipPackage, pins, cells, area, cyclesPerTick, cost, id);
	}

	public record Pin(String name, boolean input, int width, boolean clock) {
		public static final Codec<Pin> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.STRING.fieldOf("name").forGetter(Pin::name),
				Codec.BOOL.fieldOf("input").forGetter(Pin::input),
				Codec.intRange(1, 64).fieldOf("width").forGetter(Pin::width),
				Codec.BOOL.fieldOf("clock").forGetter(Pin::clock)
		).apply(i, Pin::new));
	}

	public static final Codec<ChipSpec> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.STRING.fieldOf("hash").forGetter(ChipSpec::hash),
			Codec.STRING.fieldOf("name").forGetter(ChipSpec::name),
			Codec.STRING.fieldOf("process").forGetter(ChipSpec::process),
			Codec.STRING.fieldOf("package").forGetter(ChipSpec::chipPackage),
			Pin.CODEC.listOf().fieldOf("pins").forGetter(ChipSpec::pins),
			Codec.INT.fieldOf("cells").forGetter(ChipSpec::cells),
			Codec.INT.fieldOf("area").forGetter(ChipSpec::area),
			Codec.INT.fieldOf("cycles_per_tick").forGetter(ChipSpec::cyclesPerTick),
			Codec.INT.fieldOf("cost").forGetter(ChipSpec::cost),
			Codec.STRING.optionalFieldOf("disk", "").forGetter(ChipSpec::disk)
	).apply(i, ChipSpec::new));
}
