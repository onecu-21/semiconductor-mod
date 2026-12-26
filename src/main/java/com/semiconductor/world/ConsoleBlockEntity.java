package com.semiconductor.world;

import java.util.Arrays;

import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import com.semiconductor.board.Terminal;
import com.semiconductor.net.Payloads;

/** The characters a console shows. Clients draw them with the game's font. */
public class ConsoleBlockEntity extends KeyboardBlockEntity {
	private int[] text = Terminal.blank();

	public ConsoleBlockEntity(BlockPos pos, BlockState state) {
		super(Content.CONSOLE_ENTITY, pos, state);
	}

	/** Terminal cells, row by row. */
	public int cell(int column, int row) {
		return text[row * Terminal.COLS + column];
	}

	/** One line of text, for tests. */
	public String line(int row) {
		StringBuilder line = new StringBuilder();
		for (int i = 0; i < Terminal.COLS; i++) line.append(Terminal.character(cell(i, row)));
		return line.toString().stripTrailing();
	}

	/** Applies whole rows sent by the server. */
	public void patch(int row, int[] cells) {
		int at = row * Terminal.COLS;
		if (row >= 0 && row < Terminal.ROWS && cells.length <= text.length - at) {
			System.arraycopy(cells, 0, text, at, cells.length);
		}
	}

	/** Takes over the text and sends the rows that changed to players. */
	void show(int[] next) {
		int first = Arrays.mismatch(text, next);
		if (first < 0) {
			return;
		}
		int last = text.length - 1;
		while (text[last] == next[last]) last--;
		text = next.clone();
		setChanged();
		if (level instanceof ServerLevel) {
			int row = first / Terminal.COLS;
			int[] cells = Arrays.copyOfRange(text, row * Terminal.COLS, (last / Terminal.COLS + 1) * Terminal.COLS);
			var patch = new Payloads.ConsoleText(worldPosition, row, cells);
			for (ServerPlayer player : PlayerLookup.tracking(this)) {
				ServerPlayNetworking.send(player, patch);
			}
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putIntArray("text", text);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int[] saved = input.getIntArray("text").orElse(null);
		if (saved != null && saved.length == text.length) {
			text = saved.clone();
		}
	}

	@Override
	public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
		return saveCustomOnly(registries);
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}
}
