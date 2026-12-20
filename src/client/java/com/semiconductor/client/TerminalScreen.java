package com.semiconductor.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.net.Payloads;

/** Picks a {@code .chip} file and sends it to the server. */
public class TerminalScreen extends Screen {
	/** Kept while the game runs, so that a rebuilt design is one click away. */
	private static Path lastFile;

	private final BlockPos pos;
	private Button reload;
	private Component status = Component.translatable("screen.semiconductor.terminal.hint");
	private int color = 0xFFB0B0B0;

	public TerminalScreen(BlockPos pos) {
		super(Component.translatable("block.semiconductor.design_terminal"));
		this.pos = pos;
	}

	@Override
	protected void init() {
		int y = height / 2 - 30;
		addRenderableWidget(Button.builder(Component.translatable("screen.semiconductor.terminal.open"),
				b -> FileDialog.openChip(this::upload)).bounds(width / 2 - 154, y, 150, 20).build());
		reload = addRenderableWidget(Button.builder(Component.translatable("screen.semiconductor.terminal.reload"),
				b -> upload(lastFile)).bounds(width / 2 + 4, y, 150, 20).build());
		reload.active = lastFile != null;
	}

	public void upload(Path file) {
		lastFile = file;
		if (reload != null) {
			reload.active = true;
		}
		try (InputStream in = Files.newInputStream(file)) {
			byte[] data = in.readNBytes(ChipFile.MAX_BYTES + 1);
			if (data.length > ChipFile.MAX_BYTES) {
				result(false, Component.translatable("screen.semiconductor.terminal.too_large"));
				return;
			}
			status = Component.translatable("screen.semiconductor.terminal.sending");
			color = 0xFFB0B0B0;
			ClientPlayNetworking.send(new Payloads.Upload(pos, data));
		} catch (IOException e) {
			result(false, Component.translatable("screen.semiconductor.terminal.unreadable"));
		}
	}

	public void result(boolean ok, Component message) {
		status = message;
		color = ok ? 0xFF80FF80 : 0xFFFF8080;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		super.extractRenderState(graphics);
		graphics.centeredText(font, title, width / 2, height / 2 - 55, 0xFFFFFFFF);
		if (lastFile != null) {
			graphics.centeredText(font, Component.literal(String.valueOf(lastFile.getFileName())), width / 2, height / 2 - 2, 0xFF808080);
		}
		int y = height / 2 + 14;
		for (var line : font.split(status, Math.min(width - 20, 300))) {
			graphics.text(font, line, width / 2 - font.width(line) / 2, y, color);
			y += 10;
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
