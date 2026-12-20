package com.semiconductor.client;

import java.util.ArrayList;
import java.util.List;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.Problem;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.net.BoardAction;
import com.semiconductor.net.Payloads;
import com.semiconductor.world.Content;

/**
 * The PCB editor. Drag a chip from the list into a slot, then drag from pin to
 * pin or from a pin to a face connector. Right click removes.
 */
public class BoardScreen extends Screen {
	private static final int WIDTH = 372;
	private static final int HEIGHT = 222;
	private static final int LIST_WIDTH = 80;
	private static final int SLOT_WIDTH = 70;
	private static final int SLOT_HEIGHT = 62;
	private static final int PIN = 5;
	private static final String[] SIDES = {"down", "up", "north", "south", "west", "east"};
	private static final int[] WIRE_COLORS = {0xFFFFD54F, 0xFF4FC3F7, 0xFFFF8A65, 0xFF81C784, 0xFFBA68C8, 0xFFE0E0E0};

	private Payloads.BoardView view;
	private Button power;
	/** A chip from the inventory or a pin being dragged; -1 if neither. */
	private int draggedSlot = -1;
	private BoardDesign.PinRef draggedPin;

	public BoardScreen(Payloads.BoardView view) {
		super(Component.translatable("block.semiconductor.pcb_workbench"));
		this.view = view;
	}

	public BlockPos pos() {
		return view.pos();
	}

	public void update(Payloads.BoardView next) {
		view = next;
		if (power != null) {
			power.setMessage(powerLabel());
		}
	}

	private int left() {
		return (width - WIDTH) / 2;
	}

	private int top() {
		return (height - HEIGHT) / 2;
	}

	private Component powerLabel() {
		return Component.translatable(view.powered() ? "screen.semiconductor.board.power_off" : "screen.semiconductor.board.power_on");
	}

	private void send(BoardAction action, int... args) {
		int[] a = new int[4];
		System.arraycopy(args, 0, a, 0, args.length);
		ClientPlayNetworking.send(new Payloads.Edit(view.pos(), action.ordinal(), a[0], a[1], a[2], a[3]));
	}

	private static int code(BoardDesign.PinRef ref) {
		return ref.slot() << 8 | ref.pin();
	}

	@Override
	protected void init() {
		int y = top() + HEIGHT - 20;
		power = addRenderableWidget(Button.builder(powerLabel(), b -> send(BoardAction.POWER, view.powered() ? 0 : 1))
				.bounds(left(), y, LIST_WIDTH, 20).build());
		addRenderableWidget(Button.builder(Component.translatable("screen.semiconductor.board.eject"), b -> send(BoardAction.EJECT))
				.bounds(left() + WIDTH - 80, y, 80, 20).build());
	}

	/** Inventory slots that hold a chip. */
	private List<Integer> chipItems() {
		List<Integer> slots = new ArrayList<>();
		Inventory inventory = minecraft.player.getInventory();
		for (int i = 0; i < inventory.getContainerSize() && slots.size() < 9; i++) {
			if (inventory.getItem(i).has(Content.CHIP)) {
				slots.add(i);
			}
		}
		return slots;
	}

	private int slotX(int slot) {
		return left() + LIST_WIDTH + 8 + (slot % 4) * (SLOT_WIDTH + 3);
	}

	private int slotY(int slot) {
		return top() + 14 + (slot / 4) * (SLOT_HEIGHT + 4);
	}

	private int sideX(int side) {
		return left() + LIST_WIDTH + 8 + (side % 3) * 97;
	}

	private int sideY(int side) {
		return top() + 148 + (side / 3) * 14;
	}

	/** Top left corner of a pin: inputs on the left edge, outputs on the right. */
	private int[] pinPosition(BoardDesign.PinRef ref) {
		ChipSpec spec = view.design().chip(ref.slot()).orElseThrow();
		boolean input = spec.pins().get(ref.pin()).input();
		int index = 0;
		for (int i = 0; i < ref.pin(); i++) {
			if (spec.pins().get(i).input() == input) {
				index++;
			}
		}
		int column = index / 8;
		int x = input ? slotX(ref.slot()) + 1 + column * (PIN + 1) : slotX(ref.slot()) + SLOT_WIDTH - PIN - 1 - column * (PIN + 1);
		return new int[] {x, slotY(ref.slot()) + 12 + (index % 8) * (PIN + 1)};
	}

	private BoardDesign.PinRef pinAt(double x, double y) {
		for (BoardDesign.Placed placed : view.design().chips()) {
			for (int i = 0; i < placed.spec().pins().size(); i++) {
				BoardDesign.PinRef ref = new BoardDesign.PinRef(placed.slot(), i);
				int[] p = pinPosition(ref);
				if (x >= p[0] && x < p[0] + PIN + 1 && y >= p[1] && y < p[1] + PIN + 1) {
					return ref;
				}
			}
		}
		return null;
	}

