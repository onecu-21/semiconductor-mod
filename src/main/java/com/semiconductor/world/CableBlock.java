package com.semiconductor.world;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.redstone.Orientation;

/**
 * A cable carries the strongest signal fed into it to everything it touches,
 * however far, and carries pictures from a workbench to displays. Redstone dust
 * only receives from it: reading dust that the cable itself powers would latch.
 */
public class CableBlock extends PipeBlock {
	public static final IntegerProperty POWER = BlockStateProperties.POWER;
	private static final int MAX_LENGTH = 512;

	public CableBlock(Properties properties) {
		super(4.0f, properties);
		BlockState state = defaultBlockState().setValue(POWER, 0);
		for (Direction direction : Direction.values()) {
			state = state.setValue(PROPERTY_BY_DIRECTION.get(direction), false);
		}
		registerDefaultState(state);
	}

	/** The cables joined to the one at the given position, itself included. */
	public static Set<BlockPos> network(Level level, BlockPos start) {
		Set<BlockPos> found = new LinkedHashSet<>();
		ArrayDeque<BlockPos> open = new ArrayDeque<>();
		found.add(start);
		open.add(start);
		while (!open.isEmpty()) {
			BlockPos pos = open.remove();
			for (Direction direction : Direction.values()) {
				BlockPos next = pos.relative(direction);
				if (found.size() < MAX_LENGTH && level.isLoaded(next) && level.getBlockState(next).getBlock() instanceof CableBlock
						&& found.add(next)) {
					open.add(next);
				}
			}
		}
		return found;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(POWER);
		PROPERTY_BY_DIRECTION.values().forEach(builder::add);
	}

	private static boolean joins(BlockState neighbor) {
		Block block = neighbor.getBlock();
		return block instanceof CableBlock || block instanceof DisplayBlock || block instanceof RgbLampBlock || block instanceof KeyboardBlock || neighbor.isSignalSource();
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockState state = defaultBlockState();
		for (Direction direction : Direction.values()) {
			BlockState neighbor = context.getLevel().getBlockState(context.getClickedPos().relative(direction));
			state = state.setValue(PROPERTY_BY_DIRECTION.get(direction), joins(neighbor));
		}
		return state;
	}

	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction direction,
			BlockPos neighborPos, BlockState neighbor, RandomSource random) {
		return state.setValue(PROPERTY_BY_DIRECTION.get(direction), joins(neighbor));
	}

	@Override
	protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
		level.scheduleTick(pos, this, 1);
	}

	@Override
	protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, Orientation orientation, boolean moving) {
		level.scheduleTick(pos, this, 1);
	}

	@Override
	protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
		Set<BlockPos> network = network(level, pos);
		int power = 0;
		for (BlockPos cable : network) {
			power = Math.max(power, WirePower.at(level, cable));
			for (Direction direction : Direction.values()) {
				BlockPos source = cable.relative(direction);
				BlockState neighbor = level.getBlockState(source);
				if (neighbor.isSignalSource() && !(neighbor.getBlock() instanceof CableBlock) && !neighbor.is(Blocks.REDSTONE_WIRE)) {
					power = Math.max(power, neighbor.getSignal(level, source, direction));
				}
			}
		}
		for (BlockPos cable : network) {
			BlockState current = level.getBlockState(cable);
			if (current.getValue(POWER) != power) {
				level.setBlock(cable, current.setValue(POWER, power), Block.UPDATE_CLIENTS);
				level.updateNeighborsAt(cable, this, null);
			}
		}
	}

	@Override
	protected boolean isSignalSource(BlockState state) {
		return true;
	}

	@Override
	protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
		return state.getValue(POWER);
	}
}
