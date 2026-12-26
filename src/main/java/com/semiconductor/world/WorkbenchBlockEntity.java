package com.semiconductor.world;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;

import com.mojang.serialization.Codec;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.Board;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.Drc;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.internet.Internet;
import com.semiconductor.net.BoardAction;
import com.semiconductor.net.Payloads;
import com.semiconductor.sim.Disk;
import com.semiconductor.sim.SimException;

public class WorkbenchBlockEntity extends BlockEntity {
	protected BoardDesign design = BoardDesign.EMPTY;
	private boolean powered;
	private long[] savedState;
	/** What was on the SSDs when that state was saved. */
	private long[] savedStamps;
	private Simulation simulation;
	/** Redstone level on each face, indexed by {@link Direction#get3DDataValue}. */
	protected final int[] signals = new int[BoardDesign.SIDES];

	public WorkbenchBlockEntity(BlockPos pos, BlockState state) {
		this(Content.WORKBENCH_ENTITY, pos, state);
	}

	protected WorkbenchBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	/** Where the devices on a connector are. All of these are loaded. */
	protected List<BlockPos> targets(int side) {
		return List.of(worldPosition.relative(Direction.from3DDataValue(side)));
	}

	/** The redstone level that comes in on a connector. */
	protected int received(int side) {
		Direction direction = Direction.from3DDataValue(side);
		return level.getSignal(worldPosition.relative(direction), direction);
	}

	/** Called when {@link #signals} has changed. */
	protected void sendSignals() {
		level.updateNeighborsAt(worldPosition, getBlockState().getBlock(), null);
	}

	protected void powerChanged() {
	}

	public BoardDesign design() {
		return design;
	}

	public boolean powered() {
		return powered;
	}

	public int signal(Direction side) {
		return signals[side.get3DDataValue()];
	}

	/** Handles an edit from the screen. Every argument is untrusted. */
	public void act(ServerPlayer player, BoardAction action, int a, int b, int c, int d) {
		BoardDesign before = design;
		switch (action) {
			case PLACE -> place(player, a, b);
			case REMOVE -> remove(player, a);
			case WIRE -> design = design.withWire(pin(a), pin(b));
			case UNPIN -> design = design.withoutPin(pin(a));
			case CONNECT -> {
				ChipSpec.Pin pin = design.pin(pin(b)).orElse(null);
				if (a >= 0 && a < BoardDesign.SIDES && pin != null && !pin.clock() && (d == 1 || d == 4 || BoardDesign.isDisplay(d) && !pin.input() || BoardDesign.isKeyboard(d) && pin.input()) && c >= 0 && c + d <= pin.width()) {
					design = design.withConnector(a, new BoardDesign.Connector(a, pin(b), c, d));
				}
			}
			case DISCONNECT -> {
				if (a >= 0 && a < BoardDesign.SIDES) {
					design = design.withConnector(a, null);
				}
			}
			case POWER -> {
				if (a != 0) {
					powerOn(player);
				} else {
					powerOff();
				}
			}
			case EJECT -> eject(player);
		}
		if (design != before) {
			// An edited board starts over.
			powerOff();
			setChanged();
		}
		show(player, false);
	}

	/** Pins travel as {@code slot << 8 | index}. */
	private static BoardDesign.PinRef pin(int code) {
		return new BoardDesign.PinRef(code >> 8, code & 255);
	}

	private void place(ServerPlayer player, int inventorySlot, int slot) {
		Inventory inventory = player.getInventory();
		if (slot < 0 || slot >= BoardDesign.SLOTS || design.chip(slot).isPresent()
				|| inventorySlot < 0 || inventorySlot >= inventory.getContainerSize()) {
			return;
		}
		ItemStack stack = inventory.getItem(inventorySlot);
		ChipSpec spec = stack.get(Content.CHIP);
		if (spec == null) {
			return;
		}
		design = design.withChip(slot, spec);
		if (!player.hasInfiniteMaterials()) {
			stack.shrink(1);
		}
	}

	private void remove(ServerPlayer player, int slot) {
		design.chip(slot).ifPresent(spec -> {
			design = design.withoutChip(slot);
			if (!player.hasInfiniteMaterials()) {
				give(player, ChipItem.of(spec));
			}
		});
	}

