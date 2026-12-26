package com.semiconductor.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** Joins the network chips of the computers it touches. It carries no redstone. */
public class LanCableBlock extends PipeBlock {
	public LanCableBlock(Properties properties) {
		super(3.0f, properties);
		BlockState state = defaultBlockState();
		for (Direction direction : Direction.values()) {
			state = state.setValue(PROPERTY_BY_DIRECTION.get(direction), false);
		}
		registerDefaultState(state);
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		PROPERTY_BY_DIRECTION.values().forEach(builder::add);
	}

	/** Whether a cable plugs into the block in that direction. The front of a case has no socket. */
	static boolean joins(BlockState neighbor, Direction direction) {
		Block block = neighbor.getBlock();
		return block instanceof LanCableBlock || block instanceof RouterBlock
				|| block instanceof WorkbenchBlock && !(block instanceof CaseBlock && neighbor.getValue(CaseBlock.FACING) == direction.getOpposite());
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockState state = defaultBlockState();
		for (Direction direction : Direction.values()) {
			BlockState neighbor = context.getLevel().getBlockState(context.getClickedPos().relative(direction));
			state = state.setValue(PROPERTY_BY_DIRECTION.get(direction), joins(neighbor, direction));
		}
		return state;
	}

	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction direction,
			BlockPos neighborPos, BlockState neighbor, RandomSource random) {
		return state.setValue(PROPERTY_BY_DIRECTION.get(direction), joins(neighbor, direction));
	}
}
