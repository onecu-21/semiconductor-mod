package com.semiconductor.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;

import com.semiconductor.world.RgbLampBlock;
import com.semiconductor.world.RgbLampBlockEntity;

/** Paints the lamp: its color at the brightness of the signal. */
final class RgbLampRenderer implements BlockEntityRenderer<RgbLampBlockEntity, RgbLampRenderer.State> {
	/** How much of the color an unlit lamp still shows. */
	private static final float OFF = 0.15f;

	static final class State extends BlockEntityRenderState {
		int color;
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(RgbLampBlockEntity lamp, State state, float partialTick, Vec3 camera,
			ModelFeatureRenderer.CrumblingOverlay breaking) {
		BlockEntityRenderState.extractBase(lamp, state, breaking);
		int power = lamp.getBlockState().getValue(RgbLampBlock.POWER);
		state.color = Quads.scale(lamp.color(), OFF + (1 - OFF) * power / 15);
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		for (int face = 0; face < 6; face++) {
			pose.pushPose();
			pose.translate(0.5f, 0.5f, 0.5f);
			if (face < 4) {
				pose.rotateDegrees(Axis.YP, face * 90);
			} else {
				pose.rotateDegrees(Axis.XP, face == 4 ? 90 : -90);
			}
			pose.translate(-0.5f, -0.5f, -0.5f);
			// Inside the dark frame of the block model.
			collector.submitCustomGeometry(pose, RenderTypes.debugQuads(),
					(matrix, out) -> Quads.rect(matrix, out, 1 / 16f, 1 / 16f, 15 / 16f, 15 / 16f, 1.002f, state.color));
			pose.popPose();
		}
	}
}
