package com.semiconductor.chip;

public enum ChipPackage {
	DIP8("DIP8", 8, 1, 70),
	DIP40("DIP40", 40, 2, 80),
	QFP64("QFP64", 64, 6, 90),
	QFP144("QFP144", 144, 12, 95),
	BGA256("BGA256", 256, 32, 100);

	public final String id;
	public final int pins;
	/** Redstone dust. */
	public final int cost;
	/** Share of the process speed that survives the package, in percent. */
	public final int speed;

	ChipPackage(String id, int pins, int cost, int speed) {
		this.id = id;
		this.pins = pins;
		this.cost = cost;
		this.speed = speed;
	}

	public static ChipPackage of(String id) {
		for (ChipPackage p : values()) {
			if (p.id.equals(id)) {
				return p;
			}
		}
		throw new com.semiconductor.sim.SimException("unknown package " + id);
	}
}
