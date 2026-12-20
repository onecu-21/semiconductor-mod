package com.semiconductor.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import com.semiconductor.world.DisplayBlock;
import com.semiconductor.world.DisplayBlockEntity;

final class DisplayRenderer implements BlockEntityRenderer<DisplayBlockEntity, DisplayRenderer.State> {
	static final class State extends BlockEntityRenderState {
		final int[] pixels = new int[DisplayBlockEntity.PIXELS];
		Direction facing = Direction.NORTH;
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(DisplayBlockEntity display, State state, float partialTick, Vec3 camera,
			ModelFeatureRenderer.CrumblingOverlay breaking) {
		BlockEntityRenderState.extractBase(display, state, breaking);
		state.facing = display.getBlockState().getValue(DisplayBlock.FACING);
		for (int y = 0; y < DisplayBlockEntity.SIZE; y++) {
			for (int x = 0; x < DisplayBlockEntity.SIZE; x++) {
				state.pixels[y * DisplayBlockEntity.SIZE + x] = display.pixel(x, y);
			}
		}
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		pose.pushPose();
		// Draw as if the screen faced south, then turn it around the block's center.
		pose.translate(0.5f, 0.5f, 0.5f);
		pose.rotateDegrees(Axis.YP, -state.facing.toYRot());
		pose.translate(-0.5f, -0.5f, -0.5f);
		collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (matrix, out) -> {
			float margin = 1 / 16f;
			float size = (1 - 2 * margin) / DisplayBlockEntity.SIZE;
			for (int y = 0; y < DisplayBlockEntity.SIZE; y++) {
				float top = 1 - margin - y * size;
				// One rectangle per run of equal pixels.
				for (int x = 0, end; x < DisplayBlockEntity.SIZE; x = end) {
					int color = state.pixels[y * DisplayBlockEntity.SIZE + x];
					end = x + 1;
					while (end < DisplayBlockEntity.SIZE && state.pixels[y * DisplayBlockEntity.SIZE + end] == color) {
						end++;
					}
					Quads.rect(matrix, out, margin + x * size, top - size, margin + end * size, top, 1.002f, color);
				}
			}
		});
		pose.popPose();
	}
}
