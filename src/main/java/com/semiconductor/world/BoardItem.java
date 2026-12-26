package com.semiconductor.world;

import java.util.function.Consumer;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import com.semiconductor.board.BoardDesign;

/** A finished board; use it on an empty workbench or case to run it. */
public class BoardItem extends Item {
	public BoardItem(Properties properties) {
		super(properties);
	}

	public static ItemStack of(BoardDesign design) {
		ItemStack stack = new ItemStack(Content.BOARD_ITEM);
		stack.set(Content.BOARD, design);
		return stack;
	}

	@Override
	@SuppressWarnings("deprecation")
	public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display, Consumer<Component> lines, TooltipFlag flag) {
		listChips(stack, lines);
	}

	static void listChips(ItemStack stack, Consumer<Component> lines) {
		BoardDesign design = stack.get(Content.BOARD);
		if (design != null) {
			design.chips().forEach(c -> lines.accept(Component.literal(c.spec().name()).withStyle(ChatFormatting.GRAY)));
		}
	}
}
