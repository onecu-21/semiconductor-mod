package com.semiconductor.world;

import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/** What is being typed on a keyboard right now. Nothing of it is saved. */
public class KeyboardBlockEntity extends BlockEntity {
	/** Ticks for which a key that was only tapped still counts as down. */
	private static final int TAP_TICKS = 2;

	private UUID typist;
	private long held;
	private long tapped;
	private long tapTime;
	private int last = -1;

	public KeyboardBlockEntity(BlockPos pos, BlockState state) {
		this(Content.KEYBOARD_ENTITY, pos, state);
	}

	protected KeyboardBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	/**
	 * @param keys one bit for every key that is down
	 * @param key  the one pressed most recently
	 */
	public void type(ServerPlayer player, long keys, int key) {
		long now = player.level().getGameTime();
		long down = keys & (1L << Keys.COUNT) - 1;
		long pressed = down & ~held;
		if (pressed != 0) {
			tapped = now - tapTime < TAP_TICKS ? tapped | pressed : pressed;
			tapTime = now;
		}
		typist = player.getUUID();
		held = down;
		last = key >= 0 && key < Keys.COUNT ? key : -1;
	}

	/** Lets go of everything once the typist is gone or out of reach. */
	private void check() {
		if (held != 0 && level instanceof ServerLevel server) {
			var player = server.getServer().getPlayerList().getPlayer(typist);
			boolean near = player != null && player.level() == server && player.isAlive()
					&& player.isWithinBlockInteractionRange(worldPosition, 4.0);
			if (!near) {
				held = 0;
			}
		}
	}

	/** The 64-bit pin: one bit per key. */
	public long keys() {
		check();
		return level != null && level.getGameTime() - tapTime < TAP_TICKS ? held | tapped : held;
	}

	/** The 9-bit pin: {down, character} of the latest key. */
	public int key() {
		long keys = keys();
		if (last < 0 || (keys >>> last & 1) == 0) {
			return 0;
		}
		return 0x100 | Keys.character(last, (keys >>> Keys.SHIFT & 1) != 0);
	}
}
