package com.cloudspeaker.client.audio;

import com.cloudspeaker.music.NetEaseApiClient;
import com.cloudspeaker.music.PcmAudioUtils;
import com.cloudspeaker.music.SpeakerConfig;
import com.cloudspeaker.music.TrackInfo;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import net.minecraft.client.sounds.JOrbisAudioStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Background HTTP audio stream fetcher and decoder (MP3 via JLayer, OGG via JOrbis, WAV via AudioSystem).
 * Produces ready-to-upload 16-bit PCM chunks into a bounded jitter buffer for lock-free OpenAL consumption.
 */
public final class AudioStreamPipeline implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("cloudspeaker");
	private static final String USER_AGENT =
		"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

	private static final HttpClient STREAM_HTTP = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NORMAL)
		.connectTimeout(Duration.ofSeconds(10))
		.build();

	public record PcmChunk(byte[] pcm16le, int sampleRate, int channels, double durationSeconds) {
	}

	private final TrackInfo track;
	private final boolean forceMono;
	private final ArrayBlockingQueue<PcmChunk> queue = new ArrayBlockingQueue<>(28);
	private final AtomicBoolean closed = new AtomicBoolean(false);
	private final Thread workerThread;

	private volatile boolean resolving = true;
	private volatile boolean endedNormally = false;
	private volatile boolean trialPreview = false;
	private volatile String statusNotice = "正在连接音频流...";
	private volatile String errorMessage = null;
	private volatile InputStream activeInputStream = null;

	public AudioStreamPipeline(TrackInfo track, boolean forceMono) {
		this.track = track;
		this.forceMono = forceMono;
		this.workerThread = new Thread(this::runPipeline, "CloudSpeaker-Stream-" + track.canonicalKey());
		this.workerThread.setDaemon(true);
		this.workerThread.start();
	}

	public PcmChunk pollChunk() {
		return this.queue.poll();
	}

	public boolean hasBufferedChunks() {
		return !this.queue.isEmpty();
	}

	public boolean isResolving() {
		return this.resolving;
	}

	public boolean isEndedNormally() {
		return this.endedNormally;
	}

	public boolean isTrialPreview() {
		return this.trialPreview;
	}

	public String getStatusNotice() {
		return this.statusNotice;
	}

	public String getErrorMessage() {
		return this.errorMessage;
	}

	public boolean isFailed() {
		return this.errorMessage != null;
	}

	public boolean isClosed() {
		return this.closed.get();
	}

	@Override
	public void close() {
		if (!this.closed.compareAndSet(false, true)) {
			return;
		}
		InputStream is = this.activeInputStream;
		if (is != null) {
			try {
				is.close();
			} catch (Exception ignored) {
			}
		}
		this.workerThread.interrupt();
		this.queue.clear();
	}

	private void runPipeline() {
		try {
			SpeakerConfig config = SpeakerConfig.get();
			this.statusNotice = this.track.isNetEase() ? "正在解析网易云音频地址..." : "正在连接直链音频...";

			NetEaseApiClient.StreamResolution resolution = NetEaseApiClient.resolvePlayableStream(this.track, config);
			if (this.closed.get()) {
				return;
			}
			if (!resolution.success()) {
				this.errorMessage = resolution.message();
				this.statusNotice = resolution.message();
				this.resolving = false;
				return;
			}

			this.trialPreview = resolution.isTrialPreview();
			this.statusNotice = resolution.isTrialPreview() ? resolution.message() : "正在缓冲音频...";

			String streamUrl = resolution.streamUrl();
			HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(streamUrl))
				.timeout(Duration.ofSeconds(18))
				.header("User-Agent", USER_AGENT)
				.header("Referer", "https://music.163.com/")
				.GET();

			String cookie = config.buildNormalizedCookieHeader();
			if (!cookie.isEmpty() && streamUrl.contains("163.com")) {
				reqBuilder.header("Cookie", cookie);
			}

			HttpResponse<InputStream> response = STREAM_HTTP.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
			if (this.closed.get()) {
				safeClose(response.body());
				return;
			}

			int status = response.statusCode();
			if (status < 200 || status >= 300) {
				safeClose(response.body());
				this.errorMessage = "音频流返回 HTTP " + status + "（链接可能已失效或受版权限制）";
				this.statusNotice = this.errorMessage;
				this.resolving = false;
				return;
			}

			String contentType = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
			if (contentType.contains("text/html") || contentType.contains("application/json")) {
				safeClose(response.body());
				this.errorMessage = "目标返回了网页而非音频流（可能是网易云 VIP 限制或失效链接）";
				this.statusNotice = this.errorMessage;
				this.resolving = false;
				return;
			}

			BufferedInputStream buffered = new BufferedInputStream(response.body(), 65536);
			this.activeInputStream = buffered;

			buffered.mark(64);
			byte[] magic = new byte[16];
			int readMagic = readFullyUpTo(buffered, magic);
			buffered.reset();

			PcmAudioUtils.AudioContainer container =
				PcmAudioUtils.detectContainer(magic, readMagic, contentType, streamUrl);

			this.resolving = false;
			if (!this.trialPreview) {
				this.statusNotice = "正在播放";
			}

			switch (container) {
				case OGG -> decodeOggStream(buffered);
				case WAV -> decodeWavStream(buffered);
				case MP3 -> PcmAudioUtils.decodeMp3Stream(buffered, this.forceMono, this::enqueueChunk);
			}

			if (!this.closed.get()) {
				this.endedNormally = true;
			}
		} catch (InterruptedException ignored) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			if (!this.closed.get()) {
				LOGGER.warn("Audio stream error for {}: {}", this.track.displayLabel(), e.getMessage());
				this.errorMessage = "音频解码/网络中断：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
				this.statusNotice = this.errorMessage;
			}
		} finally {
			this.resolving = false;
			safeClose(this.activeInputStream);
			this.activeInputStream = null;
		}
	}

	private void decodeOggStream(InputStream in) throws IOException {
		try (JOrbisAudioStream ogg = new JOrbisAudioStream(in)) {
			AudioFormat format = ogg.getFormat();
			int sampleRate = (int) format.getSampleRate();
			int channels = Math.max(1, format.getChannels());
			int outChannels = (channels == 2 && this.forceMono) ? 1 : Math.min(2, channels);
			int targetSamplesPerChunk = sampleRate * channels / 5; // ~200ms

			float[] sampleBuf = new float[targetSamplesPerChunk + 4096];
			int[] countRef = new int[] { 0 };

			while (!this.closed.get()) {
				boolean more = ogg.readChunk(sample -> {
					if (countRef[0] < sampleBuf.length) {
						sampleBuf[countRef[0]++] = sample;
					}
				});

				if (countRef[0] >= targetSamplesPerChunk || (!more && countRef[0] > 0)) {
					int n = countRef[0];
					short[] shorts = new short[n];
					for (int i = 0; i < n; i++) {
						float clamped = Math.max(-1.0F, Math.min(1.0F, sampleBuf[i]));
						shorts[i] = (short) Math.round(clamped * 32767.0F);
					}
					byte[] pcm = PcmAudioUtils.shortsToPcm16LE(shorts, n, channels, this.forceMono);
					double dur = pcm.length / (double) (sampleRate * outChannels * 2);
					countRef[0] = 0;
					if (!enqueueChunk(pcm, sampleRate, outChannels, dur)) {
						return;
					}
				}
				if (!more) {
					break;
				}
			}
		}
	}

	private void decodeWavStream(InputStream in) throws IOException {
		try (AudioInputStream raw = AudioSystem.getAudioInputStream(in)) {
			AudioFormat base = raw.getFormat();
			int channels = Math.max(1, Math.min(2, base.getChannels()));
			float sampleRate = base.getSampleRate() > 0 ? base.getSampleRate() : 44100.0F;
			AudioFormat target = new AudioFormat(
				AudioFormat.Encoding.PCM_SIGNED,
				sampleRate,
				16,
				channels,
				channels * 2,
				sampleRate,
				false
			);
			try (AudioInputStream pcmIn = AudioSystem.getAudioInputStream(target, raw)) {
				int bytesPerChunk = (int) (sampleRate * channels * 2 / 5); // ~200ms
				bytesPerChunk -= (bytesPerChunk % (channels * 2));
				byte[] buffer = new byte[Math.max(4096, bytesPerChunk)];
				int outChannels = (channels == 2 && this.forceMono) ? 1 : channels;

				while (!this.closed.get()) {
					ByteArrayOutputStream acc = new ByteArrayOutputStream(buffer.length);
					while (acc.size() < buffer.length) {
						int r = pcmIn.read(buffer, 0, buffer.length - acc.size());
						if (r < 0) {
							break;
						}
						acc.write(buffer, 0, r);
					}
					if (acc.size() == 0) {
						break;
					}
					byte[] rawChunk = acc.toByteArray();
					byte[] finalChunk = (channels == 2 && this.forceMono)
						? PcmAudioUtils.downmixStereoPcm16LEToMono(rawChunk, rawChunk.length)
						: rawChunk;
					double dur = finalChunk.length / (double) ((int) sampleRate * outChannels * 2);
					if (!enqueueChunk(finalChunk, (int) sampleRate, outChannels, dur)) {
						return;
					}
				}
			}
		} catch (javax.sound.sampled.UnsupportedAudioFileException e) {
			throw new IOException("不支持的 WAV 编码格式：" + e.getMessage(), e);
		}
	}

	private boolean enqueueChunk(byte[] pcm16le, int sampleRate, int channels, double durationSec) {
		if (this.closed.get() || pcm16le.length == 0) {
			return !this.closed.get();
		}
		PcmChunk chunk = new PcmChunk(pcm16le, sampleRate, channels, durationSec);
		while (!this.closed.get()) {
			try {
				if (this.queue.offer(chunk, 100, TimeUnit.MILLISECONDS)) {
					return true;
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return false;
	}

	private static int readFullyUpTo(InputStream in, byte[] buf) throws IOException {
		int total = 0;
		while (total < buf.length) {
			int r = in.read(buf, total, buf.length - total);
			if (r < 0) {
				break;
			}
			total += r;
		}
		return total;
	}

	private static void safeClose(InputStream is) {
		if (is != null) {
			try {
				is.close();
			} catch (Exception ignored) {
			}
		}
	}
}
