package com.semiconductor.client;

import java.util.ArrayList;
import java.util.List;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import com.semiconductor.world.CaseBlock;
import com.semiconductor.world.CaseBlockEntity;

/** Draws the wires from the ports, each in the color of its port. */
final class CaseRenderer implements BlockEntityRenderer<CaseBlockEntity, CaseRenderer.State> {
	/** As on the texture of the back. */
	private static final int[] COLORS = {0xE05050, 0xE0A030, 0xD8D840, 0x50C060, 0x4090E0, 0xB060D0};
	private static final int STEPS = 20;
	private static final double HALF = 0.02;

	private record Line(int port, Vec3 end) {}

	static final class State extends BlockEntityRenderState {
		Direction facing = Direction.NORTH;
		List<Line> lines = List.of();
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	/** The wires leave the block. */
	@Override
	public boolean shouldRenderOffScreen() {
		return true;
	}

	@Override
	public int getViewDistance() {
		return 2 * CaseBlockEntity.REACH;
	}

	@Override
	public void extractRenderState(CaseBlockEntity box, State state, float partialTick, Vec3 camera,
			ModelFeatureRenderer.CrumblingOverlay breaking) {
		BlockEntityRenderState.extractBase(box, state, breaking);
		state.facing = box.getBlockState().getValue(CaseBlock.FACING);
		List<Line> lines = new ArrayList<>();
		for (var wire : box.wires()) lines.add(new Line(wire.port(), Vec3.atLowerCornerOf(wire.offset())));
		state.lines = lines;
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		if (state.lines.isEmpty()) return;
		Direction facing = state.facing;
		List<Line> lines = state.lines;
		pose.pushPose();
		pose.translate(0.5f, 0.5f, 0.5f);
		collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (matrix, out) -> {
			for (Line line : lines) draw(matrix, out, facing, line);
		});
		pose.popPose();
	}

	/** Straight out of the port, then hanging a little on the way to the device. */
	private static void draw(PoseStack.Pose pose, VertexConsumer out, Direction facing, Line line) {
		Vec3 start = CaseBlock.port(facing, line.port);
		Vec3 end = line.end;
		double sag = Math.min(1.5, start.distanceTo(end) * 0.15);
		Vec3 first = start.add(-facing.getStepX() * 0.7, -sag / 2, -facing.getStepZ() * 0.7);
		Vec3 second = end.add(0, -sag, 0);
		Vec3 from = start;
		for (int i = 1; i <= STEPS; i++) {
			double t = i / (double) STEPS;
			double u = 1 - t;
			Vec3 to = start.scale(u * u * u).add(first.scale(3 * u * u * t)).add(second.scale(3 * u * t * t)).add(end.scale(t * t * t));
			tube(pose, out, from, to, Quads.scale(COLORS[line.port], i % 2 == 0 ? 1 : 0.85f));
			from = to;
		}
	}

	/** Two crossed ribbons, seen from every side. */
	private static void tube(PoseStack.Pose pose, VertexConsumer out, Vec3 a, Vec3 b, int rgb) {
		Vec3 along = b.subtract(a);
		Vec3 side = along.cross(Math.abs(along.y) > along.length() * 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0)).normalize();
		Vec3 up = along.cross(side).normalize();
		for (Vec3 half : new Vec3[] {side.add(up).scale(HALF), side.subtract(up).scale(HALF)}) {
			corner(pose, out, a.add(half), rgb);
			corner(pose, out, a.subtract(half), rgb);
			corner(pose, out, b.subtract(half), rgb);
			corner(pose, out, b.add(half), rgb);
		}
	}

	private static void corner(PoseStack.Pose pose, VertexConsumer out, Vec3 at, int rgb) {
		out.addVertex(pose, (float) at.x, (float) at.y, (float) at.z).setColor(0xFF000000 | rgb);
	}
}
