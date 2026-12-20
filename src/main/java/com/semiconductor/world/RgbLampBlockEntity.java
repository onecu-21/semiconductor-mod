package com.semiconductor.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public class RgbLampBlockEntity extends SyncedBlockEntity {
	/** 0xRRGGBB */
	private int color = 0xFFFFFF;

	public RgbLampBlockEntity(BlockPos pos, BlockState state) {
		super(Content.RGB_LAMP_ENTITY, pos, state);
	}

	public int color() {
		return color;
	}

	public void setColor(int rgb) {
		if (color != (rgb & 0xFFFFFF)) {
			color = rgb & 0xFFFFFF;
			sync();
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt("color", color);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		color = input.getIntOr("color", 0xFFFFFF) & 0xFFFFFF;
	}
}
