package com.semiconductor.gametest;

import java.io.IOException;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;

import com.semiconductor.board.BoardDesign;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.net.BoardAction;
import com.semiconductor.net.Network;
import com.semiconductor.world.Content;
import com.semiconductor.world.DisplayBlockEntity;
import com.semiconductor.world.RgbLampBlock;
import com.semiconductor.world.RgbLampBlockEntity;
import com.semiconductor.world.WorkbenchBlockEntity;

public class ServerTests {
	private static final BlockPos BENCH = new BlockPos(2, 2, 2);

	static byte[] chip(String name) {
		try (var in = ServerTests.class.getResourceAsStream("/chips/" + name + ".chip")) {
			return in.readAllBytes();
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static int find(ServerPlayer player, net.minecraft.world.item.Item item) {
		var inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			if (inventory.getItem(i).is(item)) {
				return i;
			}
		}
		return -1;
	}

	/** Uploads a chip as a creative player and puts it into slot 0 of a new workbench. */
	private static WorkbenchBlockEntity bench(GameTestHelper helper, ServerPlayer player, String name) {
		player.setGameMode(GameType.CREATIVE);
		Network.issue(player, chip(name));
		int item = find(player, Content.CHIP_ITEM);
		helper.assertTrue(item >= 0, "no chip was issued for " + name);
		helper.setBlock(BENCH, Content.PCB_WORKBENCH);
		WorkbenchBlockEntity bench = helper.getBlockEntity(BENCH, WorkbenchBlockEntity.class);
		bench.act(player, BoardAction.PLACE, item, 0, 0, 0);
		player.getInventory().clearContent();
		helper.assertTrue(bench.design().chip(0).isPresent(), "chip not placed");
		return bench;
	}

	private static int pin(WorkbenchBlockEntity bench, String name) {
		ChipSpec spec = bench.design().chip(0).orElseThrow();
		for (int i = 0; i < spec.pins().size(); i++) {
			if (spec.pins().get(i).name().equals(name)) {
				return i;
			}
		}
		throw new AssertionError(name);
	}

	@GameTest
	public void redstoneGoesThroughTheChip(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "inverter");
		bench.act(player, BoardAction.CONNECT, Direction.WEST.get3DDataValue(), pin(bench, "a"), 0, 1);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "y"), 0, 4);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "board did not start");
		BlockPos lamp = BENCH.east();
		helper.startSequence()
				// Simulation runs on a worker, and test ticks do not wait for it.
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.EAST) == 15, "~0 should be 15"))
				.thenExecute(() -> {
					helper.setBlock(lamp, Blocks.REDSTONE_LAMP);
					helper.setBlock(BENCH.west(), Blocks.REDSTONE_BLOCK);
				})
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.EAST) == 14, "~1 should be 14"))
				.thenExecute(() -> {
					int read = helper.getLevel().getSignal(helper.absolutePos(BENCH), Direction.WEST);
					helper.assertTrue(read == 14, "the neighbour to the east reads " + read);
					bench.act(player, BoardAction.POWER, 0, 0, 0, 0);
					helper.assertTrue(bench.signal(Direction.EAST) == 0, "powered off board still emits");
				})
				.thenSucceed();
	}

	@GameTest
	public void chipDrawsOnTheDisplay(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "screen");
		helper.setBlock(BENCH.east(), Content.DISPLAY);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "board did not start");
		DisplayBlockEntity display = helper.getBlockEntity(BENCH.east(), DisplayBlockEntity.class);
		// The green channel is the row, so the last row must be 248.
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue((display.pixel(31, 31) >> 8 & 255) == 248 && (display.pixel(0, 16) >> 8 & 255) == 128,
						"picture not drawn"))
				.thenExecute(() -> helper.assertTrue(bench.signal(Direction.EAST) == 0, "a display connector must not emit redstone"))
				.thenSucceed();
	}

	@GameTest
	public void lampBrightnessIsTheSignal(GameTestHelper helper) {
		BlockPos lamp = BENCH;
		helper.setBlock(lamp, Content.RGB_LAMP);
		helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 0, "lit without a signal");
		helper.setBlock(lamp.west(), Blocks.REDSTONE_BLOCK);
		helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 15, "not lit");
		helper.setBlock(lamp.west(), Blocks.AIR);
		helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 0, "stays lit");
		RgbLampBlockEntity entity = helper.getBlockEntity(lamp, RgbLampBlockEntity.class);
		entity.setColor(0xFF12_3456);
		helper.assertTrue(entity.color() == 0x123456, "color not stored");
		helper.succeed();
	}

	@GameTest
	public void stateSurvivesSaving(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "seq");
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "boot"), 0, 4);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.startSequence()
				.thenIdle(10)
				.thenExecute(() -> {
					var registries = helper.getLevel().registryAccess();
					var tag = bench.saveWithFullMetadata(registries);
					helper.assertTrue(tag.getLongArray("state").map(s -> s.length > 0).orElse(false), "no state saved: " + tag.keySet());
					var copy = (WorkbenchBlockEntity) BlockEntity.loadStatic(helper.absolutePos(BENCH), bench.getBlockState(), tag, registries);
					helper.assertTrue(copy.powered() && copy.design().equals(bench.design()), "design or power lost");
				})
				.thenSucceed();
	}

	@GameTest
	public void survivalPaysAndKeepsTheBoard(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		player.setGameMode(GameType.SURVIVAL);
		Network.issue(player, chip("counter4"));
		helper.assertTrue(find(player, Content.CHIP_ITEM) < 0, "a chip was free in survival");
		player.getInventory().add(new ItemStack(Items.REDSTONE, 64));
		Network.issue(player, chip("counter4"));
		int item = find(player, Content.CHIP_ITEM);
		helper.assertTrue(item >= 0, "no chip");
		int dust = player.getInventory().getItem(find(player, Items.REDSTONE)).getCount();
		helper.assertTrue(dust < 64, "no redstone was taken");

		helper.setBlock(BENCH, Content.PCB_WORKBENCH);
		WorkbenchBlockEntity bench = helper.getBlockEntity(BENCH, WorkbenchBlockEntity.class);
		bench.act(player, BoardAction.PLACE, item, 0, 0, 0);
		helper.assertTrue(find(player, Content.CHIP_ITEM) < 0, "the chip was duplicated");
		BoardDesign design = bench.design();
		bench.act(player, BoardAction.EJECT, 0, 0, 0, 0);
		int board = find(player, Content.BOARD_ITEM);
		helper.assertTrue(board >= 0 && bench.design().chips().isEmpty(), "eject failed");
		bench.install(player, player.getInventory().getItem(board));
		helper.assertTrue(find(player, Content.BOARD_ITEM) < 0 && bench.design().equals(design), "install failed");
		bench.act(player, BoardAction.REMOVE, 0, 0, 0, 0);
		helper.assertTrue(find(player, Content.CHIP_ITEM) >= 0, "chip not returned");
		// Hostile arguments must do nothing.
		for (BoardAction action : BoardAction.values()) {
			bench.act(player, action, -1, 1 << 30, -5, 99);
			bench.act(player, action, 1 << 30, -1, 99, -5);
		}
		helper.succeed();
	}
}
