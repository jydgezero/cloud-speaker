package com.cloudspeaker.item;

import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.music.TrackInfo;
import com.cloudspeaker.network.SpeakerPayloads;
import com.cloudspeaker.registry.ModDataComponents;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

/**
 * Portable Cloud Speaker item ("随身云音响"):
 * - Right-click opens the speaker GUI to paste NetEase URLs / manage playlist & settings.
 * - Shift + Right-click toggles Play/Pause on the go.
 * - Plays dynamically while carried in the player's hotbar (slots 0..8) or offhand!
 * - Supports both Public Broadcast (nearby players hear 3D sound moving with you) and Personal Headphones mode.
 */
public class PortableSpeakerItem extends Item {
	public static final int OFFHAND_SLOT_INDEX = 40;

	public PortableSpeakerItem(Properties properties) {
		super(properties);
	}

	public static SpeakerState getState(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return SpeakerState.EMPTY_PORTABLE;
		}
		return stack.getOrDefault(ModDataComponents.SPEAKER_STATE, SpeakerState.EMPTY_PORTABLE);
	}

	public static void setState(ItemStack stack, SpeakerState state) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		stack.set(ModDataComponents.SPEAKER_STATE, state == null ? SpeakerState.EMPTY_PORTABLE : state);
	}

	public static ItemStack findStackForSlot(Player player, int slotIndex) {
		if (slotIndex == OFFHAND_SLOT_INDEX) {
			return player.getOffhandItem();
		}
		Inventory inv = player.getInventory();
		if (slotIndex >= 0 && slotIndex < inv.getContainerSize()) {
			return inv.getItem(slotIndex);
		}
		return ItemStack.EMPTY;
	}

	public static int resolveHandSlot(Player player, InteractionHand hand) {
		if (hand == InteractionHand.OFF_HAND) {
			return OFFHAND_SLOT_INDEX;
		}
		return player.getInventory().getSelectedSlot();
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		ItemStack stack = player.getItemInHand(hand);
		int slotIndex = resolveHandSlot(player, hand);

		if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer) {
			SpeakerState current = getState(stack);
			if (player.isShiftKeyDown()) {
				if (current.queue().isEmpty()) {
					serverPlayer.sendOverlayMessage(
						Component.translatable("message.cloudspeaker.empty_queue").withStyle(ChatFormatting.YELLOW)
					);
				} else {
					boolean nowPlaying = !current.playing();
					SpeakerState updated = current.withPlaying(nowPlaying, true);
					setState(stack, updated);
					// Ensure only one portable speaker per player plays at once
					if (nowPlaying) {
						PortableSpeakerManager.pauseOtherSpeakersInHotbar(serverPlayer, slotIndex);
					}
					PortableSpeakerManager.forceSyncPlayer(serverPlayer);
					level.playSound(
						null, player.getX(), player.getY(), player.getZ(),
						SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.5F, nowPlaying ? 1.25F : 0.85F
					);
					serverPlayer.sendOverlayMessage(
						Component.translatable(
							nowPlaying ? "message.cloudspeaker.portable_play" : "message.cloudspeaker.portable_pause"
						).withStyle(nowPlaying ? ChatFormatting.GREEN : ChatFormatting.GRAY)
					);
				}
			} else {
				ServerPlayNetworking.send(
					serverPlayer,
					new SpeakerPayloads.OpenSpeakerScreenPayload(
						true,
						BlockPos.ZERO,
						slotIndex,
						SpeakerPayloads.portableSpeakerKey(serverPlayer.getUUID()),
						current
					)
				);
			}
		}

		return InteractionResult.SUCCESS;
	}

	@Override
	public boolean isFoil(ItemStack stack) {
		SpeakerState s = getState(stack);
		return s.playing() && !s.queue().isEmpty();
	}

	@Override
	public void appendHoverText(
		ItemStack stack,
		TooltipContext context,
		TooltipDisplay tooltipDisplay,
		Consumer<Component> tooltipAdder,
		TooltipFlag flag
	) {
		SpeakerState state = getState(stack);
		Optional<TrackInfo> current = state.currentTrack();
		if (current.isPresent()) {
			String prefix = state.playing() ? "▶ " : "⏸ ";
			tooltipAdder.accept(
				Component.literal(prefix + current.get().displayLabel())
					.withStyle(state.playing() ? ChatFormatting.GREEN : ChatFormatting.GRAY)
			);
			tooltipAdder.accept(
				Component.translatable(
					"tooltip.cloudspeaker.portable.queue_count",
					state.queue().size(),
					state.personalOnly()
						? Component.translatable("gui.cloudspeaker.mode.personal")
						: Component.translatable("gui.cloudspeaker.mode.public")
				).withStyle(ChatFormatting.AQUA)
			);
		} else {
			tooltipAdder.accept(
				Component.translatable("tooltip.cloudspeaker.portable.usage").withStyle(ChatFormatting.GRAY)
			);
		}
		tooltipAdder.accept(
			Component.translatable("tooltip.cloudspeaker.portable.quick_toggle").withStyle(ChatFormatting.DARK_GRAY)
		);
	}
}
