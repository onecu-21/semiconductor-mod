package com.semiconductor.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Finds the runs of LAN cable. A router joins the cables plugged into it. */
public final class Lan {
	/** Ticks between looks at the cables. Every computer looks in the same tick, so each run is followed once. */
	static final int PERIOD = 10;
	private static final int MAX_LENGTH = 4096;

	private record Run(String name, boolean router) {}

	private static final class Runs {
		private long time = Long.MIN_VALUE;
		private final Map<BlockPos, Run> cables = new HashMap<>();
	}

	private static final Map<ServerLevel, Runs> LEVELS = new WeakHashMap<>();

	private Lan() {
	}

	/** The runs of cable plugged into the block here, and whether each has a router. */
	public static Map<String, Boolean> at(ServerLevel level, BlockPos pos) {
		Runs runs = LEVELS.computeIfAbsent(level, l -> new Runs());
		if (runs.time != level.getGameTime()) {
			runs.time = level.getGameTime();
			runs.cables.clear();
		}
		var found = new HashMap<String, Boolean>();
		BlockState state = level.getBlockState(pos);
		for (Direction direction : Direction.values()) {
			BlockPos cable = pos.relative(direction);
			if (isCable(level, cable) && LanCableBlock.joins(state, direction.getOpposite())) {
				Run run = runs.cables.get(cable);
				if (run == null) run = follow(level, cable, runs.cables);
				found.put(run.name, run.router);
			}
		}
		return found;
	}

	private static boolean isCable(ServerLevel level, BlockPos pos) {
		return level.isLoaded(pos) && level.getBlockState(pos).getBlock() instanceof LanCableBlock;
	}

	private static Run follow(ServerLevel level, BlockPos start, Map<BlockPos, Run> known) {
		List<BlockPos> cables = new ArrayList<>();
		ArrayDeque<BlockPos> open = new ArrayDeque<>();
		var seen = new java.util.HashSet<BlockPos>();
		open.add(start);
		seen.add(start);
		boolean router = false;
		// The same name each time, whichever end is looked at first.
		long name = Long.MAX_VALUE;
		while (!open.isEmpty()) {
			BlockPos pos = open.remove();
			boolean cable = level.getBlockState(pos).getBlock() instanceof LanCableBlock;
			if (cable) cables.add(pos);
			else router = true;
			name = Math.min(name, pos.asLong());
			for (Direction direction : Direction.values()) {
				BlockPos next = pos.relative(direction);
				if (!level.isLoaded(next)) continue;
				Block block = level.getBlockState(next).getBlock();
				// Two routers side by side have no cable between them.
				boolean joined = block instanceof LanCableBlock && !known.containsKey(next) || cable && block instanceof RouterBlock;
				if (joined && seen.size() < MAX_LENGTH && seen.add(next)) open.add(next);
			}
		}
		Run run = new Run(level.dimension().identifier() + " " + name, router);
		cables.forEach(pos -> known.put(pos, run));
		return run;
	}
}
