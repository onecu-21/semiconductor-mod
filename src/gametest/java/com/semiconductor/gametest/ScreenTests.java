package com.semiconductor.gametest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

import com.semiconductor.client.BoardScreen;
import com.semiconductor.client.TerminalScreen;
import com.semiconductor.net.Payloads;
import com.semiconductor.world.WorkbenchBlockEntity;

/** Drives the real screens with the mouse and leaves screenshots behind. */
public class ScreenTests implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		try (TestSingleplayerContext game = context.worldBuilder().create()) {
			context.waitTicks(40);
			BlockPos feet = context.computeOnClient(client -> client.player.blockPosition());
			BlockPos terminal = feet.offset(1, 0, 2);
			BlockPos bench = feet.offset(-1, 0, 2);
			game.getServer().runCommand("setblock " + at(terminal) + " semiconductor:design_terminal");
			game.getServer().runCommand("setblock " + at(bench) + " semiconductor:pcb_workbench");
			game.getServer().runCommand("gamemode creative @a");
			context.waitTicks(20);
			context.takeScreenshot("blocks");

			// Terminal: upload two files through the client.
			game.getServer().runOnServer(server -> ServerPlayNetworking.send(player(server), new Payloads.OpenTerminal(terminal)));
			context.waitForScreen(TerminalScreen.class);
			for (String name : new String[] {"counter4", "inverter"}) {
				Path file = write(name);
				context.runOnClient(client -> ((TerminalScreen) client.gui.screen()).upload(file));
				context.waitTicks(30);
			}
			context.takeScreenshot("terminal");
			context.setScreen(() -> null);

			// Workbench: place, wire, connect and power on with the mouse.
			game.getServer().runOnServer(server -> bench(server, bench).show(player(server), true));
			context.waitForScreen(BoardScreen.class);
			context.waitTicks(10);
			int left = context.computeOnClient(client -> (client.gui.screen().width - 372) / 2);
			int top = context.computeOnClient(client -> (client.gui.screen().height - 222) / 2);
			drag(context, left + 40, top + 20, left + 123, top + 45);
			drag(context, left + 40, top + 34, left + 196, top + 45);
			// counter.out (output, right edge of slot 0) to inverter.a (input, left edge of slot 1)
			int slot0 = left + 88;
			int slot1 = slot0 + 73;
			int pinY = top + 14 + 12;
			int outX = slot0 + 70 - 5 - 1 + 2;
			int inX = slot1 + 3;
			drag(context, outX, pinY, inX, pinY);
			// inverter.y to the East face
			drag(context, slot1 + 70 - 4, pinY, left + 88 + 2 * 97 + 40, top + 148 + 14 + 5);
			context.waitTicks(10);
			context.takeScreenshot("board");
			game.getServer().runOnServer(server -> {
				var design = bench(server, bench).design();
				check(design.chips().size() == 2, "chips placed: " + design.chips().size());
				check(design.chip(1).orElseThrow().name().equals("inverter"), "slot 1: " + design.chips());
				check(design.wires().size() == 1, "wires: " + design.wires());
				check(design.connectors().size() == 1, "connectors: " + design.connectors());
			});

			click(context, left + 40, top + 212);
			context.waitTicks(20);
			context.takeScreenshot("board-powered");
			game.getServer().runOnServer(server -> check(bench(server, bench).powered(), "not powered"));
			context.setScreen(() -> null);
		}
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}

	private static String at(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static net.minecraft.server.level.ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().get(0);
	}

	private static WorkbenchBlockEntity bench(MinecraftServer server, BlockPos pos) {
		return (WorkbenchBlockEntity) server.overworld().getBlockEntity(pos);
	}

	private static Path write(String name) {
		try {
			Path file = Files.createTempDirectory("chip").resolve(name + ".chip");
			Files.write(file, ServerTests.chip(name));
			return file;
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void move(ClientGameTestContext context, int x, int y) {
		double scale = context.computeOnClient(client -> (double) client.getWindow().getGuiScale());
		context.getInput().setCursorPos(x * scale, y * scale);
		context.waitTicks(2);
	}

	private static void click(ClientGameTestContext context, int x, int y) {
		move(context, x, y);
		context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	private static void drag(ClientGameTestContext context, int x1, int y1, int x2, int y2) {
		move(context, x1, y1);
		context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
		move(context, x2, y2);
		context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
		context.waitTicks(10);
	}
}
