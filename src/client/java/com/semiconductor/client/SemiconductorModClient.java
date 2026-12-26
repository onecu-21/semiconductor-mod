package com.semiconductor.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.core.WritableRegistry;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientBlockEntityEvents;

import com.semiconductor.net.Payloads;
import com.semiconductor.world.ConsoleBlockEntity;
import com.semiconductor.world.DisplayBlockEntity;
import com.semiconductor.world.Content;

public class SemiconductorModClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		BlockEntityRenderers.register((WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER,
				Content.DISPLAY_ENTITY, context -> new DisplayRenderer());
		BlockEntityRenderers.register((WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER,
				Content.RGB_LAMP_ENTITY, context -> new RgbLampRenderer());
		BlockEntityRenderers.register((WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER,
				Content.CONSOLE_ENTITY, context -> new ConsoleRenderer(context.font()));
		BlockEntityRenderers.register((WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER,
				Content.CASE_ENTITY, context -> new CaseRenderer());
		ClientPlayNetworking.registerGlobalReceiver(Payloads.LampColor.TYPE, (payload, context) ->
				context.client().setScreenAndShow(new ColorScreen(payload.pos(), payload.color())));
		ClientPlayNetworking.registerGlobalReceiver(Payloads.OpenTerminal.TYPE, (payload, context) ->
				context.client().setScreenAndShow(new TerminalScreen(payload.pos())));
		ClientPlayNetworking.registerGlobalReceiver(Payloads.UploadResult.TYPE, (payload, context) -> {
			if (context.client().gui.screen() instanceof TerminalScreen screen) {
				screen.result(payload.ok(), payload.message());
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(Payloads.DisplayPatch.TYPE, (payload, context) -> {
			if (context.client().level != null && context.client().level.getBlockEntity(payload.pos()) instanceof DisplayBlockEntity display) {
				display.patch(payload.x(), payload.y(), payload.width(), payload.height(), payload.colors());
			}
		});
		ClientBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof DisplayBlockEntity) {
				DisplayTextures.release(entity.getBlockPos());
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(Payloads.ConsoleText.TYPE, (payload, context) -> {
			if (context.client().level != null && context.client().level.getBlockEntity(payload.pos()) instanceof ConsoleBlockEntity console) {
				console.patch(payload.row(), payload.cells());
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(Payloads.OpenKeyboard.TYPE, (payload, context) -> {
			var level = context.client().level;
			boolean console = level != null && level.getBlockEntity(payload.pos()) instanceof ConsoleBlockEntity;
			context.client().gui.setScreen(console ? new ConsoleScreen(payload.pos()) : new KeyboardScreen(payload.pos()));
		});
		ClientPlayNetworking.registerGlobalReceiver(Payloads.BoardView.TYPE, (payload, context) -> {
			if (context.client().gui.screen() instanceof BoardScreen screen && screen.pos().equals(payload.pos())) {
				screen.update(payload);
			} else if (payload.open()) {
				context.client().setScreenAndShow(new BoardScreen(payload));
			}
		});
	}
}
