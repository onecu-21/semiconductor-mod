package com.semiconductor.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import com.semiconductor.board.Terminal;
import com.semiconductor.world.ConsoleBlockEntity;

/** A console's text over the whole window. Keys go to the block as with a keyboard. */
public class ConsoleScreen extends KeyboardScreen {
	private final BlockPos pos;

	public ConsoleScreen(BlockPos pos) {
		super(pos);
		this.pos = pos;
	}

	@Override
	public void tick() {
		super.tick();
		if (minecraft.level == null || !(minecraft.level.getBlockEntity(pos) instanceof ConsoleBlockEntity)) {
			onClose();
		}
	}

	/** GUI units per font unit. Whole window pixels are sharpest, unless that wastes much of the window. */
	private float scale() {
		float gui = (float) minecraft.getWindow().getGuiScale();
		float fit = Math.min((float) width / ConsoleText.WIDTH, (float) height / ConsoleText.HEIGHT) * gui;
		float whole = (float) Math.floor(fit);
		return (whole >= fit * 0.75f ? whole : fit) / gui;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		graphics.fill(0, 0, width, height, 0xFF000000);
		if (minecraft.level == null || !(minecraft.level.getBlockEntity(pos) instanceof ConsoleBlockEntity console)) {
			return;
		}
		float scale = scale();
		float left = (width - ConsoleText.WIDTH * scale) / 2;
		float top = (height - ConsoleText.HEIGHT * scale) / 2;
		graphics.pose().pushMatrix();
		graphics.pose().translate(left, top);
		graphics.pose().scale(scale, scale);
		for (int row = 0; row < Terminal.ROWS; row++) {
			int y = row * ConsoleText.CELL_HEIGHT;
			ConsoleText.backgrounds(console, row, (from, to, rgb) ->
					graphics.fill(from, y, to, y + ConsoleText.CELL_HEIGHT, 0xFF000000 | rgb));
			var line = ConsoleText.row(console, row, font);
			if (line != null) graphics.text(font, line, 0, y, 0xFFFFFFFF, false);
		}
		graphics.pose().popMatrix();
		// Only where it does not cover any text.
		Component hint = Component.translatable("screen.semiconductor.console.close");
		if (left >= font.width(hint) + 8) graphics.text(font, hint, 4, height - 12, 0xFF606060, false);
	}
}
