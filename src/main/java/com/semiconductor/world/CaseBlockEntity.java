package com.semiconductor.world;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import com.semiconductor.board.BoardDesign;
import com.semiconductor.net.BoardAction;

/** Runs a finished board. Its connectors are ports, joined to devices by wires that are not blocks. */
public class CaseBlockEntity extends WorkbenchBlockEntity {
	/** How far a wire reaches along each axis. */
	public static final int REACH = 64;
	/** For each port. */
	private static final int MAX_WIRES = 16;

	/** The offset is from the case, so that a copied structure keeps its wires. */
	public record Wire(int port, BlockPos offset) {}

	private List<Wire> wires = List.of();

	public CaseBlockEntity(BlockPos pos, BlockState state) {
		super(Content.CASE_ENTITY, pos, state);
	}

	public List<Wire> wires() {
		return wires;
	}

	/** What a wire can end at: a device, a cable, or anything that gives off redstone. */
	static boolean accepts(BlockState state) {
		Block block = state.getBlock();
		return !(block instanceof WorkbenchBlock) && (block instanceof DisplayBlock || block instanceof KeyboardBlock
				|| block instanceof RgbLampBlock || state.isSignalSource());
	}

	private static boolean reaches(BlockPos offset) {
		return Math.abs(offset.getX()) <= REACH && Math.abs(offset.getY()) <= REACH && Math.abs(offset.getZ()) <= REACH;
	}

	/** Adds a wire, or removes it if it is already there. */
	void connect(ServerPlayer player, int port, BlockPos target) {
		Wire wire = new Wire(port, target.subtract(worldPosition).immutable());
		List<Wire> next = new ArrayList<>(wires);
		String result;
		if (next.remove(wire)) {
			result = "unplugged";
		} else if (!reaches(wire.offset)) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.port_far", REACH));
			return;
		} else if (next.stream().filter(w -> w.port == port).count() >= MAX_WIRES) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.port_full", MAX_WIRES));
			return;
		} else {
			next.add(wire);
			result = "plugged";
		}
		setWires(next);
		player.sendOverlayMessage(Component.translatable("message.semiconductor.port_" + result, portName(port)));
	}

	void unplug(ServerPlayer player, int port) {
		setWires(wires.stream().filter(w -> w.port != port).toList());
		player.sendOverlayMessage(Component.translatable("message.semiconductor.port_unplugged", portName(port)));
	}

	private void setWires(List<Wire> next) {
		send(true);
		wires = List.copyOf(next);
		send(false);
		setChanged();
		level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
	}

	static Component portName(int port) {
		return Component.translatable("screen.semiconductor.side." + Direction.from3DDataValue(port).getName());
	}

	@Override
	protected List<BlockPos> targets(int side) {
		return wires.stream().filter(w -> w.port == side).map(w -> worldPosition.offset(w.offset)).filter(level::isLoaded).toList();
	}

	@Override
	protected int received(int side) {
		int power = 0;
		for (BlockPos target : targets(side)) {
			if (!accepts(level.getBlockState(target))) continue;
			for (Direction direction : Direction.values()) {
				power = Math.max(power, level.getSignal(target, direction));
			}
		}
		return power;
	}

	@Override
	protected void sendSignals() {
		send(false);
	}

	private void send(boolean off) {
		if (!(level instanceof ServerLevel server)) return;
		for (Wire wire : wires) {
			BlockPos target = worldPosition.offset(wire.offset);
			WirePower.set(server, target, worldPosition, wire.port, off ? 0 : signals[wire.port]);
			WirePower.notify(server, target);
		}
	}

	@Override
	void tick() {
		super.tick();
		// Drops wires to blocks that are gone, and reaches those whose chunk was not loaded before.
		if ((level.getGameTime() + worldPosition.asLong()) % 20 == 0 && !wires.isEmpty()) {
			List<Wire> left = wires.stream().filter(w -> {
				BlockPos target = worldPosition.offset(w.offset);
				return !level.isLoaded(target) || accepts(level.getBlockState(target));
			}).toList();
			if (left.size() != wires.size()) setWires(left);
			else send(false);
		}
	}

	/** The board is edited on a workbench. */
	@Override
	public void act(ServerPlayer player, BoardAction action, int a, int b, int c, int d) {
	}

	public void pressPower(ServerPlayer player) {
		if (powered()) {
			powerOff();
		} else if (design.chips().isEmpty()) {
			player.sendOverlayMessage(Component.translatable("message.semiconductor.case_empty"));
			return;
		} else {
			powerOn(player);
			// If it did not start, the reason is on the screen already.
			if (!powered()) return;
		}
		player.sendOverlayMessage(Component.translatable("screen.semiconductor.board.power_" + (powered() ? "on" : "off")));
	}

	void takeBoard(ServerPlayer player) {
		powerOff();
		eject(player);
		setChanged();
	}

	@Override
	protected void powerChanged() {
		BlockState state = getBlockState();
		if (level != null && !isRemoved() && state.getValue(CaseBlock.LIT) != powered()) {
			level.setBlock(worldPosition, state.setValue(CaseBlock.LIT, powered()), Block.UPDATE_ALL);
		}
	}

	private long[] packedWires() {
		return wires.stream().flatMapToLong(w -> LongStream.of(w.port, w.offset.asLong())).toArray();
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.store("wires", Codec.LONG_STREAM, LongStream.of(packedWires()));
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		long[] packed = input.read("wires", Codec.LONG_STREAM).map(LongStream::toArray).orElse(new long[0]);
		List<Wire> read = new ArrayList<>();
		for (int i = 0; i + 1 < packed.length && read.size() < MAX_WIRES * BoardDesign.SIDES; i += 2) {
			BlockPos offset = BlockPos.of(packed[i + 1]);
			if (packed[i] >= 0 && packed[i] < BoardDesign.SIDES && reaches(offset)) {
				read.add(new Wire((int) packed[i], offset));
			}
		}
		wires = List.copyOf(read);
	}

	/** Only the wires: the saved state holds the whole RAM. */
	@Override
	public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
		CompoundTag tag = new CompoundTag();
		tag.putLongArray("wires", packedWires());
		return tag;
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	@Override
	protected void applyImplicitComponents(DataComponentGetter components) {
		super.applyImplicitComponents(components);
		design = components.getOrDefault(Content.BOARD, BoardDesign.EMPTY);
	}

	@Override
	protected void collectImplicitComponents(DataComponentMap.Builder components) {
		super.collectImplicitComponents(components);
		if (!design.chips().isEmpty()) components.set(Content.BOARD, design);
	}

	@Override
	@SuppressWarnings("deprecation")
	public void removeComponentsFromTag(ValueOutput output) {
		output.discard("board");
	}

	/** Unlike a workbench, the case drops with the board inside. */
	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		send(true);
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		// The chunk may be unloading, so nothing around it is touched.
		if (level instanceof ServerLevel server) {
			for (Wire wire : wires) {
				WirePower.set(server, worldPosition.offset(wire.offset), worldPosition, wire.port, 0);
			}
		}
	}
}
