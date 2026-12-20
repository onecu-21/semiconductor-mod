package com.semiconductor.client;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;

import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.sdl.SDL_DialogFileFilter;
import org.lwjgl.system.MemoryUtil;

/** The system's "open file" dialog, through the SDL that the game ships with. */
final class FileDialog {
	private static boolean open;

	private FileDialog() {
	}

	/** Calls {@code picked} on the client thread unless the player cancels. */
	static void openChip(Consumer<Path> picked) {
		if (open) {
			return;
		}
		open = true;
		Minecraft minecraft = Minecraft.getInstance();
		// SDL reads the filter until the callback runs.
		ByteBuffer name = MemoryUtil.memUTF8("Chip (*.chip)");
		ByteBuffer pattern = MemoryUtil.memUTF8("chip");
		SDL_DialogFileFilter.Buffer filters = SDL_DialogFileFilter.calloc(1);
		filters.get(0).set(name, pattern);
		SDL_DialogFileCallback[] callback = new SDL_DialogFileCallback[1];
		callback[0] = SDL_DialogFileCallback.create((userdata, files, filter) -> {
			long first = files == 0 ? 0 : MemoryUtil.memGetAddress(files);
			String path = first == 0 ? null : MemoryUtil.memUTF8(first);
			// Free on the client thread, after this callback has returned.
			minecraft.schedule(() -> {
				callback[0].free();
				filters.free();
				MemoryUtil.memFree(name);
				MemoryUtil.memFree(pattern);
				open = false;
				if (path != null) {
					picked.accept(Path.of(path));
				}
			});
		});
		SDLDialog.SDL_ShowOpenFileDialog(callback[0], 0L, minecraft.getWindow().handle(), filters, (ByteBuffer) null, false);
	}
}
