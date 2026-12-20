package com.semiconductor.world;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import com.semiconductor.net.Payloads;

/** Turns {@code .chip} files into chip items. */
public class DesignTerminalBlock extends Block {
	public DesignTerminalBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
		if (player instanceof ServerPlayer serverPlayer) {
			ServerPlayNetworking.send(serverPlayer, new Payloads.OpenTerminal(pos));
		}
		return InteractionResult.SUCCESS;
	}
}