	static void give(ServerPlayer player, ItemStack stack) {
		player.getInventory().placeItemBackInInventory(stack, Prediction.SERVER_ONLY);
	}

	protected void eject(ServerPlayer player) {
		if (!design.chips().isEmpty()) {
			give(player, BoardItem.of(design));
			design = BoardDesign.EMPTY;
		}
	}

	public void install(ServerPlayer player, ItemStack stack) {
		BoardDesign board = stack.get(Content.BOARD);
		if (board == null || !stack.is(Content.BOARD_ITEM)) {
			return;
		}
		if (!design.chips().isEmpty()) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.occupied"));
			return;
		}
		powerOff();
		design = board;
		if (!player.hasInfiniteMaterials()) {
			stack.shrink(1);
		}
		setChanged();
		player.sendOverlayMessage(Component.translatable("message.semiconductor.installed"));
	}

	private Board link() {
		ChipLibrary library = ChipLibrary.of(((ServerLevel) level).getServer());
		return Board.link(design, library::get, (spec, bytes) -> {
			// The id comes with the item, so it must not name any other file.
			if (!spec.disk().matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
				throw new SimException("this SSD has no contents; fabricate it again");
			}
			return Disk.open(((ServerLevel) level).getServer().getWorldPath(LevelResource.ROOT)
					.resolve("semiconductor").resolve("disks").resolve(spec.disk() + ".img"), bytes);
		}, spec -> Internet.of(((ServerLevel) level).getServer()).connect(spec.disk()));
	}

	protected void powerOn(ServerPlayer player) {
		if (powered) {
			return;
		}
		try {
			simulation = new Simulation(link());
			powered = true;
			setChanged();
			powerChanged();
		} catch (SimException e) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.error", e.getMessage()));
		}
	}

	protected void powerOff() {
		if (simulation != null) {
			simulation.board.close();
		}
		simulation = null;
		savedState = null;
		savedStamps = null;
		powered = false;
		emit(new int[BoardDesign.SIDES]);
		setChanged();
		powerChanged();
	}

	void tick() {
		if (!powered) {
			return;
		}
		if (simulation == null) {
			try {
				simulation = new Simulation(link());
				if (savedState != null && simulation.board.unchanged(savedStamps)) {
					simulation.board.loadState(savedState);
				}
			} catch (SimException e) {
				SemiconductorMod.LOGGER.warn("Board at {} cannot start: {}", worldPosition, e.getMessage());
				powerOff();
				return;
			}
		}
		Board board = simulation.board;
		if (!board.nics().isEmpty() && level.getGameTime() % Lan.PERIOD == 0) {
			var cables = Lan.at((ServerLevel) level, worldPosition);
			board.nics().forEach(nic -> Internet.of(((ServerLevel) level).getServer()).plug(nic, cables));
		}
		long[] inputs = new long[board.inputs().size()];
		for (int i = 0; i < inputs.length; i++) {
			BoardDesign.Connector connector = board.inputs().get(i);
			if (BoardDesign.isKeyboard(connector.width())) {
				inputs[i] = typed(connector.side(), connector.width());
				continue;
			}
			int signal = received(connector.side());
			inputs[i] = connector.width() == 1 ? (signal > 0 ? 1 : 0) : signal;
		}
		// A console answers on the connector that feeds it.
		long[] typed = new long[board.outputs().size()];
		for (int i = 0; i < typed.length; i++) {
			BoardDesign.Connector connector = board.outputs().get(i);
			if (BoardDesign.isDisplay(connector.width())) {
				for (ConsoleBlockEntity console : attached(connector.side(), ConsoleBlockEntity.class)) {
					typed[i] |= console.keys();
				}
			}
		}
		Simulation.Step step = simulation.exchange(inputs, typed);
		if (step != null) {
			int[] next = new int[BoardDesign.SIDES];
			for (int i = 0; i < step.outputs().length; i++) {
				BoardDesign.Connector connector = board.outputs().get(i);
				if (BoardDesign.isDisplay(connector.width())) {
					for (DisplayBlockEntity display : displays(connector.side())) {
						display.draw(step.frames()[i]);
					}
					if (step.texts()[i] != null) {
						for (ConsoleBlockEntity console : attached(connector.side(), ConsoleBlockEntity.class)) {
							console.show(step.texts()[i]);
						}
					}
				} else {
					next[connector.side()] = connector.width() == 1 ? (int) step.outputs()[i] * 15 : (int) step.outputs()[i];
				}
			}
			emit(next);
			// Registers change every tick, so the chunk has to be saved.
			setChanged();
		}
	}

	/** The devices of this kind on a connector, directly or through the cable there. */
	private <T extends BlockEntity> Set<T> attached(int side, Class<T> type) {
		Set<T> found = new LinkedHashSet<>();
		for (BlockPos pos : targets(side)) {
			find(pos, type, found);
		}
		return found;
	}

	private <T extends BlockEntity> void find(BlockPos pos, Class<T> type, Set<T> found) {
		if (level.getBlockState(pos).getBlock() instanceof CableBlock) {
			for (BlockPos cable : CableBlock.network(level, pos)) {
				for (Direction direction : Direction.values()) {
					BlockEntity entity = level.getBlockEntity(cable.relative(direction));
					if (type.isInstance(entity)) {
						found.add(type.cast(entity));
					}
				}
			}
		} else if (type.isInstance(level.getBlockEntity(pos))) {
			found.add(type.cast(level.getBlockEntity(pos)));
		}
	}

	private Set<DisplayBlockEntity> displays(int side) {
		Set<DisplayBlockEntity> screens = new LinkedHashSet<>();
		attached(side, DisplayBlockEntity.class).forEach(display -> screens.add(display.screen()));
		return screens;
	}

	/** What the keyboards on a connector are sending. */
	private long typed(int side, int width) {
		long value = 0;
		for (KeyboardBlockEntity keyboard : attached(side, KeyboardBlockEntity.class)) {
			if (width == BoardDesign.KEYS_WIDTH) {
				value |= keyboard.keys();
			} else if (value == 0) {
				value = keyboard.key();
			}
		}
		return value;
	}

	private void emit(int[] next) {
		if (!Arrays.equals(signals, next)) {
			System.arraycopy(next, 0, signals, 0, signals.length);
			if (level != null && !isRemoved()) {
				sendSignals();
			}
		}
	}

	public void show(ServerPlayer player, boolean open) {
		ServerPlayNetworking.send(player, new Payloads.BoardView(worldPosition, design, powered, Drc.check(design), open));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.store("board", BoardDesign.CODEC, design);
		output.putBoolean("powered", powered);
		long[] state = simulation != null ? simulation.state() : savedState;
		// After the state, which waits for the running step.
		long[] stamps = simulation != null ? simulation.board.stamps() : savedStamps;
		if (powered && state != null) {
			output.store("state", Codec.LONG_STREAM, LongStream.of(state));
			if (stamps != null && stamps.length > 0) {
				output.store("ssd", Codec.LONG_STREAM, LongStream.of(stamps));
			}
		}
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		design = input.read("board", BoardDesign.CODEC).orElse(BoardDesign.EMPTY);
		powered = input.getBooleanOr("powered", false);
		savedState = input.read("state", Codec.LONG_STREAM).map(LongStream::toArray).orElse(null);
		savedStamps = input.read("ssd", Codec.LONG_STREAM).map(LongStream::toArray).orElse(null);
		if (simulation != null) {
			simulation.board.close();
		}
		simulation = null;
	}

	/** The block may come back with its chunk, and its SSDs may be wanted elsewhere until then. */
	@Override
	public void setRemoved() {
		super.setRemoved();
		if (simulation != null && (!simulation.board.disks().isEmpty() || !simulation.board.nics().isEmpty())) {
			savedState = simulation.state();
			savedStamps = simulation.board.stamps();
			simulation.board.close();
			simulation = null;
		}
	}

	/** Breaking the workbench keeps the board. */
	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		if (level != null && !design.chips().isEmpty()) {
			Block.popResource(level, pos, BoardItem.of(design));
		}
	}
}
