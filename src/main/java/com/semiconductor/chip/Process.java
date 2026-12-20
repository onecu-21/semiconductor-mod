package com.semiconductor.chip;

/** Manufacturing nodes. Newer ones are smaller and faster but cost more. */
public enum Process {
	NM180("180nm", 10.0, 20_000, 2, 10_000),
	NM90("90nm", 4.0, 45_000, 4, 10_000),
	NM65("65nm", 2.5, 70_000, 6, 10_000),
	NM28("28nm", 1.0, 160_000, 12, 10_000),
	NM7("7nm", 0.25, 400_000, 40, 10_000),
	NM3("3nm", 0.12, 4_000_000, 100, 1_000_000);

	public final String id;
	/** Square micrometres per gate. */
	public final double gateArea;
	/** Clock cycles per tick at a combinational depth of one. */
	public final int speed;
	/** Redstone dust per thousand gates. */
	public final int cost;

	/** The most cycles per tick any chip of this node runs. */
	public final int maxCycles;

	Process(String id, double gateArea, int speed, int cost, int maxCycles) {
		this.maxCycles = maxCycles;
		this.id = id;
		this.gateArea = gateArea;
		this.speed = speed;
		this.cost = cost;
	}

	public static Process of(String id) {
		for (Process p : values()) {
			if (p.id.equals(id)) {
				return p;
			}
		}
		throw new com.semiconductor.sim.SimException("unknown process " + id);
	}
}
