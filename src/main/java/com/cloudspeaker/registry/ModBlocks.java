package com.cloudspeaker.registry;

import com.cloudspeaker.CloudSpeakerMod;
import com.cloudspeaker.block.CloudSpeakerBlock;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockBehaviour;

public final class ModBlocks {
	public static final Identifier CLOUD_SPEAKER_ID = CloudSpeakerMod.id("cloud_speaker");
	public static final ResourceKey<Block> CLOUD_SPEAKER_KEY =
		ResourceKey.create(Registries.BLOCK, CLOUD_SPEAKER_ID);

	public static final Block CLOUD_SPEAKER = Registry.register(
		BuiltInRegistries.BLOCK,
		CLOUD_SPEAKER_ID,
		new CloudSpeakerBlock(
			BlockBehaviour.Properties.of()
				.setId(CLOUD_SPEAKER_KEY)
				.strength(2.0F, 6.0F)
				.sound(BlockSoundSets.WOOD)
				.noOcclusion()
				.lightLevel(CloudSpeakerBlock::getLightEmission)
		)
	);

	private ModBlocks() {
	}

	public static void initialize() {
		// Triggers static registration
	}
}
