package com.cloudspeaker.block;

import com.cloudspeaker.music.LoopMode;
import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.music.TrackInfo;
import com.cloudspeaker.network.SpeakerPayloads;
import com.cloudspeaker.registry.ModBlockEntities;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * BlockEntity backing the 3D Cloud Speaker Block.
 * Persists queue/volume/range/loop state across world reloads and synchronizes playback to nearby players.
 */
public class CloudSpeakerBlockEntity extends BlockEntity {
	private SpeakerState speakerState = SpeakerState.EMPTY_BLOCK;
	private final Map<UUID, Long> syncedRevisions = new HashMap<>();
	private int tickCounter = 0;

	public CloudSpeakerBlockEntity(BlockPos pos, BlockState blockState) {
		super(ModBlockEntities.CLOUD_SPEAKER, pos, blockState);
	}

	public SpeakerState getSpeakerState() {
		return this.speakerState;
	}

	public String speakerKey() {
		String dim = this.level != null ? this.level.dimension().identifier().toString() : "minecraft:overworld";
		return SpeakerPayloads.blockSpeakerKey(dim, this.worldPosition);
	}

	public void applyState(SpeakerState nextState) {
		this.speakerState = nextState == null ? SpeakerState.EMPTY_BLOCK : nextState;
		this.setChanged();

		if (this.level != null && !this.level.isClientSide()) {
			BlockState bs = this.getBlockState();
			boolean shouldShowPlaying = this.speakerState.playing() && !this.speakerState.queue().isEmpty();
			if (bs.hasProperty(CloudSpeakerBlock.PLAYING) && bs.getValue(CloudSpeakerBlock.PLAYING) != shouldShowPlaying) {
				this.level.setBlock(this.worldPosition, bs.setValue(CloudSpeakerBlock.PLAYING, shouldShowPlaying), Block.UPDATE_ALL);
			} else {
				this.level.sendBlockUpdated(this.worldPosition, bs, bs, Block.UPDATE_CLIENTS);
			}
			this.level.updateNeighbourForOutputSignal(this.worldPosition, bs.getBlock());
			broadcastAudioState(true);
		}
	}

	public void handleCommand(SpeakerPayloads.SpeakerCommandPayload cmd) {
		SpeakerState cur = this.speakerState;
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
			case TOGGLE_PERSONAL_ONLY -> cur; // Blocks always play spatially
			case TRACK_FINISHED -> {
				if (cur.playing() && cur.playbackRevision() == cmd.longArg()) {
					yield cur.withNextTrack(true);
				}
				yield cur;
			}
		};
		if (!next.equals(cur)) {
			applyState(next);
		}
	}

	public void toggleFromRedstone() {
		if (this.speakerState.queue().isEmpty()) {
			return;
		}
		applyState(this.speakerState.withPlaying(!this.speakerState.playing(), true));
	}

	public void broadcastStopToAll() {
		if (!(this.level instanceof ServerLevel serverLevel)) {
			return;
		}
		SpeakerPayloads.StopSpeakerAudioPayload stop = new SpeakerPayloads.StopSpeakerAudioPayload(speakerKey());
		for (ServerPlayer player : serverLevel.players()) {
			ServerPlayNetworking.send(player, stop);
		}
		this.syncedRevisions.clear();
	}

	private void broadcastAudioState(boolean forceAllNearby) {
		if (!(this.level instanceof ServerLevel serverLevel)) {
			return;
		}
		String key = speakerKey();
		double syncRadius = this.speakerState.rangeBlocks() + 20.0D;
		double syncRadiusSq = syncRadius * syncRadius;
		long stateTag = computeSyncHash(this.speakerState);

		if (!this.speakerState.playing() || this.speakerState.queue().isEmpty()) {
			if (!this.syncedRevisions.isEmpty() || forceAllNearby) {
				SpeakerPayloads.SyncSpeakerAudioPayload payload = new SpeakerPayloads.SyncSpeakerAudioPayload(
					key, false, this.worldPosition, new UUID(0L, 0L), -1, this.speakerState
				);
				for (ServerPlayer player : serverLevel.players()) {
					if (forceAllNearby || this.syncedRevisions.containsKey(player.getUUID())) {
						ServerPlayNetworking.send(player, payload);
					}
				}
				this.syncedRevisions.clear();
			}
			return;
		}

		SpeakerPayloads.SyncSpeakerAudioPayload payload = new SpeakerPayloads.SyncSpeakerAudioPayload(
			key, false, this.worldPosition, new UUID(0L, 0L), -1, this.speakerState
		);
		SpeakerPayloads.StopSpeakerAudioPayload stopPayload = new SpeakerPayloads.StopSpeakerAudioPayload(key);

		for (ServerPlayer player : serverLevel.players()) {
			double distSq = player.distanceToSqr(
				this.worldPosition.getX() + 0.5D,
				this.worldPosition.getY() + 0.5D,
				this.worldPosition.getZ() + 0.5D
			);
			UUID pid = player.getUUID();
			if (distSq <= syncRadiusSq) {
				Long prev = this.syncedRevisions.get(pid);
				if (forceAllNearby || prev == null || prev != stateTag) {
					ServerPlayNetworking.send(player, payload);
					this.syncedRevisions.put(pid, stateTag);
				}
			} else if (this.syncedRevisions.remove(pid) != null) {
				ServerPlayNetworking.send(player, stopPayload);
			}
		}

		// Clean up disconnected players
		Iterator<UUID> it = this.syncedRevisions.keySet().iterator();
		while (it.hasNext()) {
			UUID pid = it.next();
			if (serverLevel.getServer().getPlayerList().getPlayer(pid) == null) {
				it.remove();
			}
		}
	}

	private static long computeSyncHash(SpeakerState s) {
		long h = s.playbackRevision() * 31L;
		h = h * 31L + (s.playing() ? 1 : 0);
		h = h * 31L + s.currentIndex();
		h = h * 31L + Float.floatToIntBits(s.volume());
		h = h * 31L + s.rangeBlocks();
		h = h * 31L + s.loopMode().ordinal();
		h = h * 31L + s.queue().size();
		return h;
	}

	public static void serverTick(Level level, BlockPos pos, BlockState state, CloudSpeakerBlockEntity be) {
		be.tickCounter++;
		if (be.tickCounter % 15 == 0) {
			if (be.speakerState.playing() && !be.speakerState.queue().isEmpty()) {
				be.broadcastAudioState(false);
				if (level instanceof ServerLevel serverLevel && be.tickCounter % 30 == 0) {
					float noteColor = ((be.tickCounter / 30) % 24) / 24.0F;
					serverLevel.sendParticles(
						ParticleTypes.NOTE,
						pos.getX() + 0.5D + (level.getRandom().nextDouble() - 0.5D) * 0.45D,
						pos.getY() + 1.12D,
						pos.getZ() + 0.5D + (level.getRandom().nextDouble() - 0.5D) * 0.45D,
						0,
						noteColor, 0.0D, 0.0D, 1.0D
					);
				}
			}
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		this.speakerState.saveTo(output);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.speakerState = SpeakerState.loadFrom(input, SpeakerState.EMPTY_BLOCK);
	}

	@Override
	public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
		return this.saveCustomOnly(registries);
	}

	@Override
	public Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}
}
