package com.cloudspeaker.item;

import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.network.SpeakerPayloads;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/**
 * Server-side tracker synchronizing players' active hotbar/offhand Portable Speakers
 * to themselves and nearby players in multiplayer.
 */
public final class PortableSpeakerManager {
	private record ActivePortable(int slotIndex, SpeakerState state) {
	}

	private static final Map<UUID, Set<UUID>> LISTENERS_BY_OWNER = new HashMap<>();
	private static final Map<UUID, Long> LAST_STATE_HASH = new HashMap<>();
	private static int serverTicks = 0;

	private PortableSpeakerManager() {
	}

	public static void onServerTick(MinecraftServer server) {
		serverTicks++;
		if (serverTicks % 10 != 0) {
			return;
		}
		for (ServerPlayer owner : server.getPlayerList().getPlayers()) {
			syncPlayer(owner, false);
		}
	}

	public static void onPlayerDisconnect(ServerPlayer player) {
		UUID ownerId = player.getUUID();
		String key = SpeakerPayloads.portableSpeakerKey(ownerId);
		SpeakerPayloads.StopSpeakerAudioPayload stop = new SpeakerPayloads.StopSpeakerAudioPayload(key);

		Set<UUID> listeners = LISTENERS_BY_OWNER.remove(ownerId);
		LAST_STATE_HASH.remove(ownerId);
		if (listeners != null && player.level() instanceof ServerLevel sl) {
			MinecraftServer server = sl.getServer();
			for (UUID listenerId : listeners) {
				ServerPlayer lp = server.getPlayerList().getPlayer(listenerId);
				if (lp != null && !lp.getUUID().equals(ownerId)) {
					ServerPlayNetworking.send(lp, stop);
				}
			}
		}
		// Remove disconnected player from other owners' listener sets
		for (Set<UUID> set : LISTENERS_BY_OWNER.values()) {
			set.remove(ownerId);
		}
	}

	public static void forceSyncPlayer(ServerPlayer owner) {
		syncPlayer(owner, true);
	}

	public static void pauseOtherSpeakersInHotbar(ServerPlayer player, int activeSlot) {
		Inventory inv = player.getInventory();
		for (int i = 0; i < 9; i++) {
			if (i == activeSlot) {
				continue;
			}
			ItemStack st = inv.getItem(i);
			if (st.getItem() instanceof PortableSpeakerItem) {
				SpeakerState state = PortableSpeakerItem.getState(st);
				if (state.playing()) {
					PortableSpeakerItem.setState(st, state.withPlaying(false, true));
				}
			}
		}
		if (activeSlot != PortableSpeakerItem.OFFHAND_SLOT_INDEX) {
			ItemStack off = player.getOffhandItem();
			if (off.getItem() instanceof PortableSpeakerItem) {
				SpeakerState state = PortableSpeakerItem.getState(off);
				if (state.playing()) {
					PortableSpeakerItem.setState(off, state.withPlaying(false, true));
				}
			}
		}
	}

	public static void handleCommand(ServerPlayer player, SpeakerPayloads.SpeakerCommandPayload cmd) {
		int slot = cmd.slotIndex();
		ItemStack stack = PortableSpeakerItem.findStackForSlot(player, slot);
		if (!(stack.getItem() instanceof PortableSpeakerItem)) {
			// Fallback: search for any active portable speaker in hotbar/offhand (e.g. TRACK_FINISHED)
			ActivePortable found = findActivePortable(player);
			if (found == null) {
				return;
			}
			slot = found.slotIndex();
			stack = PortableSpeakerItem.findStackForSlot(player, slot);
		}

		SpeakerState cur = PortableSpeakerItem.getState(stack);
		SpeakerState next = switch (cmd.action()) {
			case REPLACE_QUEUE -> cur.withReplacedQueue(cmd.tracks(), true);
			case APPEND_QUEUE -> cur.withAppendedTracks(cmd.tracks(), true);
			case TOGGLE_PLAY -> cur.withPlaying(!cur.playing(), true);
			case NEXT_TRACK -> cur.withNextTrack(false);
			case PREV_TRACK -> cur.withPreviousTrack();
			case SELECT_TRACK -> cur.withTrackSelected(cmd.intArg(), true);
			case REMOVE_TRACK -> cur.withTrackRemoved(cmd.intArg());
			case CLEAR_QUEUE -> cur.withReplacedQueue(List.of(), false);
			case SET_VOLUME -> cur.withVolume(cmd.floatArg());
			case SET_RANGE -> cur.withRange(cmd.intArg());
			case CYCLE_LOOP -> cur.withLoopMode(cur.loopMode().next());
			case TOGGLE_PERSONAL_ONLY -> cur.withPersonalOnly(!cur.personalOnly());
			case TRACK_FINISHED -> {
				if (cur.playing() && cur.playbackRevision() == cmd.longArg()) {
					yield cur.withNextTrack(true);
				}
				yield cur;
			}
		};

		if (!next.equals(cur)) {
			PortableSpeakerItem.setState(stack, next);
			if (next.playing()) {
				pauseOtherSpeakersInHotbar(player, slot);
			}
			syncPlayer(player, true);
		}
	}

