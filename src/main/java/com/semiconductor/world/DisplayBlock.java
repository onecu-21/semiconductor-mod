package com.semiconductor.world;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/** A screen that a chip on an adjacent workbench draws on. */
public class DisplayBlock extends Block implements EntityBlock {
	public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;

	/** The first corner each player picked. */
	private static final Map<UUID, GlobalPos> CORNERS = new HashMap<>();

	public DisplayBlock(Properties properties) {
		super(properties);
		registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
	}

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
	}

	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		return state.rotate(mirror.getRotation(state.getValue(FACING)));
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
			InteractionHand hand, BlockHitResult hit) {
		// With something in hand, use that instead, so displays can be stacked.
		return stack.isEmpty() ? InteractionResult.TRY_WITH_EMPTY_HAND : InteractionResult.PASS;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
		if (player instanceof ServerPlayer serverPlayer) {
			select(serverPlayer, level, pos);
		}
		return InteractionResult.SUCCESS;
	}

	/** One corner, then the opposite one. The same display twice splits its panel. */
	public static void select(ServerPlayer player, Level level, BlockPos pos) {
		GlobalPos first = CORNERS.remove(player.getUUID());
		if (first == null || first.dimension() != level.dimension()) {
			CORNERS.put(player.getUUID(), GlobalPos.of(level.dimension(), pos.immutable()));
			player.sendOverlayMessage(Component.translatable("message.semiconductor.panel_first"));
		} else if (first.pos().equals(pos)) {
			if (level.getBlockEntity(pos) instanceof DisplayBlockEntity display) {
				display.split();
			}
			player.sendOverlayMessage(Component.translatable("message.semiconductor.panel_split"));
		} else if (DisplayBlockEntity.join(level, first.pos(), pos) && level.getBlockEntity(pos) instanceof DisplayBlockEntity display) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.panel_made", display.cols(), display.rows()));
		} else {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.panel_bad", DisplayBlockEntity.MAX_PANEL));
		}
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new DisplayBlockEntity(pos, state);
	}
}
