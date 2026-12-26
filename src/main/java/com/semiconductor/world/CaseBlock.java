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
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** A computer: a board inside, the power button on the front and the ports on the back. */
public class CaseBlock extends WorkbenchBlock {
	public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
	public static final BooleanProperty LIT = BlockStateProperties.LIT;
	private static final int COLUMNS = 3;
	private static final long PICK_TICKS = 20 * 60;

	private record Picked(GlobalPos box, int port, long time) {}

	/** The port each player is about to connect. */
	private static final Map<UUID, Picked> PICKED = new HashMap<>();

	public CaseBlock(Properties properties) {
		super(properties);
		registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(LIT, false));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING, LIT);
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
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new CaseBlockEntity(pos, state);
	}

	/** The middle of a port, from the middle of the case. The ports are in two rows of three. */
	public static Vec3 port(Direction facing, int port) {
		Direction right = facing.getClockWise();
		double across = (port % COLUMNS - 1) * 5 / 16.0;
		double up = port < COLUMNS ? 3 / 16.0 : -3 / 16.0;
		return new Vec3(right.getStepX() * across - facing.getStepX() * 0.5, up, right.getStepZ() * across - facing.getStepZ() * 0.5);
	}

	/** The port nearest to where the back was hit. */
	private static int portAt(Direction facing, BlockPos pos, Vec3 hit) {
		Vec3 local = hit.subtract(Vec3.atCenterOf(pos));
		int nearest = 0;
		for (int i = 1; i < COLUMNS * 2; i++) {
			if (port(facing, i).distanceToSqr(local) < port(facing, nearest).distanceToSqr(local)) nearest = i;
		}
		return nearest;
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
		Direction facing = state.getValue(FACING);
		boolean front = hit.getDirection() == facing;
		if (!front && hit.getDirection() != facing.getOpposite()) {
			return InteractionResult.PASS;
		}
		if (!(player instanceof ServerPlayer serverPlayer) || !(level.getBlockEntity(pos) instanceof CaseBlockEntity box)) {
			return InteractionResult.SUCCESS;
		}
		if (front) {
			if (player.isShiftKeyDown()) box.takeBoard(serverPlayer);
			else box.pressPower(serverPlayer);
			return InteractionResult.SUCCESS;
		}
		int port = portAt(facing, pos, hit.getLocation());
		GlobalPos here = GlobalPos.of(level.dimension(), pos.immutable());
		Picked before = PICKED.remove(player.getUUID());
		if (player.isShiftKeyDown()) {
			box.unplug(serverPlayer, port);
		} else if (before != null && before.port == port && before.box.equals(here)) {
			serverPlayer.sendOverlayMessage(Component.translatable("message.semiconductor.port_cancelled"));
		} else {
			PICKED.put(player.getUUID(), new Picked(here, port, level.getGameTime()));
			serverPlayer.sendOverlayMessage(Component.translatable("message.semiconductor.port_picked", CaseBlockEntity.portName(port)));
		}
		return InteractionResult.SUCCESS;
	}

	/** After a port was picked, the next block clicked is what it connects to. */
	public static InteractionResult finishWire(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
		if (!(player instanceof ServerPlayer serverPlayer) || hand != InteractionHand.MAIN_HAND || player.isSpectator()) {
			return InteractionResult.PASS;
		}
		BlockState state = level.getBlockState(hit.getBlockPos());
		if (state.getBlock() instanceof CaseBlock) {
			return InteractionResult.PASS;
		}
		Picked picked = PICKED.remove(player.getUUID());
		if (picked == null || picked.box.dimension() != level.dimension() || level.getGameTime() - picked.time > PICK_TICKS
				|| !level.isLoaded(picked.box.pos()) || !(level.getBlockEntity(picked.box.pos()) instanceof CaseBlockEntity box)) {
			return InteractionResult.PASS;
		}
		if (state.getBlock() instanceof LanCableBlock || state.getBlock() instanceof RouterBlock) {
			serverPlayer.sendOverlayMessage(Component.translatable("message.semiconductor.port_lan"));
			return InteractionResult.SUCCESS;
		}
		if (!CaseBlockEntity.accepts(state)) {
			serverPlayer.sendOverlayMessage(Component.translatable("message.semiconductor.port_bad"));
			return InteractionResult.PASS;
		}
		box.connect(serverPlayer, picked.port, hit.getBlockPos());
		return InteractionResult.SUCCESS;
	}

	/** Creative players get no loot, but should not lose the board either. */
	@Override
	public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
		if (!level.isClientSide() && player.hasInfiniteMaterials() && level.getBlockEntity(pos) instanceof CaseBlockEntity box
				&& !box.design().chips().isEmpty()) {
			ItemStack stack = new ItemStack(this);
			stack.applyComponents(box.collectComponents());
			popResource(level, pos, stack);
		}
		return super.playerWillDestroy(level, pos, state, player);
	}

	/** Redstone only goes through the ports. */
	@Override
	protected boolean isSignalSource(BlockState state) {
		return false;
	}

	@Override
	protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
		return 0;
	}
}
