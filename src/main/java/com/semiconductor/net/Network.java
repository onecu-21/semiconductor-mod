package com.semiconductor.net;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.SimException;
import com.semiconductor.world.KeyboardBlockEntity;
import com.semiconductor.world.ChipItem;
import com.semiconductor.world.ChipLibrary;
import com.semiconductor.world.Content;
import com.semiconductor.world.RgbLampBlockEntity;
import com.semiconductor.world.WorkbenchBlockEntity;

public final class Network {
	private static final long UPLOAD_COOLDOWN_TICKS = 20;
	private static final Map<UUID, Long> LAST_UPLOAD = new ConcurrentHashMap<>();

	private Network() {
	}

	public static void register() {
		var toClient = PayloadTypeRegistry.clientboundPlay();
		toClient.register(Payloads.OpenTerminal.TYPE, Payloads.OpenTerminal.CODEC);
		toClient.register(Payloads.UploadResult.TYPE, Payloads.UploadResult.CODEC);
		toClient.register(Payloads.BoardView.TYPE, Payloads.BoardView.CODEC);
		toClient.register(Payloads.LampColor.TYPE, Payloads.LampColor.CODEC);
		toClient.register(Payloads.OpenKeyboard.TYPE, Payloads.OpenKeyboard.CODEC);
		toClient.register(Payloads.DisplayPatch.TYPE, Payloads.DisplayPatch.CODEC);
		toClient.register(Payloads.ConsoleText.TYPE, Payloads.ConsoleText.CODEC);
		var toServer = PayloadTypeRegistry.serverboundPlay();
		toServer.register(Payloads.Typed.TYPE, Payloads.Typed.CODEC);
		toServer.register(Payloads.LampColor.TYPE, Payloads.LampColor.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(Payloads.LampColor.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (canUse(player, payload.pos()) && player.mayBuild()
					&& player.level().getBlockEntity(payload.pos()) instanceof RgbLampBlockEntity lamp) {
				lamp.setColor(payload.color());
			}
		});
		toServer.registerLarge(Payloads.Upload.TYPE, Payloads.Upload.CODEC, ChipFile.MAX_BYTES + 64);
		toServer.register(Payloads.Edit.TYPE, Payloads.Edit.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(Payloads.Typed.TYPE, (payload, context) -> {
			if (canUse(context.player(), payload.pos())
					&& context.player().level().getBlockEntity(payload.pos()) instanceof KeyboardBlockEntity keyboard) {
				keyboard.type(context.player(), payload.held(), payload.last());
			}
		});
		ServerPlayNetworking.registerGlobalReceiver(Payloads.Upload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (!canUse(player, payload.pos()) || !player.level().getBlockState(payload.pos()).is(Content.DESIGN_TERMINAL)) {
				return;
			}
			long now = player.level().getGameTime();
			Long last = LAST_UPLOAD.put(player.getUUID(), now);
			if (last != null && now >= last && now - last < UPLOAD_COOLDOWN_TICKS) {
				reply(player, false, Component.translatable("message.semiconductor.too_fast"));
				return;
			}
			issue(player, payload.data());
		});
		ServerPlayNetworking.registerGlobalReceiver(Payloads.Edit.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			BoardAction[] actions = BoardAction.values();
			if (payload.action() >= 0 && payload.action() < actions.length && canUse(player, payload.pos())
					&& player.level().getBlockEntity(payload.pos()) instanceof WorkbenchBlockEntity bench) {
				bench.act(player, actions[payload.action()], payload.a(), payload.b(), payload.c(), payload.d());
			}
		});
	}

	private static boolean canUse(ServerPlayer player, BlockPos pos) {
		return !player.isSpectator() && player.isWithinBlockInteractionRange(pos, 4.0)
				&& player.level().isLoaded(pos) && player.level().mayInteract(player, pos);
	}

	private static void reply(ServerPlayer player, boolean ok, Component message) {
		ServerPlayNetworking.send(player, new Payloads.UploadResult(ok, message));
	}

	/** Checks a design, takes its cost in redstone and hands out the chip. */
	public static void issue(ServerPlayer player, byte[] data) {
		try {
			ChipFile file = ChipFile.read(data);
			// Every SSD and network chip is a different one, even of the same design.
			ChipSpec spec = file.diskBytes() == 0 && !file.nic() ? file.spec() : file.spec().withDisk(UUID.randomUUID().toString());
			if (!player.hasInfiniteMaterials()) {
				var inventory = player.getInventory();
				int owned = 0;
				for (int i = 0; i < inventory.getContainerSize(); i++) {
					ItemStack stack = inventory.getItem(i);
					if (stack.is(Items.REDSTONE)) {
						owned += stack.getCount();
					}
				}
				if (owned < spec.cost()) {
					reply(player, false, Component.translatable("message.semiconductor.cost", spec.cost(), owned));
					return;
				}
				int left = spec.cost();
				for (int i = 0; i < inventory.getContainerSize() && left > 0; i++) {
					ItemStack stack = inventory.getItem(i);
					if (stack.is(Items.REDSTONE)) {
						int taken = Math.min(left, stack.getCount());
						stack.shrink(taken);
						left -= taken;
					}
				}
			}
			ChipLibrary.of(player.level().getServer()).add(file, data);
			player.getInventory().placeItemBackInInventory(ChipItem.of(spec), Prediction.SERVER_ONLY);
			reply(player, true, Component.translatable("message.semiconductor.issued", spec.name(), spec.cost(), spec.cyclesPerTick()));
		} catch (SimException e) {
			reply(player, false, Component.translatable("message.semiconductor.error", e.getMessage()));
		}
	}
}
