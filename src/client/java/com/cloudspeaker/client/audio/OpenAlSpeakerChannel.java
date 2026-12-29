package com.cloudspeaker.client.audio;

import com.cloudspeaker.music.PcmAudioUtils;
import com.cloudspeaker.music.TrackInfo;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;

/**
 * One live OpenAL streaming playback channel bound to either a 3D Speaker Block or a Portable Speaker.
 * Uses Minecraft's active OpenAL context directly so 3D spatialization matches the player's camera listener.
 */
public final class OpenAlSpeakerChannel implements AutoCloseable {
	private static final int BUFFER_POOL_SIZE = 10;

	private final TrackInfo track;
	private final long revision;
	private final boolean spatial3d;
	private final AudioStreamPipeline pipeline;

	private long boundContext = 0L;
	private int sourceId = 0;
	private final int[] bufferIds = new int[BUFFER_POOL_SIZE];
	private final Deque<Integer> freeBuffers = new ArrayDeque<>(BUFFER_POOL_SIZE);
	private boolean initializedAl = false;
	private boolean startedPlayback = false;
	private boolean pausedByGame = false;
	private double playedSeconds = 0.0D;
	private boolean completed = false;

	public OpenAlSpeakerChannel(TrackInfo track, long revision, boolean spatial3d) {
		this.track = track;
		this.revision = revision;
		this.spatial3d = spatial3d;
		// OpenAL only spatializes MONO buffers in 3D; self portable mode keeps full STEREO16!
		this.pipeline = new AudioStreamPipeline(track, spatial3d);
	}

	public TrackInfo track() {
		return this.track;
	}

	public long revision() {
		return this.revision;
	}

	public boolean isSpatial3d() {
		return this.spatial3d;
	}

	public boolean isCompleted() {
		return this.completed;
	}

	public boolean isFailed() {
		return this.pipeline.isFailed();
	}

	public boolean isBuffering() {
		return !this.startedPlayback && !this.pipeline.isFailed() && !this.completed;
	}

	public double getPlayedSeconds() {
		return this.playedSeconds;
	}

	public String getStatusText() {
		if (this.pipeline.isFailed()) {
			return this.pipeline.getErrorMessage();
		}
		if (this.pipeline.isResolving()) {
			return this.pipeline.getStatusNotice();
		}
		if (!this.startedPlayback) {
			return "正在缓冲音频...";
		}
		if (this.pipeline.isTrialPreview()) {
			return "试听片段 (VIP 曲目)";
		}
		return "正在播放";
	}

