package com.semiconductor.client;

import java.util.HashMap;
import java.util.Map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.world.DisplayBlockEntity;

/** One GPU texture per screen, uploaded again only when its picture changed. */
final class DisplayTextures {
	private static final class Entry {
		Identifier id;
		TextureResources resources;
		DisplayBlockEntity screen;
		int width;
		int height;
		int version;
	}

	private static final Map<BlockPos, Entry> ENTRIES = new HashMap<>();

	private DisplayTextures() {
	}

	static Identifier get(DisplayBlockEntity screen) {
		BlockPos pos = screen.getBlockPos().immutable();
		int width = screen.width();
		int height = screen.height();
		Entry entry = ENTRIES.get(pos);
		if (entry != null && (entry.width != width || entry.height != height)) {
			release(pos);
			entry = null;
		}
		if (entry == null) {
			entry = new Entry();
			entry.width = width;
			entry.height = height;
			entry.id = SemiconductorMod.id("display/" + pos.asLong());
			var device = RenderSystem.getDevice();
			GpuTexture texture = device.createTexture(() -> "semiconductor display",
					GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
			entry.resources = new TextureResources(texture, device.createTextureView(texture),
					RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST));
			Minecraft.getInstance().getTextureManager().registerProvider(entry.id, new ExternalTextureProvider(entry.resources));
			ENTRIES.put(pos, entry);
		}
		if (entry.screen != screen || entry.version != screen.version()) {
			entry.screen = screen;
			entry.version = screen.version();
			try (NativeImage image = new NativeImage(width, height, false)) {
				for (int y = 0; y < height; y++) {
					for (int x = 0; x < width; x++) {
						image.setPixel(x, y, 0xFF000000 | screen.pixel(x, y));
					}
				}
				image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), entry.resources.texture());
			}
		}
		return entry.id;
	}

	static void release(BlockPos pos) {
		Entry entry = ENTRIES.remove(pos);
		if (entry != null) {
			Minecraft.getInstance().getTextureManager().release(entry.id);
			entry.resources.close();
		}
	}
}
