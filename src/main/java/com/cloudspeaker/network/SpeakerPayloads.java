package com.cloudspeaker.network;

import com.cloudspeaker.CloudSpeakerMod;
import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.music.TrackInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Custom Fabric 26.4.1 networking payloads for speaker GUI open, control commands, and multiplayer audio sync.
 */
public final class SpeakerPayloads {
	private SpeakerPayloads() {
	}

	public enum CommandAction {
		REPLACE_QUEUE,
		APPEND_QUEUE,
		TOGGLE_PLAY,
		NEXT_TRACK,
		PREV_TRACK,
		SELECT_TRACK,
		REMOVE_TRACK,
		CLEAR_QUEUE,
		SET_VOLUME,
		SET_RANGE,
		CYCLE_LOOP,
		TOGGLE_PERSONAL_ONLY,
		TRACK_FINISHED
	}

	/**
	 * Client -> Server: user action from the speaker GUI or automatic end-of-track notification.
	 */
	public record SpeakerCommandPayload(
		boolean isPortable,
		BlockPos blockPos,
		int slotIndex,
		CommandAction action,
		List<TrackInfo> tracks,
		int intArg,
		float floatArg,
		long longArg
	) implements CustomPacketPayload {
		public static final Type<SpeakerCommandPayload> TYPE =
			new Type<>(CloudSpeakerMod.id("speaker_command"));

		public static final StreamCodec<RegistryFriendlyByteBuf, SpeakerCommandPayload> STREAM_CODEC = new StreamCodec<>() {
			@Override
			public SpeakerCommandPayload decode(RegistryFriendlyByteBuf buf) {
				boolean isPortable = buf.readBoolean();
				BlockPos pos = buf.readBlockPos();
				int slot = buf.readVarInt();
				int actionOrdinal = buf.readVarInt();
				CommandAction[] actions = CommandAction.values();
				CommandAction action = actions[Math.floorMod(actionOrdinal, actions.length)];
				int trackCount = Math.max(0, Math.min(SpeakerState.MAX_QUEUE_SIZE, buf.readVarInt()));
				List<TrackInfo> tracks = new ArrayList<>(trackCount);
				for (int i = 0; i < trackCount; i++) {
					tracks.add(TrackInfo.STREAM_CODEC.decode(buf));
				}
				int intArg = buf.readVarInt();
				float floatArg = buf.readFloat();
				long longArg = buf.readVarLong();
				return new SpeakerCommandPayload(isPortable, pos, slot, action, tracks, intArg, floatArg, longArg);
			}

			@Override
			public void encode(RegistryFriendlyByteBuf buf, SpeakerCommandPayload p) {
				buf.writeBoolean(p.isPortable);
				buf.writeBlockPos(p.blockPos);
				buf.writeVarInt(p.slotIndex);
				buf.writeVarInt(p.action.ordinal());
				int count = Math.min(SpeakerState.MAX_QUEUE_SIZE, p.tracks.size());
				buf.writeVarInt(count);
				for (int i = 0; i < count; i++) {
					TrackInfo.STREAM_CODEC.encode(buf, p.tracks.get(i));
				}
				buf.writeVarInt(p.intArg);
				buf.writeFloat(p.floatArg);
				buf.writeVarLong(p.longArg);
			}
		};

		@Override
		public Type<SpeakerCommandPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Server -> Client: opens the Cloud Speaker GUI screen with fresh state.
	 */
	public record OpenSpeakerScreenPayload(
		boolean isPortable,
		BlockPos blockPos,
		int slotIndex,
		String speakerKey,
		SpeakerState state
	) implements CustomPacketPayload {
		public static final Type<OpenSpeakerScreenPayload> TYPE =
			new Type<>(CloudSpeakerMod.id("open_speaker_screen"));

		public static final StreamCodec<RegistryFriendlyByteBuf, OpenSpeakerScreenPayload> STREAM_CODEC = new StreamCodec<>() {
			@Override
			public OpenSpeakerScreenPayload decode(RegistryFriendlyByteBuf buf) {
				boolean isPortable = buf.readBoolean();
				BlockPos pos = buf.readBlockPos();
				int slot = buf.readVarInt();
				String key = buf.readUtf(256);
				SpeakerState state = SpeakerState.STREAM_CODEC.decode(buf);
				return new OpenSpeakerScreenPayload(isPortable, pos, slot, key, state);
			}

			@Override
			public void encode(RegistryFriendlyByteBuf buf, OpenSpeakerScreenPayload p) {
				buf.writeBoolean(p.isPortable);
				buf.writeBlockPos(p.blockPos);
				buf.writeVarInt(p.slotIndex);
				buf.writeUtf(p.speakerKey, 256);
				SpeakerState.STREAM_CODEC.encode(buf, p.state);
			}
		};

		@Override
		public Type<OpenSpeakerScreenPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Server -> Client: synchronizes live audio state for either a placed Speaker Block or a Portable Speaker.
	 */
	public record SyncSpeakerAudioPayload(
		String speakerKey,
		boolean isPortable,
		BlockPos blockPos,
		UUID ownerUuid,
		int slotIndex,
		SpeakerState state
	) implements CustomPacketPayload {
		public static final Type<SyncSpeakerAudioPayload> TYPE =
			new Type<>(CloudSpeakerMod.id("sync_speaker_audio"));

		private static final UUID ZERO_UUID = new UUID(0L, 0L);

		public static final StreamCodec<RegistryFriendlyByteBuf, SyncSpeakerAudioPayload> STREAM_CODEC = new StreamCodec<>() {
			@Override
			public SyncSpeakerAudioPayload decode(RegistryFriendlyByteBuf buf) {
				String key = buf.readUtf(256);
				boolean isPortable = buf.readBoolean();
				BlockPos pos = buf.readBlockPos();
				UUID owner = UUIDUtil.STREAM_CODEC.decode(buf);
				int slotIndex = buf.readVarInt();
				SpeakerState state = SpeakerState.STREAM_CODEC.decode(buf);
				return new SyncSpeakerAudioPayload(key, isPortable, pos, owner, slotIndex, state);
			}

			@Override
			public void encode(RegistryFriendlyByteBuf buf, SyncSpeakerAudioPayload p) {
				buf.writeUtf(p.speakerKey, 256);
				buf.writeBoolean(p.isPortable);
				buf.writeBlockPos(p.blockPos);
				UUIDUtil.STREAM_CODEC.encode(buf, p.ownerUuid == null ? ZERO_UUID : p.ownerUuid);
				buf.writeVarInt(p.slotIndex);
				SpeakerState.STREAM_CODEC.encode(buf, p.state);
			}
		};

		@Override
		public Type<SyncSpeakerAudioPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Server -> Client: immediately terminates a live audio channel (block broken, item stowed, player disconnected).
	 */
	public record StopSpeakerAudioPayload(String speakerKey) implements CustomPacketPayload {
		public static final Type<StopSpeakerAudioPayload> TYPE =
			new Type<>(CloudSpeakerMod.id("stop_speaker_audio"));

		public static final StreamCodec<RegistryFriendlyByteBuf, StopSpeakerAudioPayload> STREAM_CODEC =
			CustomPacketPayload.codec(
				(payload, buf) -> buf.writeUtf(payload.speakerKey, 256),
				buf -> new StopSpeakerAudioPayload(buf.readUtf(256))
			);

		@Override
		public Type<StopSpeakerAudioPayload> type() {
			return TYPE;
		}
	}

	public static String blockSpeakerKey(String dimensionId, BlockPos pos) {
		return "block:" + dimensionId + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
	}

	public static String portableSpeakerKey(UUID playerUuid) {
		return "portable:" + playerUuid;
	}

	public static void registerPayloadTypes() {
		PayloadTypeRegistry.serverboundPlay().register(SpeakerCommandPayload.TYPE, SpeakerCommandPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(OpenSpeakerScreenPayload.TYPE, OpenSpeakerScreenPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(SyncSpeakerAudioPayload.TYPE, SyncSpeakerAudioPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(StopSpeakerAudioPayload.TYPE, StopSpeakerAudioPayload.STREAM_CODEC);
	}
}
