package com.semiconductor.chip;

/** Manufacturing nodes. Newer ones are smaller and faster but cost more. */
public enum Process {
	NM180("180nm", 10.0, 20_000, 2),
	NM90("90nm", 4.0, 45_000, 4),
	NM65("65nm", 2.5, 70_000, 6),
	NM28("28nm", 1.0, 160_000, 12),
	NM7("7nm", 0.25, 400_000, 40);

	public final String id;
	/** Square micrometres per gate. */
	public final double gateArea;
	/** Clock cycles per tick at a combinational depth of one. */
	public final int speed;
	/** Redstone dust per thousand gates. */
	public final int cost;

	Process(String id, double gateArea, int speed, int cost) {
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
