package com.semiconductor.net;

import java.util.List;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.board.BoardDesign;
import com.semiconductor.board.Problem;
import com.semiconductor.chip.ChipFile;

public final class Payloads {
	private static final StreamCodec<RegistryFriendlyByteBuf, BoardDesign> DESIGN = ByteBufCodecs.fromCodecWithRegistries(BoardDesign.CODEC);
	private static final StreamCodec<RegistryFriendlyByteBuf, List<Problem>> PROBLEMS = ByteBufCodecs.fromCodecWithRegistries(Codec.list(Problem.CODEC));

	private Payloads() {
	}

	private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> of(String name) {
		return new CustomPacketPayload.Type<>(SemiconductorMod.id(name));
	}

	public record OpenTerminal(BlockPos pos) implements CustomPacketPayload {
		public static final Type<OpenTerminal> TYPE = of("open_terminal");
		public static final StreamCodec<RegistryFriendlyByteBuf, OpenTerminal> CODEC =
				StreamCodec.of((b, p) -> b.writeBlockPos(p.pos), b -> new OpenTerminal(b.readBlockPos()));

		@Override
		public Type<OpenTerminal> type() {
			return TYPE;
		}
	}

	/** The color of a lamp: from the server to open the picker, from the client to change it. */
	/** A changed rectangle of a display's picture. */
	public record DisplayPatch(BlockPos pos, int x, int y, int width, int height, int[] colors) implements CustomPacketPayload {
		public static final Type<DisplayPatch> TYPE = of("display_patch");
		public static final StreamCodec<RegistryFriendlyByteBuf, DisplayPatch> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			b.writeVarInt(p.x);
			b.writeVarInt(p.y);
			b.writeVarInt(p.width);
			b.writeVarInt(p.height);
			b.writeVarIntArray(p.colors);
		}, b -> new DisplayPatch(b.readBlockPos(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readVarIntArray()));

		@Override
		public Type<DisplayPatch> type() {
			return TYPE;
		}
	}

	/** Changed rows of a console, each a full line of cells. */
	public record ConsoleText(BlockPos pos, int row, int[] cells) implements CustomPacketPayload {
		public static final Type<ConsoleText> TYPE = of("console_text");
		public static final StreamCodec<RegistryFriendlyByteBuf, ConsoleText> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			b.writeVarInt(p.row);
			b.writeVarIntArray(p.cells);
		}, b -> new ConsoleText(b.readBlockPos(), b.readVarInt(), b.readVarIntArray()));

		@Override
		public Type<ConsoleText> type() {
			return TYPE;
		}
	}

	/** Server to client: start typing on this keyboard or console. */
	public record OpenKeyboard(BlockPos pos) implements CustomPacketPayload {
		public static final Type<OpenKeyboard> TYPE = of("open_keyboard");
		public static final StreamCodec<RegistryFriendlyByteBuf, OpenKeyboard> CODEC = StreamCodec.of(
				(b, p) -> b.writeBlockPos(p.pos), b -> new OpenKeyboard(b.readBlockPos()));

		@Override
		public Type<OpenKeyboard> type() {
			return TYPE;
		}
	}

	/** Client to server: the keys that are down, and the latest one. */
	public record Typed(BlockPos pos, long held, int last) implements CustomPacketPayload {
		public static final Type<Typed> TYPE = of("typed");
		public static final StreamCodec<RegistryFriendlyByteBuf, Typed> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			b.writeLong(p.held);
			b.writeVarInt(p.last);
		}, b -> new Typed(b.readBlockPos(), b.readLong(), b.readVarInt()));

		@Override
		public Type<Typed> type() {
			return TYPE;
		}
	}

	public record LampColor(BlockPos pos, int color) implements CustomPacketPayload {
		public static final Type<LampColor> TYPE = of("lamp_color");
		public static final StreamCodec<RegistryFriendlyByteBuf, LampColor> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			b.writeInt(p.color);
		}, b -> new LampColor(b.readBlockPos(), b.readInt()));

		@Override
		public Type<LampColor> type() {
			return TYPE;
		}
	}

	/** A {@code .chip} file picked in the design terminal. */
	public record Upload(BlockPos pos, byte[] data) implements CustomPacketPayload {
		public static final Type<Upload> TYPE = of("upload");
		public static final StreamCodec<RegistryFriendlyByteBuf, Upload> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			b.writeByteArray(p.data);
		}, b -> new Upload(b.readBlockPos(), b.readByteArray(ChipFile.MAX_BYTES)));

		@Override
		public Type<Upload> type() {
			return TYPE;
		}
	}

	public record UploadResult(boolean ok, Component message) implements CustomPacketPayload {
		public static final Type<UploadResult> TYPE = of("upload_result");
		public static final StreamCodec<RegistryFriendlyByteBuf, UploadResult> CODEC = StreamCodec.composite(
				ByteBufCodecs.BOOL, UploadResult::ok, ComponentSerialization.STREAM_CODEC, UploadResult::message, UploadResult::new);

		@Override
		public Type<UploadResult> type() {
			return TYPE;
		}
	}

	public record Edit(BlockPos pos, int action, int a, int b, int c, int d) implements CustomPacketPayload {
		public static final Type<Edit> TYPE = of("edit");
		public static final StreamCodec<RegistryFriendlyByteBuf, Edit> CODEC = StreamCodec.of((buf, p) -> {
			buf.writeBlockPos(p.pos);
			buf.writeVarInt(p.action);
			buf.writeVarInt(p.a);
			buf.writeVarInt(p.b);
			buf.writeVarInt(p.c);
			buf.writeVarInt(p.d);
		}, buf -> new Edit(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

		@Override
		public Type<Edit> type() {
			return TYPE;
		}
	}

	/** The state of a workbench, for its screen. */
	public record BoardView(BlockPos pos, BoardDesign design, boolean powered, List<Problem> problems, boolean open) implements CustomPacketPayload {
		public static final Type<BoardView> TYPE = of("board");
		public static final StreamCodec<RegistryFriendlyByteBuf, BoardView> CODEC = StreamCodec.of((b, p) -> {
			b.writeBlockPos(p.pos);
			DESIGN.encode(b, p.design);
			b.writeBoolean(p.powered);
			PROBLEMS.encode(b, p.problems);
			b.writeBoolean(p.open);
		}, b -> new BoardView(b.readBlockPos(), DESIGN.decode(b), b.readBoolean(), PROBLEMS.decode(b), b.readBoolean()));

		@Override
		public Type<BoardView> type() {
			return TYPE;
		}
	}
}