	private int slotAt(double x, double y) {
		for (int slot = 0; slot < BoardDesign.SLOTS; slot++) {
			if (x >= slotX(slot) && x < slotX(slot) + SLOT_WIDTH && y >= slotY(slot) && y < slotY(slot) + SLOT_HEIGHT) {
				return slot;
			}
		}
		return -1;
	}

	private int sideAt(double x, double y) {
		for (int side = 0; side < BoardDesign.SIDES; side++) {
			if (x >= sideX(side) && x < sideX(side) + 94 && y >= sideY(side) && y < sideY(side) + 12) {
				return side;
			}
		}
		return -1;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double x = event.x();
		double y = event.y();
		BoardDesign.PinRef pin = pinAt(x, y);
		int side = sideAt(x, y);
		int slot = slotAt(x, y);
		if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
			if (pin != null) {
				send(BoardAction.UNPIN, code(pin));
			} else if (side >= 0) {
				send(BoardAction.DISCONNECT, side);
			} else if (slot >= 0) {
				send(BoardAction.REMOVE, slot);
			}
			return true;
		}
		if (pin != null) {
			draggedPin = pin;
			return true;
		}
		if (side >= 0) {
			cycle(side);
			return true;
		}
		List<Integer> chips = chipItems();
		int row = (int) ((y - (top() + 14)) / 14);
		if (x >= left() && x < left() + LIST_WIDTH && y >= top() + 14 && row < chips.size()) {
			draggedSlot = chips.get(row);
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		double x = event.x();
		double y = event.y();
		if (draggedSlot >= 0) {
			int slot = slotAt(x, y);
			if (slot >= 0) {
				send(BoardAction.PLACE, draggedSlot, slot);
			}
			draggedSlot = -1;
			return true;
		}
		if (draggedPin != null) {
			BoardDesign.PinRef from = draggedPin;
			draggedPin = null;
			BoardDesign.PinRef to = pinAt(x, y);
			int side = sideAt(x, y);
			ChipSpec.Pin pin = view.design().pin(from).orElse(null);
			if (to != null && !to.equals(from)) {
				send(BoardAction.WIRE, code(from), code(to));
			} else if (side >= 0 && pin != null) {
				boolean whole = BoardDesign.isDisplay(pin.width()) && !pin.input() || BoardDesign.isKeyboard(pin.width()) && pin.input();
				int width = whole ? pin.width() : pin.width() >= 4 ? 4 : 1;
				send(BoardAction.CONNECT, side, code(from), 0, width);
			}
			return true;
		}
		return super.mouseReleased(event);
	}

	/** Clicking a connector walks through the bit ranges of its pin. */
	private void cycle(int side) {
		view.design().connector(side).ifPresent(c -> {
			ChipSpec.Pin pin = view.design().pin(c.pin()).orElse(null);
			if (pin == null) {
				return;
			}
			boolean screen = BoardDesign.isDisplay(pin.width()) && !pin.input()
					|| BoardDesign.isKeyboard(pin.width()) && pin.input();
			int bit = c.bit() + c.width();
			int width = c.width();
			if (width > 4) {
				bit = 0;
				width = 1;
			} else if (bit + width > pin.width()) {
				bit = 0;
				// After the last range: one bit, four bits and, if it fits, the screen.
				if (width == 4 && screen) {
					width = pin.width();
				} else {
					width = width == 4 || pin.width() < 4 ? 1 : 4;
				}
			}
			send(BoardAction.CONNECT, side, code(c.pin()), bit, width);
		});
	}

	private void line(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2, int color) {
		int middle = (x1 + x2) / 2;
		graphics.fill(Math.min(x1, middle), y1, Math.max(x1, middle) + 1, y1 + 1, color);
		graphics.fill(middle, Math.min(y1, y2), middle + 1, Math.max(y1, y2) + 1, color);
		graphics.fill(Math.min(middle, x2), y2, Math.max(middle, x2) + 1, y2 + 1, color);
	}

