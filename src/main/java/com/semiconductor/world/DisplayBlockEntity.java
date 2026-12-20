package com.semiconductor.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** A 32 by 32 picture in 24-bit color. */
public class DisplayBlockEntity extends SyncedBlockEntity {
	public static final int SIZE = 32;
	public static final int PIXELS = SIZE * SIZE;

	private final int[] pixels = new int[PIXELS];

	public DisplayBlockEntity(BlockPos pos, BlockState state) {
		super(Content.DISPLAY_ENTITY, pos, state);
	}

	/** 0xRRGGBB, row by row from the top left. */
	public int pixel(int x, int y) {
		return pixels[y * SIZE + x];
	}

	/** Takes over every pixel of the frame that is not negative. */
	void draw(int[] frame) {
		boolean changed = false;
		for (int i = 0; i < PIXELS; i++) {
			if (frame[i] >= 0 && pixels[i] != frame[i]) {
				pixels[i] = frame[i];
				changed = true;
			}
		}
		if (changed) {
			sync();
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putIntArray("pixels", pixels);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int[] saved = input.getIntArray("pixels").orElse(null);
		if (saved != null && saved.length == PIXELS) {
			System.arraycopy(saved, 0, pixels, 0, PIXELS);
		}
	}
}