	private static ActivePortable findActivePortable(ServerPlayer player) {
		// Prioritize offhand if playing, then selected slot, then rest of hotbar
		ItemStack off = player.getOffhandItem();
		if (off.getItem() instanceof PortableSpeakerItem) {
			SpeakerState s = PortableSpeakerItem.getState(off);
			if (s.playing() && !s.queue().isEmpty()) {
				return new ActivePortable(PortableSpeakerItem.OFFHAND_SLOT_INDEX, s);
			}
		}
		Inventory inv = player.getInventory();
		int selected = inv.getSelectedSlot();
		if (selected >= 0 && selected < 9) {
			ItemStack sel = inv.getItem(selected);
			if (sel.getItem() instanceof PortableSpeakerItem) {
				SpeakerState s = PortableSpeakerItem.getState(sel);
				if (s.playing() && !s.queue().isEmpty()) {
					return new ActivePortable(selected, s);
				}
			}
		}
		for (int i = 0; i < 9; i++) {
			ItemStack st = inv.getItem(i);
			if (st.getItem() instanceof PortableSpeakerItem) {
				SpeakerState s = PortableSpeakerItem.getState(st);
				if (s.playing() && !s.queue().isEmpty()) {
					return new ActivePortable(i, s);
				}
			}
		}
		return null;
	}

	private static void syncPlayer(ServerPlayer owner, boolean force) {
		UUID ownerId = owner.getUUID();
		String key = SpeakerPayloads.portableSpeakerKey(ownerId);
		ActivePortable active = findActivePortable(owner);

		if (active == null) {
			Set<UUID> previousListeners = LISTENERS_BY_OWNER.remove(ownerId);
			LAST_STATE_HASH.remove(ownerId);
			if (previousListeners != null && !previousListeners.isEmpty() && owner.level() instanceof ServerLevel sl) {
				SpeakerPayloads.StopSpeakerAudioPayload stop = new SpeakerPayloads.StopSpeakerAudioPayload(key);
				MinecraftServer server = sl.getServer();
				for (UUID listenerId : previousListeners) {
					ServerPlayer lp = server.getPlayerList().getPlayer(listenerId);
					if (lp != null) {
						ServerPlayNetworking.send(lp, stop);
					}
				}
			}
			return;
		}

		SpeakerState state = active.state();
		long hash = computeHash(state, active.slotIndex());
		Long prevHash = LAST_STATE_HASH.put(ownerId, hash);
		boolean stateChanged = force || prevHash == null || prevHash != hash;

		Set<UUID> prevListeners = LISTENERS_BY_OWNER.computeIfAbsent(ownerId, k -> new HashSet<>());
		Set<UUID> currentListeners = new HashSet<>();

		SpeakerPayloads.SyncSpeakerAudioPayload syncPayload = new SpeakerPayloads.SyncSpeakerAudioPayload(
			key, true, BlockPos.ZERO, ownerId, active.slotIndex(), state
		);

		// Owner always hears their own portable speaker
		currentListeners.add(ownerId);
		if (stateChanged || !prevListeners.contains(ownerId)) {
			ServerPlayNetworking.send(owner, syncPayload);
		}

		// Nearby players in same dimension hear it if not in personal-headphones mode
		if (!state.personalOnly() && owner.level() instanceof ServerLevel serverLevel) {
			double maxRadius = state.rangeBlocks() + 16.0D;
			double maxRadiusSq = maxRadius * maxRadius;
			for (ServerPlayer other : serverLevel.players()) {
				if (other.getUUID().equals(ownerId)) {
					continue;
				}
				if (other.distanceToSqr(owner) <= maxRadiusSq) {
					currentListeners.add(other.getUUID());
					if (stateChanged || !prevListeners.contains(other.getUUID())) {
						ServerPlayNetworking.send(other, syncPayload);
					}
				}
			}

			// Subtle musical note particles floating above the player carrying the boombox
			if (serverTicks % 30 == 0) {
				float color = ((serverTicks / 30) % 24) / 24.0F;
				serverLevel.sendParticles(
					ParticleTypes.NOTE,
					owner.getX() + (owner.getRandom().nextDouble() - 0.5D) * 0.6D,
					owner.getY() + owner.getBbHeight() + 0.35D,
					owner.getZ() + (owner.getRandom().nextDouble() - 0.5D) * 0.6D,
					0,
					color, 0.0D, 0.0D, 1.0D
				);
			}
		}

		// Stop playback on any listener who moved out of range or when switched to personal-only mode
		if (owner.level() instanceof ServerLevel sl) {
			SpeakerPayloads.StopSpeakerAudioPayload stop = new SpeakerPayloads.StopSpeakerAudioPayload(key);
			MinecraftServer server = sl.getServer();
			for (UUID oldId : prevListeners) {
				if (!currentListeners.contains(oldId)) {
					ServerPlayer lp = server.getPlayerList().getPlayer(oldId);
					if (lp != null) {
						ServerPlayNetworking.send(lp, stop);
					}
				}
			}
		}

		LISTENERS_BY_OWNER.put(ownerId, currentListeners);
	}

	private static long computeHash(SpeakerState s, int slotIndex) {
		long h = s.playbackRevision() * 31L + slotIndex;
		h = h * 31L + (s.playing() ? 1 : 0);
		h = h * 31L + s.currentIndex();
		h = h * 31L + Float.floatToIntBits(s.volume());
		h = h * 31L + s.rangeBlocks();
		h = h * 31L + s.loopMode().ordinal();
		h = h * 31L + (s.personalOnly() ? 1 : 0);
		h = h * 31L + s.queue().size();
		return h;
	}
}
