package com.semiconductor.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

import com.semiconductor.board.Terminal;
import com.semiconductor.world.ConsoleBlock;
import com.semiconductor.world.ConsoleBlockEntity;

/** Writes the console's text on the front of the block. */
final class ConsoleRenderer implements BlockEntityRenderer<ConsoleBlockEntity, ConsoleRenderer.State> {
	private record Bar(int left, int right, int row, int rgb) {}

	static final class State extends BlockEntityRenderState {
		Direction facing = Direction.NORTH;
		final FormattedCharSequence[] lines = new FormattedCharSequence[Terminal.ROWS];
		final List<Bar> bars = new ArrayList<>();
	}

	private final Font font;

	ConsoleRenderer(Font font) {
		this.font = font;
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	/** The letters are too small to read from further away. */
	@Override
	public int getViewDistance() {
		return 16;
	}

	@Override
	public void extractRenderState(ConsoleBlockEntity console, State state, float partialTick, Vec3 camera,
			ModelFeatureRenderer.CrumblingOverlay breaking) {
		BlockEntityRenderState.extractBase(console, state, breaking);
		state.facing = console.getBlockState().getValue(ConsoleBlock.FACING);
		state.bars.clear();
		for (int i = 0; i < Terminal.ROWS; i++) {
			int row = i;
			state.lines[row] = ConsoleText.row(console, row, font);
			ConsoleText.backgrounds(console, row, (from, to, rgb) -> state.bars.add(new Bar(from, to, row, rgb)));
		}
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		pose.pushPose();
		pose.translate(0.5f, 0.5f, 0.5f);
		pose.rotateDegrees(Axis.YP, -state.facing.toYRot());
		// Centered on the dark part of the front, which is 14 by 11 pixels, in font units.
		pose.translate(-7 / 16f, 1.5f / 16 + 7 / 16f * ConsoleText.HEIGHT / ConsoleText.WIDTH, 0.501f);
		float scale = 14 / 16f / ConsoleText.WIDTH;
		pose.scale(scale, -scale, scale);
		if (!state.bars.isEmpty()) {
			List<Bar> bars = List.copyOf(state.bars);
			collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (matrix, out) -> {
				for (Bar bar : bars) {
					int top = bar.row * ConsoleText.CELL_HEIGHT;
					Quads.rect(matrix, out, bar.left, top + ConsoleText.CELL_HEIGHT, bar.right, top, 0, bar.rgb);
				}
			});
		}
		pose.translate(0, 0, 0.3f);
		for (int row = 0; row < Terminal.ROWS; row++) {
			if (state.lines[row] != null) {
				collector.submitText(pose, 0, row * ConsoleText.CELL_HEIGHT, state.lines[row], false,
						Font.DisplayMode.POLYGON_OFFSET, 0xF000F0, 0xFFFFFFFF, 0, 0);
			}
		}
		pose.popPose();
	}
}
