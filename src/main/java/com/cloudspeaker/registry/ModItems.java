package com.cloudspeaker.registry;

import com.cloudspeaker.CloudSpeakerMod;
import com.cloudspeaker.item.PortableSpeakerItem;
import com.cloudspeaker.music.SpeakerState;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

public final class ModItems {
	public static final Identifier CLOUD_SPEAKER_ID = ModBlocks.CLOUD_SPEAKER_ID;
	public static final ResourceKey<Item> CLOUD_SPEAKER_KEY =
		ResourceKey.create(Registries.ITEM, CLOUD_SPEAKER_ID);

	public static final Identifier PORTABLE_SPEAKER_ID = CloudSpeakerMod.id("portable_speaker");
	public static final ResourceKey<Item> PORTABLE_SPEAKER_KEY =
		ResourceKey.create(Registries.ITEM, PORTABLE_SPEAKER_ID);

	public static final Identifier CLOUD_SPEAKER_TAB_ID = CloudSpeakerMod.id("main");
	public static final ResourceKey<CreativeModeTab> CLOUD_SPEAKER_TAB_KEY =
		ResourceKey.create(Registries.CREATIVE_MODE_TAB, CLOUD_SPEAKER_TAB_ID);

	public static final Item CLOUD_SPEAKER = Registry.register(
		BuiltInRegistries.ITEM,
		CLOUD_SPEAKER_ID,
		new BlockItem(
			ModBlocks.CLOUD_SPEAKER,
			new Item.Properties()
				.setId(CLOUD_SPEAKER_KEY)
				.useBlockDescriptionPrefix()
				.rarity(Rarity.UNCOMMON)
		) {
			@Override
			public void appendHoverText(
				ItemStack stack,
				TooltipContext context,
				TooltipDisplay tooltipDisplay,
				Consumer<Component> tooltipAdder,
				TooltipFlag flag
			) {
				tooltipAdder.accept(
					Component.translatable("tooltip.cloudspeaker.block.usage").withStyle(ChatFormatting.GRAY)
				);
				tooltipAdder.accept(
					Component.translatable("tooltip.cloudspeaker.block.redstone").withStyle(ChatFormatting.DARK_GRAY)
				);
			}
		}
	);

	public static final Item PORTABLE_SPEAKER = Registry.register(
		BuiltInRegistries.ITEM,
		PORTABLE_SPEAKER_ID,
		new PortableSpeakerItem(
			new Item.Properties()
				.setId(PORTABLE_SPEAKER_KEY)
				.stacksTo(1)
				.rarity(Rarity.RARE)
				.component(ModDataComponents.SPEAKER_STATE, SpeakerState.EMPTY_PORTABLE)
		)
	);

	public static final CreativeModeTab CLOUD_SPEAKER_TAB = Registry.register(
		BuiltInRegistries.CREATIVE_MODE_TAB,
		CLOUD_SPEAKER_TAB_KEY,
		FabricCreativeModeTab.builder()
			.icon(() -> new ItemStack(CLOUD_SPEAKER))
			.title(Component.translatable("itemGroup.cloudspeaker.main"))
			.displayItems((params, output) -> {
				output.accept(CLOUD_SPEAKER);
				output.accept(PORTABLE_SPEAKER);
			})
			.build()
	);

	private ModItems() {
	}

	public static void initialize() {
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS)
			.register(entries -> entries.accept(CLOUD_SPEAKER));
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES)
			.register(entries -> entries.accept(PORTABLE_SPEAKER));
	}
}
