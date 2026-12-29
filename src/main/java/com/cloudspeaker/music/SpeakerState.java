package com.cloudspeaker.music;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Unified playback state shared by the 3D Speaker BlockEntity, Portable Speaker ItemStack component,
 * client GUI, and multiplayer sync payloads.
 */
public record SpeakerState(
	List<TrackInfo> queue,
	int currentIndex,
	boolean playing,
	long playbackRevision,
	float volume,
	int rangeBlocks,
	LoopMode loopMode,
	boolean personalOnly
) {
	public static final int MAX_QUEUE_SIZE = 100;
	public static final int MIN_RANGE = 6;
	public static final int MAX_RANGE = 96;

	public static final SpeakerState EMPTY_BLOCK = new SpeakerState(
		List.of(), 0, false, 0L, 1.0F, 36, LoopMode.LIST_LOOP, false
	);

	public static final SpeakerState EMPTY_PORTABLE = new SpeakerState(
		List.of(), 0, false, 0L, 1.0F, 24, LoopMode.LIST_LOOP, false
	);

	public static final Codec<SpeakerState> CODEC = RecordCodecBuilder.create(instance ->
		instance.group(
			TrackInfo.CODEC.listOf().optionalFieldOf("queue", List.of()).forGetter(SpeakerState::queue),
			Codec.INT.optionalFieldOf("current_index", 0).forGetter(SpeakerState::currentIndex),
			Codec.BOOL.optionalFieldOf("playing", false).forGetter(SpeakerState::playing),
			Codec.LONG.optionalFieldOf("playback_revision", 0L).forGetter(SpeakerState::playbackRevision),
			Codec.FLOAT.optionalFieldOf("volume", 1.0F).forGetter(SpeakerState::volume),
			Codec.INT.optionalFieldOf("range_blocks", 36).forGetter(SpeakerState::rangeBlocks),
			LoopMode.CODEC.optionalFieldOf("loop_mode", LoopMode.LIST_LOOP).forGetter(SpeakerState::loopMode),
			Codec.BOOL.optionalFieldOf("personal_only", false).forGetter(SpeakerState::personalOnly)
		).apply(instance, SpeakerState::new)
	);

	public static final StreamCodec<FriendlyByteBuf, SpeakerState> STREAM_CODEC = new StreamCodec<>() {
		@Override
		public SpeakerState decode(FriendlyByteBuf buf) {
			int count = Math.max(0, Math.min(MAX_QUEUE_SIZE, buf.readVarInt()));
			List<TrackInfo> list = new ArrayList<>(count);
			for (int i = 0; i < count; i++) {
				list.add(TrackInfo.STREAM_CODEC.decode(buf));
			}
			int currentIndex = buf.readVarInt();
			boolean playing = buf.readBoolean();
			long revision = buf.readVarLong();
			float volume = buf.readFloat();
			int rangeBlocks = buf.readVarInt();
			LoopMode loopMode = LoopMode.STREAM_CODEC.decode(buf);
			boolean personalOnly = buf.readBoolean();
			return new SpeakerState(list, currentIndex, playing, revision, volume, rangeBlocks, loopMode, personalOnly);
		}

		@Override
		public void encode(FriendlyByteBuf buf, SpeakerState value) {
			int count = Math.min(MAX_QUEUE_SIZE, value.queue.size());
			buf.writeVarInt(count);
			for (int i = 0; i < count; i++) {
				TrackInfo.STREAM_CODEC.encode(buf, value.queue.get(i));
			}
			buf.writeVarInt(value.currentIndex);
			buf.writeBoolean(value.playing);
			buf.writeVarLong(value.playbackRevision);
			buf.writeFloat(value.volume);
			buf.writeVarInt(value.rangeBlocks);
			LoopMode.STREAM_CODEC.encode(buf, value.loopMode);
			buf.writeBoolean(value.personalOnly);
		}
	};

	public SpeakerState {
		List<TrackInfo> sanitized = queue == null ? List.of()
			: queue.size() > MAX_QUEUE_SIZE ? List.copyOf(queue.subList(0, MAX_QUEUE_SIZE)) : List.copyOf(queue);
		queue = sanitized;
		if (queue.isEmpty()) {
			currentIndex = 0;
			playing = false;
		} else {
			currentIndex = Math.max(0, Math.min(queue.size() - 1, currentIndex));
		}
		volume = Math.max(0.0F, Math.min(1.5F, Float.isFinite(volume) ? volume : 1.0F));
		rangeBlocks = Math.max(MIN_RANGE, Math.min(MAX_RANGE, rangeBlocks));
		loopMode = loopMode == null ? LoopMode.LIST_LOOP : loopMode;
	}

	public Optional<TrackInfo> currentTrack() {
		if (this.queue.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(this.queue.get(this.currentIndex));
	}

	public SpeakerState withPlaying(boolean nowPlaying, boolean bumpRevision) {
		if (this.queue.isEmpty()) {
			return new SpeakerState(this.queue, 0, false, this.playbackRevision + (bumpRevision ? 1 : 0),
				this.volume, this.rangeBlocks, this.loopMode, this.personalOnly);
		}
		return new SpeakerState(
			this.queue,
			this.currentIndex,
			nowPlaying,
			this.playbackRevision + (bumpRevision ? 1L : 0L),
			this.volume,
			this.rangeBlocks,
			this.loopMode,
			this.personalOnly
		);
	}

	public SpeakerState withReplacedQueue(List<TrackInfo> newTracks, boolean autoPlay) {
		if (newTracks == null || newTracks.isEmpty()) {
			return new SpeakerState(List.of(), 0, false, this.playbackRevision + 1L,
				this.volume, this.rangeBlocks, this.loopMode, this.personalOnly);
		}
		return new SpeakerState(
			newTracks,
			0,
			autoPlay,
			this.playbackRevision + 1L,
			this.volume,
			this.rangeBlocks,
			this.loopMode,
			this.personalOnly
		);
	}

	public SpeakerState withAppendedTracks(List<TrackInfo> extraTracks, boolean startIfIdle) {
		if (extraTracks == null || extraTracks.isEmpty()) {
			return this;
		}
		List<TrackInfo> merged = new ArrayList<>(this.queue);
		for (TrackInfo t : extraTracks) {
			if (merged.size() >= MAX_QUEUE_SIZE) {
				break;
			}
			merged.add(t);
		}
		boolean wasEmpty = this.queue.isEmpty();
		boolean shouldPlay = this.playing || (wasEmpty && startIfIdle);
		long nextRev = (wasEmpty && shouldPlay) ? this.playbackRevision + 1L : this.playbackRevision;
		return new SpeakerState(
			merged,
			wasEmpty ? 0 : this.currentIndex,
			shouldPlay,
			nextRev,
			this.volume,
			this.rangeBlocks,
			this.loopMode,
			this.personalOnly
		);
	}

	public SpeakerState withTrackSelected(int index, boolean playNow) {
		if (this.queue.isEmpty()) {
			return this;
		}
		int clamped = Math.max(0, Math.min(this.queue.size() - 1, index));
		return new SpeakerState(
			this.queue,
			clamped,
			playNow,
			this.playbackRevision + 1L,
			this.volume,
			this.rangeBlocks,
			this.loopMode,
			this.personalOnly
		);
	}

	public SpeakerState withTrackRemoved(int index) {
		if (index < 0 || index >= this.queue.size()) {
			return this;
		}
		List<TrackInfo> updated = new ArrayList<>(this.queue);
		updated.remove(index);
		if (updated.isEmpty()) {
			return new SpeakerState(List.of(), 0, false, this.playbackRevision + 1L,
				this.volume, this.rangeBlocks, this.loopMode, this.personalOnly);
		}
		int nextIdx = this.currentIndex;
		boolean removedCurrent = (index == this.currentIndex);
		if (index < this.currentIndex) {
			nextIdx--;
		} else if (nextIdx >= updated.size()) {
			nextIdx = 0;
		}
		return new SpeakerState(
			updated,
			nextIdx,
			this.playing,
			this.playbackRevision + (removedCurrent ? 1L : 0L),
			this.volume,
			this.rangeBlocks,
			this.loopMode,
			this.personalOnly
		);
	}

	public SpeakerState withNextTrack(boolean triggeredByTrackEnd) {
		if (this.queue.isEmpty()) {
			return this.withPlaying(false, true);
		}
		if (triggeredByTrackEnd && this.loopMode == LoopMode.SINGLE_LOOP) {
			return new SpeakerState(
				this.queue, this.currentIndex, true, this.playbackRevision + 1L,
				this.volume, this.rangeBlocks, this.loopMode, this.personalOnly
			);
		}
		int nextIdx = this.currentIndex + 1;
		if (nextIdx >= this.queue.size()) {
			if (triggeredByTrackEnd && this.loopMode == LoopMode.PLAY_ONCE) {
				return new SpeakerState(
					this.queue, this.currentIndex, false, this.playbackRevision + 1L,
					this.volume, this.rangeBlocks, this.loopMode, this.personalOnly
				);
			}
			nextIdx = 0;
		}
		return new SpeakerState(
			this.queue, nextIdx, true, this.playbackRevision + 1L,
			this.volume, this.rangeBlocks, this.loopMode, this.personalOnly
		);
	}

	public SpeakerState withPreviousTrack() {
		if (this.queue.isEmpty()) {
			return this;
		}
		int prevIdx = this.currentIndex - 1;
		if (prevIdx < 0) {
			prevIdx = this.queue.size() - 1;
		}
		return new SpeakerState(
			this.queue, prevIdx, true, this.playbackRevision + 1L,
			this.volume, this.rangeBlocks, this.loopMode, this.personalOnly
		);
	}

	public SpeakerState withVolume(float newVolume) {
		return new SpeakerState(
			this.queue, this.currentIndex, this.playing, this.playbackRevision,
			newVolume, this.rangeBlocks, this.loopMode, this.personalOnly
		);
	}

	public SpeakerState withRange(int newRange) {
		return new SpeakerState(
			this.queue, this.currentIndex, this.playing, this.playbackRevision,
			this.volume, newRange, this.loopMode, this.personalOnly
		);
	}

	public SpeakerState withLoopMode(LoopMode newMode) {
		return new SpeakerState(
			this.queue, this.currentIndex, this.playing, this.playbackRevision,
			this.volume, this.rangeBlocks, newMode, this.personalOnly
		);
	}

	public SpeakerState withPersonalOnly(boolean personal) {
		return new SpeakerState(
			this.queue, this.currentIndex, this.playing, this.playbackRevision,
			this.volume, this.rangeBlocks, this.loopMode, personal
		);
	}

	public void saveTo(ValueOutput output) {
		output.store("SpeakerState", CODEC, this);
	}

	public static SpeakerState loadFrom(ValueInput input, SpeakerState fallback) {
		return input.read("SpeakerState", CODEC).orElse(fallback);
	}

	public CompoundTag toTag() {
		CompoundTag tag = new CompoundTag();
		ListTag list = new ListTag();
		for (TrackInfo track : this.queue) {
			list.add(track.toTag());
		}
		tag.put("Queue", list);
		tag.putInt("CurrentIndex", this.currentIndex);
		tag.putBoolean("Playing", this.playing);
		tag.putLong("PlaybackRevision", this.playbackRevision);
		tag.putFloat("Volume", this.volume);
		tag.putInt("RangeBlocks", this.rangeBlocks);
		tag.putString("LoopMode", this.loopMode.getSerializedName());
		tag.putBoolean("PersonalOnly", this.personalOnly);
		return tag;
	}

	public static SpeakerState fromTag(CompoundTag tag, SpeakerState fallback) {
		if (tag == null || tag.isEmpty()) {
			return fallback;
		}
		List<TrackInfo> tracks = new ArrayList<>();
		ListTag list = tag.getListOrEmpty("Queue");
		for (int i = 0; i < list.size() && tracks.size() < MAX_QUEUE_SIZE; i++) {
			Tag entry = list.get(i);
			if (entry instanceof CompoundTag ct) {
				tracks.add(TrackInfo.fromTag(ct));
			}
		}
		return new SpeakerState(
			tracks,
			tag.getIntOr("CurrentIndex", fallback.currentIndex),
			tag.getBooleanOr("Playing", fallback.playing),
			tag.getLongOr("PlaybackRevision", fallback.playbackRevision),
			tag.getFloatOr("Volume", fallback.volume),
			tag.getIntOr("RangeBlocks", fallback.rangeBlocks),
			LoopMode.byName(tag.getStringOr("LoopMode", fallback.loopMode.getSerializedName())),
			tag.getBooleanOr("PersonalOnly", fallback.personalOnly)
		);
	}
}
