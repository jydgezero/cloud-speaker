package com.cloudspeaker;

import com.cloudspeaker.item.PortableSpeakerManager;
import com.cloudspeaker.music.SpeakerConfig;
import com.cloudspeaker.network.SpeakerPayloads;
import com.cloudspeaker.network.SpeakerServerNetworking;
import com.cloudspeaker.registry.ModBlockEntities;
import com.cloudspeaker.registry.ModBlocks;
import com.cloudspeaker.registry.ModDataComponents;
import com.cloudspeaker.registry.ModItems;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CloudSpeakerMod implements ModInitializer {
	public static final String MOD_ID = "cloudspeaker";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitialize() {
		SpeakerConfig.load(FabricLoader.getInstance().getConfigDir().resolve("cloudspeaker.json"));
		ModDataComponents.initialize();
		ModBlocks.initialize();
		ModBlockEntities.initialize();
		ModItems.initialize();
		SpeakerPayloads.registerPayloadTypes();
		SpeakerServerNetworking.registerReceivers();

		ServerTickEvents.END_SERVER_TICK.register(PortableSpeakerManager::onServerTick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
			PortableSpeakerManager.onPlayerDisconnect(handler.player)
		);

		LOGGER.info("Cloud Speaker mod initialized for Minecraft 26.4.1!");
	}
}
