package com.semiconductor;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;

import net.minecraft.resources.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.semiconductor.sim.Disk;
import com.semiconductor.internet.Internet;
import com.semiconductor.net.Network;
import com.semiconductor.world.CaseBlock;
import com.semiconductor.world.Content;

public class SemiconductorMod implements ModInitializer {
	public static final String MOD_ID = "semiconductor";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			Disk.closeAll();
			Internet.stop(server);
		});
		Content.register();
		Network.register();
		UseBlockCallback.EVENT.register(CaseBlock::finishWire);
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
