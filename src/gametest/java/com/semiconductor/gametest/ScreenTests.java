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
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.MinecraftServer;

import com.semiconductor.board.BoardDesign;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.client.BoardScreen;
import com.semiconductor.client.ColorScreen;
import com.semiconductor.client.ConsoleScreen;
import com.semiconductor.client.TerminalScreen;
import com.semiconductor.net.BoardAction;
import com.semiconductor.net.Payloads;
import com.semiconductor.world.BoardItem;
import com.semiconductor.world.ChipLibrary;
import com.semiconductor.world.ConsoleBlockEntity;
import com.semiconductor.world.RgbLampBlockEntity;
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

			// A display fed by a chip, and three lit lamps beside it.
			BlockPos screen = feet.offset(0, 1, 3);
			BlockPos driver = screen.offset(0, -1, 0);
			var server = game.getServer();
			server.runCommand("setblock " + at(terminal) + " minecraft:air");
			server.runCommand("setblock " + at(bench) + " minecraft:air");
			server.runCommand("setblock " + at(driver) + " semiconductor:pcb_workbench");
			server.runCommand("setblock " + at(screen) + " semiconductor:display[facing=north]");
			int[] colors = {0xFF2020, 0x20FF40, 0x3060FF};
			for (int i = 0; i < 3; i++) {
				BlockPos lamp = feet.offset(1 - i, 0, 2);
				int color = colors[i];
				server.runCommand("setblock " + at(lamp.below()) + " minecraft:redstone_block");
				server.runCommand("setblock " + at(lamp) + " semiconductor:rgb_lamp");
				server.runOnServer(s -> ((RgbLampBlockEntity) s.overworld().getBlockEntity(lamp)).setColor(color));
			}
			server.runOnServer(s -> {
				var spec = ChipLibraryAccess.add(s, ServerTests.chip("screen"));
				var design = BoardDesign.EMPTY.withChip(0, spec);
				design = design.withConnector(Direction.UP.get3DDataValue(), new BoardDesign.Connector(Direction.UP.get3DDataValue(),
						new BoardDesign.PinRef(0, pinIndex(spec, "screen")), 0, BoardDesign.DISPLAY_WIDTH));
				ItemStack board = BoardItem.of(design);
				bench(s, driver).install(player(s), board);
				bench(s, driver).act(player(s), BoardAction.POWER, 1, 0, 0, 0);
			});
			context.waitTicks(60);
			context.takeScreenshot("display-and-lamps");
			server.runOnServer(s -> ServerPlayNetworking.send(player(s), new Payloads.LampColor(feet.offset(1, 0, 2), 0xFF2020)));
			context.waitForScreen(ColorScreen.class);
			context.takeScreenshot("color-picker");
			context.setScreen(() -> null);

			// A console above a computer, at eye level: typed on for real, then read off the block.
			for (int i = 0; i < 3; i++) server.runCommand("setblock " + at(feet.offset(1 - i, 0, 2)) + " minecraft:air");
			server.runCommand("setblock " + at(driver) + " semiconductor:pcb_workbench");
			server.runCommand("setblock " + at(screen) + " semiconductor:console[facing=north]");
			server.runOnServer(s -> {
				var cpu = ChipLibraryAccess.add(s, ServerTests.chip("sv32"));
				var dram = ChipLibraryAccess.add(s, ServerTests.chip("dram"));
				int up = Direction.UP.get3DDataValue();
				var design = BoardDesign.EMPTY.withChip(0, cpu).withChip(1, dram)
						.withWire(new BoardDesign.PinRef(0, pinIndex(cpu, "dram")), new BoardDesign.PinRef(1, 0))
						.withConnector(up, new BoardDesign.Connector(up, new BoardDesign.PinRef(0, pinIndex(cpu, "screen")), 0, BoardDesign.WIDE_DISPLAY_WIDTH));
				bench(s, driver).act(player(s), BoardAction.POWER, 0, 0, 0, 0);
				bench(s, driver).act(player(s), BoardAction.REMOVE, 0, 0, 0, 0);
				bench(s, driver).install(player(s), BoardItem.of(design));
				bench(s, driver).act(player(s), BoardAction.POWER, 1, 0, 0, 0);
				player(s).getInventory().clearContent();
			});
			context.waitTicks(40);
			server.runCommand("tp @a " + (screen.getX() + 0.5) + " " + (screen.getY() - 1) + " " + (screen.getZ() - 1.2) + " 0 0");
			context.waitTicks(20);
			context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
			context.waitForScreen(ConsoleScreen.class);
			for (int key : new int[] {InputConstants.KEY_H, InputConstants.KEY_I, InputConstants.KEY_RETURN}) {
				context.getInput().holdKeyFor(key, 3);
				context.waitTicks(3);
			}
			context.waitTicks(10);
			context.takeScreenshot("console");
			context.runOnClient(client -> {
				var console = (ConsoleBlockEntity) client.level.getBlockEntity(screen);
				check(console.line(0).equals("Sv32 DRAM ready") && console.line(1).contains("hi"), "console: " + console.line(1));
				// Every color, for the screenshots.
				int[] cells = new int[128];
				for (int i = 0; i < cells.length; i++) cells[i] = ' ' + i % 95 | i / 4 % 16 << 8 | (i < 64 ? 0 : 15 - i / 4 % 16) << 12;
				console.patch(6, cells);
			});
			context.waitTicks(5);
			context.takeScreenshot("console-colors");
			context.getInput().resizeWindow(1920, 1080);
			context.waitTicks(5);
			context.takeScreenshot("console-1080p");
			context.getInput().resizeWindow(854, 480);
			context.waitTicks(5);
			context.getInput().pressKey(InputConstants.KEY_ESCAPE);
			context.waitTicks(5);
			context.runOnClient(client -> check(client.gui.screen() == null, "Esc did not close the console"));
			context.takeScreenshot("console-block");
		}
	}

	private static int pinIndex(ChipSpec spec, String name) {
		for (int i = 0; i < spec.pins().size(); i++) {
			if (spec.pins().get(i).name().equals(name)) {
				return i;
			}
		}
		throw new AssertionError(name);
	}

	private static final class ChipLibraryAccess {
		static ChipSpec add(MinecraftServer server, byte[] data) {
			ChipFile file = ChipFile.read(data);
			ChipLibrary.of(server).add(file, data);
			return file.spec();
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
