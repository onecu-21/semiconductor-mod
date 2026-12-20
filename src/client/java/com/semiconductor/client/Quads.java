package com.semiconductor.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

/** Flat colored rectangles, unaffected by world light. */
final class Quads {
	private Quads() {
	}

	/** A rectangle in the plane {@code z}, facing +z. */
	static void rect(PoseStack.Pose pose, VertexConsumer out, float x0, float y0, float x1, float y1, float z, int rgb) {
		int color = 0xFF000000 | rgb;
		out.addVertex(pose, x0, y0, z).setColor(color);
		out.addVertex(pose, x1, y0, z).setColor(color);
		out.addVertex(pose, x1, y1, z).setColor(color);
		out.addVertex(pose, x0, y1, z).setColor(color);
	}

	static int scale(int rgb, float factor) {
		int r = (int) ((rgb >> 16 & 255) * factor);
		int g = (int) ((rgb >> 8 & 255) * factor);
		int b = (int) ((rgb & 255) * factor);
		return r << 16 | g << 8 | b;
	}
}
