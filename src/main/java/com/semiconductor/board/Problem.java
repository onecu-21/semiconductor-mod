package com.semiconductor.board;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** A design rule violation. {@code key} is translated as {@code drc.semiconductor.<key>}. */
public record Problem(String key, String where, boolean error) {
	public static final Codec<Problem> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.STRING.fieldOf("key").forGetter(Problem::key),
			Codec.STRING.fieldOf("where").forGetter(Problem::where),
			Codec.BOOL.fieldOf("error").forGetter(Problem::error)
	).apply(i, Problem::new));

	public String describe() {
		return key.replace('_', ' ') + ": " + where;
	}
}
