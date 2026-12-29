package com.cloudspeaker.client.audio;

import com.cloudspeaker.client.gui.CloudSpeakerScreen;
import com.cloudspeaker.music.SpeakerConfig;
import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.music.TrackInfo;
import com.cloudspeaker.network.SpeakerPayloads;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Client-side orchestrator for all active 3D Speaker Blocks and Portable Speakers.
 * Ticked on the client main thread so OpenAL calls stay context-safe and 3D positions track smoothly.
 */
public final class ClientAudioManager {
	private static final int MAX_CONCURRENT_CHANNELS = 6;
	private static final ClientAudioManager INSTANCE = new ClientAudioManager();

	private static final class SpeakerEntry {
		final String speakerKey;
		boolean isPortable;
		BlockPos blockPos;
		UUID ownerUuid;
		int slotIndex;
		SpeakerState state;
		OpenAlSpeakerChannel channel;
		long reportedFinishedRevision = -1L;
		long lastNotifiedRevision = -1L;

		SpeakerEntry(String speakerKey, boolean isPortable, BlockPos blockPos, UUID ownerUuid, int slotIndex, SpeakerState state) {
			this.speakerKey = speakerKey;
			this.isPortable = isPortable;
			this.blockPos = blockPos;
			this.ownerUuid = ownerUuid;
			this.slotIndex = slotIndex;
			this.state = state;
		}
	}

	private final Map<String, SpeakerEntry> entries = new HashMap<>();

	private ClientAudioManager() {
	}

	public static ClientAudioManager getInstance() {
		return INSTANCE;
	}

