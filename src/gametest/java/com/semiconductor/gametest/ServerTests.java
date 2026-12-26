package com.semiconductor.gametest;

import java.io.IOException;
import java.util.List;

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
import com.semiconductor.world.CableBlock;
import com.semiconductor.world.CaseBlock;
import com.semiconductor.world.CaseBlockEntity;
import com.semiconductor.world.Content;
import com.semiconductor.world.ConsoleBlockEntity;
import com.semiconductor.world.DisplayBlock;
import com.semiconductor.world.DisplayBlockEntity;
import com.semiconductor.world.KeyboardBlockEntity;
import com.semiconductor.world.Keys;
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

	@GameTest(maxTicks = 100)
	public void supervisorUsesExternalDram(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "sv32");
		Network.issue(player, chip("dram"));
		int item = find(player, Content.CHIP_ITEM);
		helper.assertTrue(item >= 0, "DRAM was not issued");
		bench.act(player, BoardAction.PLACE, item, 1, 0, 0);
		bench.act(player, BoardAction.WIRE, pin(bench, "dram"), 1 << 8, 0, 0);
		helper.setBlock(BENCH.east(), Content.DISPLAY);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.WIDE_DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "Sv32 board did not start");
		DisplayBlockEntity display = helper.getBlockEntity(BENCH.east(), DisplayBlockEntity.class);
		// First row of the S in the boot message, then the > prompt on the second line.
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(display.pixel(1, 0) != display.pixel(0, 0)
						&& display.pixel(0, 8) != display.pixel(3, 8), "Sv32 prompt missing"))
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void consoleShowsTextAndTypesOnOneConnector(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "sv32");
		Network.issue(player, chip("dram"));
		bench.act(player, BoardAction.PLACE, find(player, Content.CHIP_ITEM), 1, 0, 0);
		bench.act(player, BoardAction.WIRE, pin(bench, "dram"), 1 << 8, 0, 0);
		// Through a cable, with nothing on the keys pin.
		helper.setBlock(BENCH.east(), Content.CABLE);
		BlockPos at = BENCH.east(2);
		helper.setBlock(at, Content.CONSOLE);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.WIDE_DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "Sv32 board did not start");
		ConsoleBlockEntity console = helper.getBlockEntity(at, ConsoleBlockEntity.class);
		var world = helper.absolutePos(at);
		player.snapTo(world.getX() + 0.5, world.getY() + 1, world.getZ() + 0.5);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(console.line(0).equals("Sv32 DRAM ready") && console.line(1).startsWith(">"),
						"no prompt: " + console.line(0) + " / " + console.line(1)))
				.thenExecute(() -> console.type(player, 1L << Keys.A + 7, Keys.A + 7))
				.thenWaitUntil(() -> helper.assertTrue(console.line(1).contains("h"), "no echo: " + console.line(1)))
				.thenExecute(() -> {
					console.type(player, 0, -1);
					var registries = helper.getLevel().registryAccess();
					var copy = (ConsoleBlockEntity) BlockEntity.loadStatic(world, console.getBlockState(), console.saveWithFullMetadata(registries), registries);
					helper.assertTrue(copy.line(1).equals(console.line(1)), "text not saved");
					// Rows from the network must not reach outside the screen.
					copy.patch(31, new int[65]);
					copy.patch(-1, new int[64]);
					copy.patch(Integer.MAX_VALUE, new int[64]);
				})
				.thenSucceed();
	}

	private static void click(GameTestHelper helper, ServerPlayer player, BlockPos at, Direction face, net.minecraft.world.phys.Vec3 offset) {
		BlockPos pos = helper.absolutePos(at);
		var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos).add(offset), face, pos, false);
		player.gameMode.useItemOn(player, helper.getLevel(), player.getMainHandItem(), net.minecraft.world.InteractionHand.MAIN_HAND, hit);
	}

	private static void plug(GameTestHelper helper, ServerPlayer player, Direction port, BlockPos target) {
		Direction facing = helper.getBlockState(BENCH).getValue(CaseBlock.FACING);
		click(helper, player, BENCH, facing.getOpposite(), CaseBlock.port(facing, port.get3DDataValue()));
		click(helper, player, target, Direction.UP, new net.minecraft.world.phys.Vec3(0, 0.5, 0));
	}

	/** Everything through real clicks: the board in, wires from the ports, the power button, and the case moved. */
	@GameTest(maxTicks = 300)
	public void caseRunsABoardOverVirtualWires(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "inverter");
		bench.act(player, BoardAction.CONNECT, Direction.WEST.get3DDataValue(), pin(bench, "a"), 0, 1);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "y"), 0, 4);
		BoardDesign design = bench.design();
		helper.setBlock(BENCH, Blocks.AIR);
		helper.killAllEntities();
		Direction facing = Direction.EAST;
		helper.setBlock(BENCH, Content.CASE.defaultBlockState().setValue(CaseBlock.FACING, facing));
		CaseBlockEntity box = helper.getBlockEntity(BENCH, CaseBlockEntity.class);
		BlockPos lever = new BlockPos(5, 1, 0), lamp = new BlockPos(5, 1, 5), cable = new BlockPos(0, 1, 6);
		helper.setBlock(BENCH.below(2), Blocks.STONE);
		helper.setBlock(lever, Blocks.REDSTONE_BLOCK);
		helper.setBlock(lamp, Content.RGB_LAMP);
		helper.setBlock(cable, Content.CABLE);
		helper.setBlock(cable.east(), Blocks.REDSTONE_LAMP);
		player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, com.semiconductor.world.BoardItem.of(design));
		click(helper, player, BENCH, Direction.UP, new net.minecraft.world.phys.Vec3(0, 0.5, 0));
		player.getInventory().clearContent();
		helper.assertTrue(box.design().equals(design), "the board did not go in");
		plug(helper, player, Direction.WEST, lever);
		plug(helper, player, Direction.EAST, lamp);
		plug(helper, player, Direction.EAST, cable);
		plug(helper, player, Direction.UP, BENCH.below(2));
		helper.assertTrue(box.wires().size() == 3, "wires: " + box.wires());
		click(helper, player, BENCH, facing, net.minecraft.world.phys.Vec3.ZERO);
		helper.assertTrue(box.powered() && helper.getBlockState(BENCH).getValue(CaseBlock.LIT), "the button did not switch it on");
		ItemStack[] dropped = new ItemStack[1];
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 14
						&& helper.getBlockState(cable).getValue(CableBlock.POWER) == 14, "~1 should be 14 at both ends"))
				.thenExecute(() -> helper.assertTrue(helper.getBlockState(cable.east()).getValue(net.minecraft.world.level.block.RedstoneLampBlock.LIT), "vanilla lamp is off"))
				.thenExecute(() -> {
					var registries = helper.getLevel().registryAccess();
					helper.assertTrue(!box.getUpdateTag(registries).contains("state"), "RAM sent to clients");
					var copy = (CaseBlockEntity) BlockEntity.loadStatic(helper.absolutePos(BENCH), box.getBlockState(), box.saveWithFullMetadata(registries), registries);
					helper.assertTrue(copy.wires().equals(box.wires()) && copy.powered() && copy.design().equals(design), "not saved");
					// The input is gone, and so is its wire.
					helper.setBlock(lever, Blocks.AIR);
				})
				.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 15 && box.wires().size() == 2, "~0 should be 15"))
				// The same clicks again take a wire out.
				.thenExecute(() -> plug(helper, player, Direction.EAST, lamp))
				.thenExecute(() -> helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 0 && box.wires().size() == 1, "still connected"))
				.thenExecute(() -> {
					helper.getLevel().destroyBlock(helper.absolutePos(BENCH), true);
					var items = helper.getEntities(net.minecraft.world.entity.EntityTypes.ITEM);
					dropped[0] = items.stream().map(e -> e.getItem()).filter(i -> i.is(Content.CASE_ITEM)).findFirst().orElse(ItemStack.EMPTY);
					helper.assertTrue(items.size() == 1 && design.equals(dropped[0].get(Content.BOARD)), "the board is not in the dropped case");
				})
				.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(cable).getValue(CableBlock.POWER) == 0, "cable still on"))
				.thenExecute(() -> {
					player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, dropped[0].copy());
					click(helper, player, BENCH.below(2), Direction.UP, new net.minecraft.world.phys.Vec3(0, 0.5, 0));
					helper.assertTrue(helper.getBlockEntity(BENCH.below(), CaseBlockEntity.class).design().equals(design), "the board was lost on placing");
					// Sneaking with empty hands: a port lets go of its wires, the front gives the board back.
					BlockPos moved = BENCH.below();
					CaseBlockEntity placed = helper.getBlockEntity(moved, CaseBlockEntity.class);
					Direction front = placed.getBlockState().getValue(CaseBlock.FACING);
					player.getInventory().clearContent();
					var port = CaseBlock.port(front, 2);
					click(helper, player, moved, front.getOpposite(), port);
					click(helper, player, cable, Direction.UP, new net.minecraft.world.phys.Vec3(0, 0.5, 0));
					helper.assertTrue(placed.wires().size() == 1, "not wired again");
					player.setShiftKeyDown(true);
					click(helper, player, moved, front.getOpposite(), port);
					click(helper, player, moved, front, net.minecraft.world.phys.Vec3.ZERO);
					helper.assertTrue(placed.wires().isEmpty() && placed.design().chips().isEmpty(), "not taken apart");
					helper.assertTrue(design.equals(player.getInventory().getItem(find(player, Content.BOARD_ITEM)).get(Content.BOARD)), "no board in hand");
				})
				.thenSucceed();
	}

	/** A powered board with a network chip. */
	private static BoardDesign online(ServerPlayer player, WorkbenchBlockEntity bench) {
		for (int slot = 1; slot <= 2; slot++) {
			Network.issue(player, chip(slot == 1 ? "dram" : "nic"));
			bench.act(player, BoardAction.PLACE, find(player, Content.CHIP_ITEM), slot, 0, 0);
			player.getInventory().clearContent();
			bench.act(player, BoardAction.WIRE, pin(bench, "dram"), slot << 8, 0, 0);
		}
		return bench.design();
	}

	@GameTest(maxTicks = 200)
	public void onlyLanCableJoinsComputers(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		var level = helper.getLevel();
		var internet = com.semiconductor.internet.Internet.of(level.getServer());
		WorkbenchBlockEntity first = bench(helper, player, "sv32");
		BoardDesign design = online(player, first);
		helper.setBlock(BENCH, Blocks.AIR);
		helper.killAllEntities();
		// A bench, a cable, a router, a cable and a case, in a row.
		BlockPos cable = BENCH.east(), router = BENCH.east(2), second = BENCH.east(3), end = BENCH.east(4);
		WorkbenchBlockEntity bench = bench(helper, player, "sv32");
		online(player, bench);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "the first computer did not start");
		helper.setBlock(end, Content.CASE.defaultBlockState().setValue(CaseBlock.FACING, Direction.WEST));
		CaseBlockEntity box = helper.getBlockEntity(end, CaseBlockEntity.class);
		box.install(player, com.semiconductor.world.BoardItem.of(design));
		box.pressPower(player);
		helper.assertTrue(box.powered(), "the case did not start");
		helper.setBlock(router, Content.ROUTER);
		java.util.function.ToIntFunction<BlockPos> count = pos -> internet.count(com.semiconductor.world.Lan.at(level, helper.absolutePos(pos)).keySet());
		helper.startSequence()
				.thenIdle(12)
				.thenExecute(() -> {
					helper.assertTrue(count.applyAsInt(router) == 0, "connected without a cable");
					helper.setBlock(cable, Content.LAN_CABLE);
					helper.setBlock(second, Content.LAN_CABLE);
				})
				.thenIdle(12)
				.thenExecute(() -> {
					helper.assertTrue(count.applyAsInt(router) == 1, "the bench is not connected, or the front of the case is: " + count.applyAsInt(router));
					helper.assertTrue(com.semiconductor.world.Lan.at(level, helper.absolutePos(BENCH)).containsValue(true), "no router");
					helper.assertBlockProperty(second, net.minecraft.world.level.block.PipeBlock.EAST, false);
					helper.setBlock(end, helper.getBlockState(end).setValue(CaseBlock.FACING, Direction.EAST));
				})
				.thenIdle(12)
				.thenExecute(() -> {
					helper.assertBlockProperty(second, net.minecraft.world.level.block.PipeBlock.EAST, true);
					helper.assertTrue(count.applyAsInt(router) == 2, "the case is not connected: " + count.applyAsInt(router));
					helper.assertTrue(count.applyAsInt(BENCH) == 2, "the router does not join its cables");
					// A virtual wire does not take a LAN cable.
					Direction back = Direction.WEST;
					click(helper, player, end, back, CaseBlock.port(back.getOpposite(), Direction.UP.get3DDataValue()));
					click(helper, player, cable, Direction.UP, new net.minecraft.world.phys.Vec3(0, 0.5, 0));
					helper.assertTrue(box.wires().isEmpty(), "a virtual wire holds a LAN cable");
					helper.setBlock(cable, Blocks.AIR);
				})
				.thenIdle(12)
				.thenExecute(() -> helper.assertTrue(count.applyAsInt(router) == 1, "still connected after the cable was cut"))
				// The blocks stay after the test, and these two would go on taking time from the others.
				.thenExecute(() -> {
					helper.setBlock(BENCH, Blocks.AIR);
					helper.setBlock(end, Blocks.AIR);
				})
				.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void ssdBelongsToOneRunningBoard(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "sv32");
		for (int slot = 1; slot <= 3; slot++) {
			Network.issue(player, chip(List.of("dram", "ssd", "nic").get(slot - 1)));
			bench.act(player, BoardAction.PLACE, find(player, Content.CHIP_ITEM), slot, 0, 0);
			player.getInventory().clearContent();
			bench.act(player, BoardAction.WIRE, pin(bench, "dram"), slot << 8, 0, 0);
		}
		Network.issue(player, chip("ssd"));
		ChipSpec other = player.getInventory().getItem(find(player, Content.CHIP_ITEM)).get(Content.CHIP);
		String id = bench.design().chip(2).orElseThrow().disk();
		helper.assertTrue(!id.isEmpty() && !id.equals(other.disk()), "SSDs share their contents");
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "board with an SSD and a network chip did not start");
		// Its network chip is in use, SSD or not.
		var internet = com.semiconductor.internet.Internet.of(helper.getLevel().getServer());
		String nic = bench.design().chip(3).orElseThrow().disk();
		try {
			internet.connect(nic);
			throw helper.assertionException("the network chip is not connected");
		} catch (com.semiconductor.sim.SimException e) {
			// As it should be.
		}
		// A creative copy of the board has the same SSD.
		BlockPos second = BENCH.above(2);
		helper.setBlock(second, Content.PCB_WORKBENCH);
		WorkbenchBlockEntity copy = helper.getBlockEntity(second, WorkbenchBlockEntity.class);
		copy.install(player, com.semiconductor.world.BoardItem.of(bench.design()));
		copy.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(!copy.powered(), "two boards opened one SSD");
		// An id that is not one must not become a path.
		BlockPos third = BENCH.above(4);
		helper.setBlock(third, Content.PCB_WORKBENCH);
		WorkbenchBlockEntity forged = helper.getBlockEntity(third, WorkbenchBlockEntity.class);
		var parts = bench.design();
		forged.install(player, com.semiconductor.world.BoardItem.of(new BoardDesign(parts.chips().stream()
				.map(c -> c.slot() == 2 ? new BoardDesign.Placed(2, c.spec().withDisk("../../level")) : c).toList(), parts.wires(), parts.connectors())));
		forged.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(!forged.powered(), "a forged SSD id was accepted");
		helper.startSequence()
				.thenIdle(10)
				.thenExecute(() -> {
					// As when the chunk unloads: the state stays with the block, the file is free again.
					bench.setRemoved();
					var tag = bench.saveWithFullMetadata(helper.getLevel().registryAccess());
					helper.assertTrue(tag.getLongArray("state").isPresent() && tag.getLongArray("ssd").isPresent(), "state lost: " + tag.keySet());
					copy.act(player, BoardAction.POWER, 1, 0, 0, 0);
					helper.assertTrue(copy.powered(), "the SSD or network chip was not released");
					helper.setBlock(second, Blocks.AIR);
					bench.clearRemoved();
				})
				.thenIdle(5)
				.thenExecute(() -> helper.assertTrue(bench.powered(), "the board did not come back"))
				.thenSucceed();
	}

	/** Chips run in real time beside the ticks, which are short here, so waiting for one may take many. */
	@GameTest(maxTicks = 1000)
	public void rv32FirmwareDrivesDisplayAndRedstone(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "rv32");
		helper.setBlock(BENCH.east(), Content.DISPLAY);
		helper.setBlock(BENCH.west(), Blocks.REDSTONE_BLOCK);
		bench.act(player, BoardAction.CONNECT, Direction.WEST.get3DDataValue(), pin(bench, "gpio_in"), 0, 4);
		bench.act(player, BoardAction.CONNECT, Direction.NORTH.get3DDataValue(), pin(bench, "gpio_out"), 0, 4);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.WIDE_DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "RV32IM board did not start");
		DisplayBlockEntity display = helper.getBlockEntity(BENCH.east(), DisplayBlockEntity.class);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.NORTH) == 15
						&& display.pixel(31, 6) == 0x1f0655, "firmware output missing"))
				.thenExecute(() -> helper.setBlock(BENCH.west(), Blocks.AIR))
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.NORTH) == 0, "firmware input did not update"))
				.thenExecute(() -> {
					var registries = helper.getLevel().registryAccess();
					var tag = bench.saveWithFullMetadata(registries);
					long[] state = tag.getLongArray("state").orElseThrow();
					// Mark pixel (31, 6) in the saved RAM. The firmware never repaints after its
					// first pass, so the mark only shows up if the reloaded CPU resumes.
					int word = 0xc0000 / 4 + 256 * 6 + 31;
					// The CPU's state is 33 header words, then each page as its number and 8192 pairs of words.
					int at = 33;
					while (state[at] != word >>> 14) at += 8193;
					at += 1 + (word & 16383) / 2;
					int shift = (word & 1) * 32;
					state[at] = state[at] & ~(0xffffffffL << shift) | 0xabcdefL << shift;
					tag.putLongArray("state", state);
					helper.getLevel().setBlockEntity(BlockEntity.loadStatic(helper.absolutePos(BENCH), bench.getBlockState(), tag, registries));
				})
				.thenWaitUntil(() -> helper.assertTrue(display.pixel(31, 6) == 0xabcdef, "CPU did not resume from the saved state"))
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
	public void cableCarriesTheSignal(GameTestHelper helper) {
		BlockPos start = BENCH;
		for (int i = 0; i < 3; i++) {
			helper.setBlock(start.east(i), Content.CABLE);
		}
		BlockPos source = start.west();
		BlockPos lamp = start.east(3);
		BlockPos dust = start.east(2).south();
		helper.setBlock(dust.below(), Blocks.STONE);
		helper.setBlock(dust, Blocks.REDSTONE_WIRE);
		helper.setBlock(lamp, Content.RGB_LAMP);
		helper.setBlock(source, Blocks.REDSTONE_BLOCK);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 15, "no full signal at the far end"))
				.thenExecute(() -> helper.setBlock(source, Blocks.AIR))
				// Dust fed by the cable must not keep the cable alive.
				.thenWaitUntil(() -> helper.assertTrue(helper.getBlockState(lamp).getValue(RgbLampBlock.POWER) == 0, "the cable latched"))
				.thenSucceed();
	}

	@GameTest
	public void chipDrawsThroughACable(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "screen");
		helper.setBlock(BENCH.east(), Content.CABLE);
		helper.setBlock(BENCH.east(2), Content.CABLE);
		helper.setBlock(BENCH.east(3), Content.DISPLAY);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		DisplayBlockEntity display = helper.getBlockEntity(BENCH.east(3), DisplayBlockEntity.class);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue((display.pixel(31, 31) >> 8 & 255) == 248, "picture not drawn"))
				.thenSucceed();
	}

	@GameTest
	public void displaysJoinIntoAPanel(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "screen");
		// A 2 by 2 panel beside the workbench, facing north, so it reads from east to west.
		BlockPos low = BENCH.east();
		for (int x = 0; x < 2; x++) {
			for (int y = 0; y < 2; y++) {
				helper.setBlock(low.east(x).above(y), Content.DISPLAY);
			}
		}
		DisplayBlock.select(player, helper.getLevel(), helper.absolutePos(low));
		DisplayBlock.select(player, helper.getLevel(), helper.absolutePos(low.east().above()));
		DisplayBlockEntity near = helper.getBlockEntity(low, DisplayBlockEntity.class);
		DisplayBlockEntity topLeft = helper.getBlockEntity(low.east().above(), DisplayBlockEntity.class);
		helper.assertTrue(near.cols() == 2 && near.rows() == 2 && near.col() == 1 && near.row() == 1, "not joined");
		helper.assertTrue(near.screen() == topLeft, "wrong top left");
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue((topLeft.pixel(63, 63) >> 8 & 255) == 248, "picture not drawn on the panel"))
				.thenExecute(() -> {
					helper.setBlock(low.east(), Blocks.AIR);
					helper.assertTrue(near.cols() == 1 && topLeft.cols() == 1 && near.screen() == near, "panel survived a missing block");
				})
				.thenSucceed();
	}

	@GameTest
	public void wideChipFillsAPanelPixelByPixel(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "wide");
		BlockPos low = BENCH.east();
		for (int x = 0; x < 2; x++) {
			for (int y = 0; y < 2; y++) {
				helper.setBlock(low.east(x).above(y), Content.DISPLAY);
			}
		}
		DisplayBlock.select(player, helper.getLevel(), helper.absolutePos(low));
		DisplayBlock.select(player, helper.getLevel(), helper.absolutePos(low.east().above()));
		DisplayBlockEntity screen = helper.getBlockEntity(low, DisplayBlockEntity.class).screen();
		helper.assertTrue(screen.width() == 64 && screen.height() == 64, "wrong resolution");
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "screen"), 0, BoardDesign.WIDE_DISPLAY_WIDTH);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(screen.pixel(63, 62) == 0x3F3E07 && screen.pixel(1, 0) == 0x010007, "not drawn 1:1"))
				.thenSucceed();
	}

	/** Many ticks, as above. */
	@GameTest(maxTicks = 1000)
	public void chipReadsTheKeyboard(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		WorkbenchBlockEntity bench = bench(helper, player, "keys");
		// One keyboard on a cable beside the workbench.
		helper.setBlock(BENCH.west(), Content.CABLE);
		helper.setBlock(BENCH.west(2), Content.KEYBOARD);
		int west = Direction.WEST.get3DDataValue();
		bench.act(player, BoardAction.CONNECT, west, pin(bench, "keys"), 0, BoardDesign.KEYS_WIDTH);
		bench.act(player, BoardAction.CONNECT, Direction.NORTH.get3DDataValue(), pin(bench, "key"), 0, BoardDesign.KEY_WIDTH);
		bench.act(player, BoardAction.CONNECT, Direction.EAST.get3DDataValue(), pin(bench, "arrows"), 0, 4);
		bench.act(player, BoardAction.POWER, 1, 0, 0, 0);
		helper.assertTrue(bench.powered(), "board did not start");
		KeyboardBlockEntity keyboard = helper.getBlockEntity(BENCH.west(2), KeyboardBlockEntity.class);
		var at = helper.absolutePos(BENCH.west(2));
		player.snapTo(at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5);
		keyboard.type(player, 1L << Keys.UP | 1L << Keys.RIGHT, Keys.UP);
		helper.assertTrue(keyboard.keys() == (1L << Keys.UP | 1L << Keys.RIGHT), "keys not held");
		helper.assertTrue(keyboard.key() == (0x100 | 0x80), "wrong character " + keyboard.key());
		helper.startSequence()
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.EAST) == 0b1001, "chip does not see the arrows"))
				.thenExecute(() -> keyboard.type(player, 0, -1))
				.thenWaitUntil(() -> helper.assertTrue(bench.signal(Direction.EAST) == 0, "keys stick"))
				.thenExecute(() -> {
					keyboard.type(player, 1L << Keys.UP, Keys.UP);
					// Walking away lets go of the keys.
					player.snapTo(at.getX() + 100, at.getY(), at.getZ());
					helper.assertTrue(keyboard.keys() >= 0, "unreachable");
				})
				.thenIdle(3)
				.thenExecute(() -> helper.assertTrue(keyboard.keys() == 0, "keys held by an absent player"))
				.thenSucceed();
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
