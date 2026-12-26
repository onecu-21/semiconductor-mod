package com.semiconductor.world;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Redstone levels that arrive at cables and lamps over the virtual wires of cases. Server thread only. */
final class WirePower {
	private record Source(BlockPos box, int port) {}

	private static final Map<Level, Map<BlockPos, Map<Source, Integer>>> LEVELS = new WeakHashMap<>();

	private WirePower() {
	}

	static int at(Level level, BlockPos pos) {
		if (level.isClientSide()) return 0;
		var sources = LEVELS.getOrDefault(level, Map.of()).get(pos);
		return sources == null ? 0 : sources.values().stream().mapToInt(Integer::intValue).max().orElse(0);
	}

	static void set(Level level, BlockPos pos, BlockPos box, int port, int power) {
		var targets = LEVELS.computeIfAbsent(level, l -> new HashMap<>());
		if (power > 0) {
			targets.computeIfAbsent(pos.immutable(), p -> new HashMap<>()).put(new Source(box, port), power);
		} else if (targets.containsKey(pos)) {
			targets.get(pos).remove(new Source(box, port));
			if (targets.get(pos).isEmpty()) targets.remove(pos);
		}
	}

	/** Makes the block look at its power again. */
	static void notify(ServerLevel level, BlockPos pos) {
		if (!level.isLoaded(pos)) return;
		BlockState state = level.getBlockState(pos);
		if (state.getBlock() instanceof CableBlock cable) {
			level.scheduleTick(pos, cable, 1);
		} else if (state.getBlock() instanceof RgbLampBlock lamp) {
			lamp.update(state, level, pos);
		}
	}
}
