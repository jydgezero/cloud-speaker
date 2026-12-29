package com.cloudspeaker.registry;

import com.cloudspeaker.CloudSpeakerMod;
import com.cloudspeaker.block.CloudSpeakerBlockEntity;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntityType;

public final class ModBlockEntities {
	public static final BlockEntityType<CloudSpeakerBlockEntity> CLOUD_SPEAKER = Registry.register(
		BuiltInRegistries.BLOCK_ENTITY_TYPE,
		CloudSpeakerMod.id("cloud_speaker"),
		FabricBlockEntityTypeBuilder.create(CloudSpeakerBlockEntity::new, ModBlocks.CLOUD_SPEAKER).build()
	);

	private ModBlockEntities() {
	}

	public static void initialize() {
		// Triggers static registration
	}
}