	private String fit(String text, int space) {
		return font.width(text) <= space ? text : font.plainSubstrByWidth(text, space - font.width("…")) + "…";
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		graphics.fill(left() - 6, top() - 6, left() + WIDTH + 6, top() + HEIGHT + 6, 0xE0101418);
		super.extractRenderState(graphics);
		int mouseX = graphics.mouseX();
		int mouseY = graphics.mouseY();
		BoardDesign design = view.design();
		graphics.text(font, title, left(), top(), 0xFFFFFFFF);

		List<Integer> chips = chipItems();
		for (int row = 0; row < chips.size(); row++) {
			ItemStack stack = minecraft.player.getInventory().getItem(chips.get(row));
			ChipSpec spec = stack.get(Content.CHIP);
			int y = top() + 14 + row * 14;
			graphics.fill(left(), y, left() + LIST_WIDTH, y + 13, 0xFF263238);
			graphics.text(font, fit(spec.name(), LIST_WIDTH - 6), left() + 3, y + 3, 0xFFFFFFFF);
		}
		if (chips.isEmpty()) {
			graphics.textWithWordWrap(font, Component.translatable("screen.semiconductor.board.no_chips"), left(), top() + 16, LIST_WIDTH, 0xFF808080);
		}

		for (int slot = 0; slot < BoardDesign.SLOTS; slot++) {
			int x = slotX(slot);
			int y = slotY(slot);
			ChipSpec spec = design.chip(slot).orElse(null);
			graphics.fill(x, y, x + SLOT_WIDTH, y + SLOT_HEIGHT, spec == null ? 0xFF14361F : 0xFF212121);
			graphics.outline(x, y, SLOT_WIDTH, SLOT_HEIGHT, 0xFF2E7D32);
			if (spec != null) {
				graphics.text(font, fit(spec.name(), SLOT_WIDTH - 4), x + 2, y + 2, 0xFFFFFFFF);
			}
		}

		int color = 0;
		for (BoardDesign.Wire wire : design.wires()) {
			if (design.pin(wire.a()).isEmpty() || design.pin(wire.b()).isEmpty()) {
				continue;
			}
			int[] a = pinPosition(wire.a());
			int[] b = pinPosition(wire.b());
			line(graphics, a[0] + PIN / 2, a[1] + PIN / 2, b[0] + PIN / 2, b[1] + PIN / 2, WIRE_COLORS[color++ % WIRE_COLORS.length]);
		}

		for (BoardDesign.Placed placed : design.chips()) {
			for (int i = 0; i < placed.spec().pins().size(); i++) {
				int[] p = pinPosition(new BoardDesign.PinRef(placed.slot(), i));
				ChipSpec.Pin pin = placed.spec().pins().get(i);
				graphics.fill(p[0], p[1], p[0] + PIN, p[1] + PIN, pin.clock() ? 0xFF757575 : pin.input() ? 0xFF42A5F5 : 0xFFFFA726);
			}
		}

		for (int side = 0; side < BoardDesign.SIDES; side++) {
			int x = sideX(side);
			int y = sideY(side);
			var connector = design.connector(side).orElse(null);
			graphics.fill(x, y, x + 94, y + 12, connector == null ? 0xFF37474F : 0xFF5D4037);
			String label = Component.translatable("screen.semiconductor.side." + SIDES[side]).getString();
			if (connector != null) {
				String pin = design.pin(connector.pin()).map(ChipSpec.Pin::name).orElse("?");
				String bits = BoardDesign.isDisplay(connector.width()) ? " ▦" : BoardDesign.isKeyboard(connector.width()) ? " ⌨" : connector.width() == 1 ? "[" + connector.bit() + "]" : "[" + (connector.bit() + 3) + ":" + connector.bit() + "]";
				label += " " + (connector.pin().slot() + 1) + "." + pin + bits;
			}
			graphics.text(font, fit(label, 90), x + 2, y + 2, 0xFFFFFFFF);
		}

		int y = top() + 178;
		List<Problem> problems = view.problems();
		for (int i = 0; i < Math.min(2, problems.size()); i++) {
			Problem problem = problems.get(i);
			Component text = Component.translatable("drc.semiconductor." + problem.key(), problem.where());
			graphics.text(font, fit(text.getString(), WIDTH - 90), left() + 88, y + i * 10, problem.error() ? 0xFFFF6E6E : 0xFFFFD54F);
		}
		if (problems.size() > 2) {
			graphics.text(font, "+" + (problems.size() - 2), left() + WIDTH - 14, y + 10, 0xFFB0B0B0);
		}
		Component help = Component.translatable("screen.semiconductor.board.help");
		graphics.text(font, help, left() + WIDTH - font.width(help), top(), 0xFF707070);

		if (draggedPin != null && design.pin(draggedPin).isPresent()) {
			int[] p = pinPosition(draggedPin);
			line(graphics, p[0] + PIN / 2, p[1] + PIN / 2, mouseX, mouseY, 0xFFFFFFFF);
		}
		if (draggedSlot >= 0) {
			graphics.item(minecraft.player.getInventory().getItem(draggedSlot), mouseX - 8, mouseY - 8);
		}
		BoardDesign.PinRef hovered = pinAt(mouseX, mouseY);
		if (hovered != null) {
			ChipSpec.Pin pin = design.pin(hovered).orElseThrow();
			String width = pin.width() > 1 ? "[" + (pin.width() - 1) + ":0]" : "";
			graphics.setTooltipForNextFrame(Component.literal(pin.name() + width + (pin.clock() ? " (CLK)" : "")), mouseX, mouseY);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
