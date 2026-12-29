package com.cloudspeaker.registry;

import com.cloudspeaker.CloudSpeakerMod;
import com.cloudspeaker.music.SpeakerState;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;

public final class ModDataComponents {
	public static final DataComponentType<SpeakerState> SPEAKER_STATE = Registry.register(
		BuiltInRegistries.DATA_COMPONENT_TYPE,
		CloudSpeakerMod.id("speaker_state"),
		DataComponentType.<SpeakerState>builder()
			.persistent(SpeakerState.CODEC)
			.networkSynchronized(SpeakerState.STREAM_CODEC)
			.build()
	);

	private ModDataComponents() {
	}

	public static void initialize() {
		// Triggers static registration
	}
}
