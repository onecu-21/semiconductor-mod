package com.semiconductor.world;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.mojang.serialization.Codec;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import com.semiconductor.SemiconductorMod;
import com.semiconductor.chip.ChipFile;
import com.semiconductor.chip.ChipSpec;
import com.semiconductor.sim.SimException;

/** Every chip design uploaded to this world, by content hash. */
public class ChipLibrary extends SavedData {
	private static final int CACHE = 32;
	private static final Codec<ChipLibrary> CODEC = Codec.unboundedMap(Codec.STRING, Codec.BYTE_BUFFER)
			.xmap(ChipLibrary::new, library -> library.files);
	private static final SavedDataType<ChipLibrary> TYPE = new SavedDataType<>(
			SemiconductorMod.id("chips"), () -> new ChipLibrary(Map.of()), CODEC, DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

	private final Map<String, ByteBuffer> files;
	private final Map<String, ChipFile> parsed = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, ChipFile> eldest) {
			return size() > CACHE;
		}
	};

	private ChipLibrary(Map<String, ByteBuffer> files) {
		this.files = new HashMap<>(files);
	}

	public static ChipLibrary of(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	/** Remembers a validated upload. */
	public void add(ChipFile file, byte[] data) {
		if (files.putIfAbsent(file.spec().hash(), ByteBuffer.wrap(data.clone())) == null) {
			setDirty();
		}
		parsed.put(file.spec().hash(), file);
	}

	public ChipFile get(ChipSpec spec) {
		ChipFile file = parsed.get(spec.hash());
		if (file == null) {
			ByteBuffer stored = files.get(spec.hash());
			if (stored == null) {
				throw new SimException("this world does not have the design of " + spec.name() + "; load its .chip file again");
			}
			ByteBuffer copy = stored.duplicate();
			byte[] data = new byte[copy.remaining()];
			copy.get(data);
			file = ChipFile.read(data);
			parsed.put(spec.hash(), file);
		}
		return file;
	}
}