	public void handleSync(SpeakerPayloads.SyncSpeakerAudioPayload payload) {
		SpeakerEntry entry = this.entries.get(payload.speakerKey());
		if (entry == null) {
			entry = new SpeakerEntry(
				payload.speakerKey(),
				payload.isPortable(),
				payload.blockPos(),
				payload.ownerUuid(),
				payload.slotIndex(),
				payload.state()
			);
			this.entries.put(payload.speakerKey(), entry);
		} else {
			entry.isPortable = payload.isPortable();
			entry.blockPos = payload.blockPos();
			entry.ownerUuid = payload.ownerUuid();
			entry.slotIndex = payload.slotIndex();
			entry.state = payload.state();
		}

		if (!payload.state().playing() || payload.state().queue().isEmpty()) {
			closeChannel(entry);
		}

		// Live-update open speaker GUI if inspecting this speaker
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof CloudSpeakerScreen screen && screen.matchesKey(payload.speakerKey())) {
			screen.applySyncedState(payload.state());
		}
	}

	public void handleStop(String speakerKey) {
		SpeakerEntry removed = this.entries.remove(speakerKey);
		if (removed != null) {
			closeChannel(removed);
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof CloudSpeakerScreen screen && screen.matchesKey(speakerKey)) {
			screen.onStoppedFromServer();
		}
	}

	public void stopAll() {
		for (SpeakerEntry entry : this.entries.values()) {
			closeChannel(entry);
		}
		this.entries.clear();
	}

	public String getStatusText(String speakerKey) {
		SpeakerEntry entry = this.entries.get(speakerKey);
		if (entry == null) {
			return "";
		}
		if (entry.channel != null) {
			return entry.channel.getStatusText();
		}
		if (entry.state != null && entry.state.playing()) {
			return "等待缓冲...";
		}
		return "";
	}

	public boolean isFailed(String speakerKey) {
		SpeakerEntry entry = this.entries.get(speakerKey);
		return entry != null && entry.channel != null && entry.channel.isFailed();
	}

	public double getPlayedSeconds(String speakerKey) {
		SpeakerEntry entry = this.entries.get(speakerKey);
		return (entry != null && entry.channel != null) ? entry.channel.getPlayedSeconds() : 0.0D;
	}

	public void tick(Minecraft mc) {
		if (mc.level == null || mc.player == null) {
			if (!this.entries.isEmpty()) {
				stopAll();
			}
			return;
		}

		Vec3 listenerPos = mc.gameRenderer.mainCamera().position();
		float mcRecordsVolume = mc.options.getFinalSoundSourceVolume(SoundSource.RECORDS);
		SpeakerConfig config = SpeakerConfig.get();
		boolean gamePaused = config.pauseWhenGamePaused && mc.isPaused();

		// Prioritize closest playing speakers if more than MAX_CONCURRENT_CHANNELS exist
		List<SpeakerEntry> activeCandidates = new ArrayList<>();
		Iterator<Map.Entry<String, SpeakerEntry>> it = this.entries.entrySet().iterator();
		while (it.hasNext()) {
			SpeakerEntry entry = it.next().getValue();
			if (!entry.state.playing() || entry.state.queue().isEmpty()) {
				closeChannel(entry);
				continue;
			}
			Vec3 pos = resolveSpeakerPosition(mc, entry);
			if (pos == null) {
				closeChannel(entry);
				continue;
			}
			boolean isSelfPortable = entry.isPortable && mc.player.getUUID().equals(entry.ownerUuid);
			double dist = isSelfPortable ? 0.0D : pos.distanceTo(listenerPos);
			if (!isSelfPortable && dist > entry.state.rangeBlocks() + 12.0D) {
				closeChannel(entry);
				continue;
			}
			activeCandidates.add(entry);
		}

		activeCandidates.sort(Comparator.comparingDouble(e -> {
			if (e.isPortable && mc.player.getUUID().equals(e.ownerUuid)) {
				return -1.0D;
			}
			Vec3 pos = resolveSpeakerPosition(mc, e);
			return pos == null ? Double.MAX_VALUE : pos.distanceToSqr(listenerPos);
		}));

		for (int i = 0; i < activeCandidates.size(); i++) {
			SpeakerEntry entry = activeCandidates.get(i);
			if (i >= MAX_CONCURRENT_CHANNELS) {
				closeChannel(entry);
				continue;
			}

			Optional<TrackInfo> trackOpt = entry.state.currentTrack();
			if (trackOpt.isEmpty()) {
				closeChannel(entry);
				continue;
			}
			TrackInfo track = trackOpt.get();
			boolean isSelfPortable = entry.isPortable && mc.player.getUUID().equals(entry.ownerUuid);
			boolean spatial3d = !isSelfPortable;

			// Recreate channel if track, revision, or spatial mode changed
			if (entry.channel == null
				|| entry.channel.revision() != entry.state.playbackRevision()
				|| !entry.channel.track().canonicalKey().equals(track.canonicalKey())
				|| entry.channel.isSpatial3d() != spatial3d) {
				closeChannel(entry);
				entry.channel = new OpenAlSpeakerChannel(track, entry.state.playbackRevision(), spatial3d);

				if (config.showNowPlayingNotice
					&& entry.lastNotifiedRevision != entry.state.playbackRevision()
					&& (isSelfPortable || resolveSpeakerPosition(mc, entry).distanceTo(listenerPos) <= entry.state.rangeBlocks())) {
					entry.lastNotifiedRevision = entry.state.playbackRevision();
					mc.player.sendOverlayMessage(
						Component.literal("♪ 正在播放: " + track.displayLabel()).withStyle(ChatFormatting.AQUA)
					);
				}
			}

			Vec3 sourcePos = resolveSpeakerPosition(mc, entry);
			if (sourcePos == null) {
				closeChannel(entry);
				continue;
			}

			entry.channel.tick(
				sourcePos,
				listenerPos,
				entry.state.volume(),
				entry.state.rangeBlocks(),
				mcRecordsVolume,
				config.localGainMultiplier,
				gamePaused
			);

			// Notify server when a track naturally finishes so the queue advances automatically
			if (entry.channel.isCompleted() && entry.reportedFinishedRevision != entry.state.playbackRevision()) {
				entry.reportedFinishedRevision = entry.state.playbackRevision();
				boolean canReport = !entry.isPortable || isSelfPortable;
				if (canReport && ClientPlayNetworking.canSend(SpeakerPayloads.SpeakerCommandPayload.TYPE)) {
					ClientPlayNetworking.send(new SpeakerPayloads.SpeakerCommandPayload(
						entry.isPortable,
						entry.blockPos,
						entry.slotIndex,
						SpeakerPayloads.CommandAction.TRACK_FINISHED,
						List.of(),
						0,
						0.0F,
						entry.state.playbackRevision()
					));
				}
			}
		}
	}

	private static Vec3 resolveSpeakerPosition(Minecraft mc, SpeakerEntry entry) {
		if (!entry.isPortable) {
			return Vec3.atCenterOf(entry.blockPos);
		}
		if (mc.level == null) {
			return null;
		}
		if (mc.player != null && mc.player.getUUID().equals(entry.ownerUuid)) {
			return mc.player.getEyePosition();
		}
		Player other = mc.level.getPlayerByUUID(entry.ownerUuid);
		return other != null ? other.getEyePosition() : null;
	}

	private static void closeChannel(SpeakerEntry entry) {
		if (entry.channel != null) {
			entry.channel.close();
			entry.channel = null;
		}
	}
}
