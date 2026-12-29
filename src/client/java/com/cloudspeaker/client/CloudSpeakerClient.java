package com.cloudspeaker.client;

import com.cloudspeaker.client.audio.ClientAudioManager;
import com.cloudspeaker.client.gui.CloudSpeakerScreen;
import com.cloudspeaker.network.SpeakerPayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

public class CloudSpeakerClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(
			SpeakerPayloads.OpenSpeakerScreenPayload.TYPE,
			(payload, context) -> context.client().execute(() -> {
				context.client().gui.setScreen(new CloudSpeakerScreen(
					payload.isPortable(),
					payload.blockPos(),
					payload.slotIndex(),
					payload.speakerKey(),
					payload.state()
				));
			})
		);

		ClientPlayNetworking.registerGlobalReceiver(
			SpeakerPayloads.SyncSpeakerAudioPayload.TYPE,
			(payload, context) -> context.client().execute(() ->
				ClientAudioManager.getInstance().handleSync(payload)
			)
		);

		ClientPlayNetworking.registerGlobalReceiver(
			SpeakerPayloads.StopSpeakerAudioPayload.TYPE,
			(payload, context) -> context.client().execute(() ->
				ClientAudioManager.getInstance().handleStop(payload.speakerKey())
			)
		);

		ClientTickEvents.END_CLIENT_TICK.register(ClientAudioManager.getInstance()::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
			client.execute(ClientAudioManager.getInstance()::stopAll)
		);
	}
}
