package com.semiconductor.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

import com.semiconductor.world.DisplayBlock;
import com.semiconductor.world.DisplayBlockEntity;

final class DisplayRenderer implements BlockEntityRenderer<DisplayBlockEntity, DisplayRenderer.State> {
	static final class State extends BlockEntityRenderState {
		Identifier texture;
		Direction facing = Direction.NORTH;
		int cols = 1;
		int rows = 1;
		int col;
		int row;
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
		state.cols = display.cols();
		state.rows = display.rows();
		state.col = display.col();
		state.row = display.row();
		state.texture = DisplayTextures.get(display.screen());
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		pose.pushPose();
		// Draw as if the screen faced south, then turn it around the block's center.
		pose.translate(0.5f, 0.5f, 0.5f);
		pose.rotateDegrees(Axis.YP, -state.facing.toYRot());
		pose.translate(-0.5f, -0.5f, -0.5f);
		// The picture spans the whole panel, inside a margin; this block shows its part.
		float margin = 1 / 16f;
		float width = state.cols - 2 * margin;
		float height = state.rows - 2 * margin;
		float left = Math.max(0, margin - state.col);
		float right = Math.min(1, state.cols - margin - state.col);
		// Rows count downwards while y goes up.
		float top = Math.min(1, 1 + state.row - margin);
		float bottom = Math.max(0, 1 + state.row - state.rows + margin);
		float u0 = (state.col + left - margin) / width;
		float u1 = (state.col + right - margin) / width;
		float v0 = (state.row + 1 - top - margin) / height;
		float v1 = (state.row + 1 - bottom - margin) / height;
		collector.submitCustomGeometry(pose, RenderTypes.text(state.texture), (matrix, out) -> {
			vertex(matrix, out, left, bottom, u0, v1);
			vertex(matrix, out, right, bottom, u1, v1);
			vertex(matrix, out, right, top, u1, v0);
			vertex(matrix, out, left, top, u0, v0);
		});
		pose.popPose();
	}

	private static void vertex(PoseStack.Pose pose, VertexConsumer out, float x, float y, float u, float v) {
		out.addVertex(pose, x, y, 1.002f).setColor(-1).setUv(u, v).setLight(0xF000F0);
	}
}
