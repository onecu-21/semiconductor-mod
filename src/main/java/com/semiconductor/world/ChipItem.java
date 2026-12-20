package com.semiconductor.world;

import java.util.function.Consumer;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import com.semiconductor.chip.ChipSpec;

/** A packaged chip. */
public class ChipItem extends Item {
	public ChipItem(Properties properties) {
		super(properties);
	}

	public static ItemStack of(ChipSpec spec) {
		ItemStack stack = new ItemStack(Content.CHIP_ITEM);
		stack.set(Content.CHIP, spec);
		return stack;
	}

	@Override
	public Component getName(ItemStack stack) {
		ChipSpec spec = stack.get(Content.CHIP);
		return spec == null ? super.getName(stack) : Component.translatable("item.semiconductor.chip.named", spec.name());
	}

	@Override
	@SuppressWarnings("deprecation")
	public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display, Consumer<Component> lines, TooltipFlag flag) {
		ChipSpec spec = stack.get(Content.CHIP);
		if (spec == null) {
			return;
		}
		lines.accept(Component.literal(spec.process() + " · " + spec.chipPackage()).withStyle(ChatFormatting.GRAY));
		lines.accept(Component.translatable("tooltip.semiconductor.spec", spec.cells(), spec.area()).withStyle(ChatFormatting.GRAY));
		lines.accept(Component.translatable("tooltip.semiconductor.clock", spec.cyclesPerTick(), spec.cyclesPerTick() * 100 / com.semiconductor.chip.ChipFile.MAX_CYCLES).withStyle(ChatFormatting.GRAY));
		for (ChipSpec.Pin pin : spec.pins()) {
			String width = pin.width() > 1 ? "[" + (pin.width() - 1) + ":0]" : "";
			lines.accept(Component.literal((pin.clock() ? "⏲ " : pin.input() ? "→ " : "← ") + pin.name() + width).withStyle(ChatFormatting.DARK_GRAY));
		}
	}
}
