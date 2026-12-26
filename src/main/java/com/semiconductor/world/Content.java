package com.semiconductor.world;

import java.util.Set;
import java.util.function.Function;

import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;

import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.network.codec.ByteBufCodecs;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.chip.ChipSpec;

public final class Content {
	public static final DataComponentType<ChipSpec> CHIP = component("chip", DataComponentType.<ChipSpec>builder()
			.persistent(ChipSpec.CODEC)
			.networkSynchronized(ByteBufCodecs.fromCodecWithRegistries(ChipSpec.CODEC)));
	public static final DataComponentType<BoardDesign> BOARD = component("board", DataComponentType.<BoardDesign>builder()
			.persistent(BoardDesign.CODEC)
			.networkSynchronized(ByteBufCodecs.fromCodecWithRegistries(BoardDesign.CODEC)));

	public static final Block DESIGN_TERMINAL = block("design_terminal", DesignTerminalBlock::new);
	public static final Block PCB_WORKBENCH = block("pcb_workbench", WorkbenchBlock::new);

	public static final Block DISPLAY = block("display", DisplayBlock::new);
	public static final Block RGB_LAMP = block("rgb_lamp", p -> new RgbLampBlock(p.lightLevel(s -> s.getValue(RgbLampBlock.POWER))));

	public static final Block CABLE = block("cable", CableBlock::new);
	public static final Item CABLE_ITEM = blockItem("cable", CABLE);

	public static final Block LAN_CABLE = block("lan_cable", LanCableBlock::new);
	public static final Item LAN_CABLE_ITEM = blockItem("lan_cable", LAN_CABLE);
	public static final Block ROUTER = block("router", RouterBlock::new);
	public static final Item ROUTER_ITEM = blockItem("router", ROUTER);

	public static final Block KEYBOARD = block("keyboard", KeyboardBlock::new);
	public static final Item KEYBOARD_ITEM = blockItem("keyboard", KEYBOARD);
	public static final BlockEntityType<KeyboardBlockEntity> KEYBOARD_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("keyboard"),
			new BlockEntityType<>(KeyboardBlockEntity::new, Set.of(KEYBOARD)));

	public static final Block CONSOLE = block("console", ConsoleBlock::new);
	public static final Item CONSOLE_ITEM = blockItem("console", CONSOLE);
	public static final BlockEntityType<ConsoleBlockEntity> CONSOLE_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("console"),
			new BlockEntityType<>(ConsoleBlockEntity::new, Set.of(CONSOLE)));

	public static final Block CASE = block("case", CaseBlock::new);
	public static final Item CASE_ITEM = item("case", p -> new CaseItem(CASE, p), new Item.Properties().useBlockDescriptionPrefix());
	public static final BlockEntityType<CaseBlockEntity> CASE_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("case"),
			new BlockEntityType<>(CaseBlockEntity::new, Set.of(CASE)));

	public static final Item DISPLAY_ITEM = blockItem("display", DISPLAY);
	public static final Item RGB_LAMP_ITEM = blockItem("rgb_lamp", RGB_LAMP);
	public static final Item DESIGN_TERMINAL_ITEM = blockItem("design_terminal", DESIGN_TERMINAL);
	public static final Item PCB_WORKBENCH_ITEM = blockItem("pcb_workbench", PCB_WORKBENCH);
	public static final Item CHIP_ITEM = item("chip", ChipItem::new, new Item.Properties().stacksTo(16));
	public static final Item BOARD_ITEM = item("circuit_board", BoardItem::new, new Item.Properties().stacksTo(1));

	public static final BlockEntityType<WorkbenchBlockEntity> WORKBENCH_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("pcb_workbench"),
			new BlockEntityType<>(WorkbenchBlockEntity::new, Set.of(PCB_WORKBENCH)));

	public static final BlockEntityType<DisplayBlockEntity> DISPLAY_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("display"),
			new BlockEntityType<>(DisplayBlockEntity::new, Set.of(DISPLAY)));
	public static final BlockEntityType<RgbLampBlockEntity> RGB_LAMP_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, SemiconductorMod.id("rgb_lamp"),
			new BlockEntityType<>(RgbLampBlockEntity::new, Set.of(RGB_LAMP)));

	private Content() {
	}

	private static <T> DataComponentType<T> component(String name, DataComponentType.Builder<T> builder) {
		return Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, SemiconductorMod.id(name), builder.build());
	}

	private static Block block(String name, Function<BlockBehaviour.Properties, Block> factory) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, SemiconductorMod.id(name));
		return Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(BlockBehaviour.Properties.of().strength(1.5f, 6.0f).setId(key)));
	}

	private static Item item(String name, Function<Item.Properties, Item> factory, Item.Properties properties) {
		ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, SemiconductorMod.id(name));
		return Registry.register(BuiltInRegistries.ITEM, key, factory.apply(properties.setId(key)));
	}

	private static Item blockItem(String name, Block block) {
		return item(name, p -> new BlockItem(block, p), new Item.Properties().useBlockDescriptionPrefix());
	}

	public static void register() {
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.REDSTONE_BLOCKS).register(output -> {
			output.accept(DESIGN_TERMINAL_ITEM);
			output.accept(PCB_WORKBENCH_ITEM);
			output.accept(CASE_ITEM);
			output.accept(DISPLAY_ITEM);
			output.accept(RGB_LAMP_ITEM);
			output.accept(CABLE_ITEM);
			output.accept(KEYBOARD_ITEM);
			output.accept(CONSOLE_ITEM);
			output.accept(LAN_CABLE_ITEM);
			output.accept(ROUTER_ITEM);
		});
	}
}