	/**
	 * Must be called on the Minecraft client thread each client tick.
	 */
	public void tick(
		Vec3 sourcePos,
		Vec3 listenerPos,
		float speakerVolume,
		int rangeBlocks,
		float mcRecordsVolume,
		float localGainMultiplier,
		boolean gamePaused
	) {
		if (this.completed || this.pipeline.isFailed()) {
			return;
		}

		long currentContext = ALC10.alcGetCurrentContext();
		if (currentContext == 0L) {
			return;
		}
		if (!this.initializedAl || currentContext != this.boundContext) {
			releaseAlObjects();
			if (!initAlObjects(currentContext)) {
				return;
			}
		}

		// Handle game pause (singleplayer ESC screen)
		if (gamePaused) {
			if (!this.pausedByGame && this.startedPlayback) {
				int state = AL10.alGetSourcei(this.sourceId, AL10.AL_SOURCE_STATE);
				if (state == AL10.AL_PLAYING) {
					AL10.alSourcePause(this.sourceId);
				}
				this.pausedByGame = true;
			}
			return;
		} else if (this.pausedByGame) {
			this.pausedByGame = false;
			int state = AL10.alGetSourcei(this.sourceId, AL10.AL_SOURCE_STATE);
			if (state == AL10.AL_PAUSED) {
				AL10.alSourcePlay(this.sourceId);
			}
		}

		// Update OpenAL spatial transform and gain
		float finalGain;
		if (this.spatial3d) {
			double dist = sourcePos.distanceTo(listenerPos);
			float attenuation = PcmAudioUtils.computeDistanceAttenuation(dist, rangeBlocks);
			finalGain = clampGain(speakerVolume * mcRecordsVolume * localGainMultiplier * attenuation);

			AL10.alSourcei(this.sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
			AL10.alSource3f(this.sourceId, AL10.AL_POSITION, (float) sourcePos.x, (float) sourcePos.y, (float) sourcePos.z);
			// Disable OpenAL's built-in distance curve (we apply our exact block-range curve on AL_GAIN
			// while retaining full OpenAL 3D HRTF/stereo directional panning!)
			AL10.alSourcef(this.sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0F);
		} else {
			finalGain = clampGain(speakerVolume * mcRecordsVolume * localGainMultiplier);
			AL10.alSourcei(this.sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
			AL10.alSource3f(this.sourceId, AL10.AL_POSITION, 0.0F, 0.0F, 0.0F);
			AL10.alSourcef(this.sourceId, AL10.AL_ROLLOFF_FACTOR, 0.0F);
		}
		AL10.alSourcef(this.sourceId, AL10.AL_GAIN, finalGain);

		// Reclaim finished OpenAL buffers
		int processed = AL10.alGetSourcei(this.sourceId, AL10.AL_BUFFERS_PROCESSED);
		while (processed > 0) {
			int bufId = AL10.alSourceUnqueueBuffers(this.sourceId);
			if (bufId != 0) {
				this.freeBuffers.addLast(bufId);
			}
			processed--;
		}

		// Feed newly decoded PCM chunks into available OpenAL buffers
		while (!this.freeBuffers.isEmpty()) {
			AudioStreamPipeline.PcmChunk chunk = this.pipeline.pollChunk();
			if (chunk == null) {
				break;
			}
			int bufId = this.freeBuffers.removeFirst();
			int alFormat = chunk.channels() == 1 ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
			ByteBuffer nativeBuf = MemoryUtil.memAlloc(chunk.pcm16le().length);
			try {
				nativeBuf.put(chunk.pcm16le()).flip();
				AL10.alBufferData(bufId, alFormat, nativeBuf, chunk.sampleRate());
			} finally {
				MemoryUtil.memFree(nativeBuf);
			}
			AL10.alSourceQueueBuffers(this.sourceId, bufId);
			this.playedSeconds += chunk.durationSeconds();
		}

		int queued = AL10.alGetSourcei(this.sourceId, AL10.AL_BUFFERS_QUEUED);
		int state = AL10.alGetSourcei(this.sourceId, AL10.AL_SOURCE_STATE);

		if (queued > 0 && state != AL10.AL_PLAYING) {
			// Wait for at least 2 chunks on initial startup (unless stream already ended) to avoid start stutter
			if (this.startedPlayback || queued >= 2 || this.pipeline.isEndedNormally()) {
				AL10.alSourcePlay(this.sourceId);
				this.startedPlayback = true;
			}
		} else if (queued == 0 && this.pipeline.isEndedNormally() && !this.pipeline.hasBufferedChunks()) {
			this.completed = true;
		}
	}

	private boolean initAlObjects(long context) {
		this.sourceId = AL10.alGenSources();
		if (this.sourceId == 0) {
			return false;
		}
		AL10.alSourcef(this.sourceId, AL10.AL_PITCH, 1.0F);
		AL10.alSourcei(this.sourceId, AL10.AL_LOOPING, AL10.AL_FALSE);
		AL10.alSourcef(this.sourceId, AL10.AL_MIN_GAIN, 0.0F);
		AL10.alSourcef(this.sourceId, AL10.AL_MAX_GAIN, 2.0F);

		this.freeBuffers.clear();
		for (int i = 0; i < BUFFER_POOL_SIZE; i++) {
			int buf = AL10.alGenBuffers();
			this.bufferIds[i] = buf;
			if (buf != 0) {
				this.freeBuffers.addLast(buf);
			}
		}
		this.boundContext = context;
		this.initializedAl = true;
		return !this.freeBuffers.isEmpty();
	}

	private void releaseAlObjects() {
		if (!this.initializedAl) {
			return;
		}
		long currentContext = ALC10.alcGetCurrentContext();
		if (currentContext != 0L && currentContext == this.boundContext) {
			if (this.sourceId != 0) {
				AL10.alSourceStop(this.sourceId);
				int queued = AL10.alGetSourcei(this.sourceId, AL10.AL_BUFFERS_QUEUED);
				while (queued > 0) {
					AL10.alSourceUnqueueBuffers(this.sourceId);
					queued--;
				}
				AL10.alDeleteSources(this.sourceId);
			}
			for (int i = 0; i < BUFFER_POOL_SIZE; i++) {
				if (this.bufferIds[i] != 0) {
					AL10.alDeleteBuffers(this.bufferIds[i]);
					this.bufferIds[i] = 0;
				}
			}
		}
		this.sourceId = 0;
		this.freeBuffers.clear();
		this.initializedAl = false;
		this.boundContext = 0L;
	}

	private static float clampGain(float v) {
		if (!Float.isFinite(v)) {
			return 0.0F;
		}
		return Math.max(0.0F, Math.min(2.0F, v));
	}

	@Override
	public void close() {
		this.pipeline.close();
		releaseAlObjects();
	}
}
