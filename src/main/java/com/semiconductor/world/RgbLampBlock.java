package com.semiconductor.world;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;

import com.semiconductor.net.Payloads;

/** A lamp of any color whose brightness is the redstone signal it receives. */
public class RgbLampBlock extends Block implements EntityBlock {
	public static final IntegerProperty POWER = BlockStateProperties.POWER;

	public RgbLampBlock(Properties properties) {
		super(properties);
		registerDefaultState(defaultBlockState().setValue(POWER, 0));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(POWER);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(POWER, context.getLevel().getBestNeighborSignal(context.getClickedPos()));
	}

	@Override
	protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
		update(state, level, pos);
	}

	@Override
	protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, Orientation orientation, boolean moving) {
		update(state, level, pos);
	}

	void update(BlockState state, Level level, BlockPos pos) {
		if (!level.isClientSide()) {
			int power = Math.max(level.getBestNeighborSignal(pos), WirePower.at(level, pos));
			if (power != state.getValue(POWER)) {
				level.setBlock(pos, state.setValue(POWER, power), Block.UPDATE_CLIENTS);
			}
		}
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
		if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof RgbLampBlockEntity lamp) {
			ServerPlayNetworking.send(serverPlayer, new Payloads.LampColor(pos, lamp.color()));
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new RgbLampBlockEntity(pos, state);
	}
}
