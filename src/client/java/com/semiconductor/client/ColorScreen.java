package com.semiconductor.client;

import java.util.function.IntConsumer;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import com.semiconductor.net.Payloads;

/** Three sliders for a lamp's red, green and blue. */
public class ColorScreen extends Screen {
	private final BlockPos pos;
	private int color;

	public ColorScreen(BlockPos pos, int color) {
		super(Component.translatable("block.semiconductor.rgb_lamp"));
		this.pos = pos;
		this.color = color;
	}

	@Override
	protected void init() {
		String[] names = {"R", "G", "B"};
		for (int i = 0; i < 3; i++) {
			int shift = 16 - 8 * i;
			addRenderableWidget(new Channel(width / 2 - 100, height / 2 - 30 + i * 24, names[i], color >> shift & 255, value -> {
				color = color & ~(255 << shift) | value << shift;
				ClientPlayNetworking.send(new Payloads.LampColor(pos, color));
			}));
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		super.extractRenderState(graphics);
		graphics.centeredText(font, title, width / 2, height / 2 - 68, 0xFFFFFFFF);
		graphics.fill(width / 2 - 100, height / 2 - 56, width / 2 + 100, height / 2 - 38, 0xFF000000 | color);
		graphics.centeredText(font, Component.literal(String.format("#%06X", color)), width / 2, height / 2 + 46, 0xFFB0B0B0);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private static final class Channel extends AbstractSliderButton {
		private final String name;
		private final IntConsumer changed;
		private int last;

		Channel(int x, int y, String name, int value, IntConsumer changed) {
			super(x, y, 200, 20, Component.empty(), value / 255.0);
			this.name = name;
			this.changed = changed;
			this.last = value;
			updateMessage();
		}

		private int current() {
			return (int) Math.round(value * 255);
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.literal(name + ": " + current()));
		}

		@Override
		protected void applyValue() {
			if (current() != last) {
				last = current();
				changed.accept(last);
			}
		}
	}
}
