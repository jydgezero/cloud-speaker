package com.cloudspeaker.music;

import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;

/**
 * Playback loop modes supported by both the 3D Speaker Block and Portable Speaker Item.
 */
public enum LoopMode implements StringRepresentable {
	LIST_LOOP("list_loop", "gui.cloudspeaker.loop.list"),
	SINGLE_LOOP("single_loop", "gui.cloudspeaker.loop.single"),
	PLAY_ONCE("play_once", "gui.cloudspeaker.loop.once");

	public static final Codec<LoopMode> CODEC = StringRepresentable.fromEnum(LoopMode::values);
	public static final StreamCodec<ByteBuf, LoopMode> STREAM_CODEC =
		ByteBufCodecs.idMapper(i -> values()[Math.floorMod(i, values().length)], LoopMode::ordinal);

	private final String serializedName;
	private final String translationKey;

	LoopMode(String serializedName, String translationKey) {
		this.serializedName = serializedName;
		this.translationKey = translationKey;
	}

	@Override
	public String getSerializedName() {
		return this.serializedName;
	}

	public String translationKey() {
		return this.translationKey;
	}

	public LoopMode next() {
		LoopMode[] all = values();
		return all[(this.ordinal() + 1) % all.length];
	}

	public static LoopMode byName(String name) {
		if (name == null) {
			return LIST_LOOP;
		}
		for (LoopMode mode : values()) {
			if (mode.serializedName.equalsIgnoreCase(name)) {
				return mode;
			}
		}
		return LIST_LOOP;
	}
}
