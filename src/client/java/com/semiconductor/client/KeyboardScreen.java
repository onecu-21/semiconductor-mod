package com.semiconductor.client;

import java.util.HashMap;
import java.util.Map;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import com.semiconductor.net.Payloads;
import com.semiconductor.world.Keys;

/** While this is open, key presses go to a keyboard block instead of the game. */
public class KeyboardScreen extends Screen {
	private static final Map<Integer, Integer> BITS = new HashMap<>();

	static {
		// Scancodes run A to Z, then 1 to 9 and 0.
		for (int i = 0; i < 26; i++) {
			BITS.put(InputConstants.KEY_A + i, Keys.A + i);
		}
		for (int i = 0; i < 9; i++) {
			BITS.put(InputConstants.KEY_1 + i, Keys.DIGIT_0 + 1 + i);
		}
		BITS.put(InputConstants.KEY_0, Keys.DIGIT_0);
		BITS.put(InputConstants.KEY_SPACE, Keys.SPACE);
		BITS.put(InputConstants.KEY_RETURN, Keys.ENTER);
		BITS.put(InputConstants.KEY_BACKSPACE, Keys.BACKSPACE);
		BITS.put(InputConstants.KEY_UP, Keys.UP);
		BITS.put(InputConstants.KEY_DOWN, Keys.DOWN);
		BITS.put(InputConstants.KEY_LEFT, Keys.LEFT);
		BITS.put(InputConstants.KEY_RIGHT, Keys.RIGHT);
		BITS.put(InputConstants.KEY_LSHIFT, Keys.SHIFT);
		BITS.put(InputConstants.KEY_RSHIFT, Keys.SHIFT);
		BITS.put(InputConstants.KEY_LCONTROL, Keys.CONTROL);
		BITS.put(InputConstants.KEY_TAB, Keys.TAB);
		BITS.put(InputConstants.KEY_COMMA, Keys.COMMA);
		BITS.put(InputConstants.KEY_PERIOD, Keys.PERIOD);
		BITS.put(InputConstants.KEY_MINUS, Keys.MINUS);
		BITS.put(InputConstants.KEY_SLASH, Keys.SLASH);
		BITS.put(InputConstants.KEY_SEMICOLON, Keys.SEMICOLON);
		BITS.put(InputConstants.KEY_EQUALS, Keys.EQUALS);
		BITS.put(InputConstants.KEY_APOSTROPHE, Keys.APOSTROPHE);
		BITS.put(InputConstants.KEY_LBRACKET, Keys.LEFT_BRACKET);
		BITS.put(InputConstants.KEY_RBRACKET, Keys.RIGHT_BRACKET);
		BITS.put(InputConstants.KEY_BACKSLASH, Keys.BACKSLASH);
		BITS.put(InputConstants.KEY_GRAVE, Keys.GRAVE);
	}

	private final BlockPos pos;
	private long held;
	private int last = -1;

	public KeyboardScreen(BlockPos pos) {
		super(Component.translatable("block.semiconductor.keyboard"));
		this.pos = pos;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		Integer bit = BITS.get(event.key());
		if (bit == null) {
			// Escape closes the screen.
			return super.keyPressed(event);
		}
		if ((held >>> bit & 1) == 0) {
			held |= 1L << bit;
			last = bit;
			send();
		}
		return true;
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		Integer bit = BITS.get(event.key());
		if (bit == null) {
			return false;
		}
		held &= ~(1L << bit);
		send();
		return true;
	}

	@Override
	public void removed() {
		held = 0;
		send();
	}

	private void send() {
		ClientPlayNetworking.send(new Payloads.Typed(pos, held, last));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		// No blur or dimming: the display being typed for stays readable.
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		graphics.centeredText(font, Component.translatable("screen.semiconductor.typing"), width / 2, height - 60, 0xFFFFFFFF);
		super.extractRenderState(graphics);
	}
}
