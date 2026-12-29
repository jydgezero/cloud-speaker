package com.cloudspeaker.music;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

/**
 * Pure-Java PCM audio conversion helpers and streaming MP3 chunk decoder (via bundled JLayer).
 * Kept in the common source set so unit tests can directly exercise decoding and stereo-to-mono mixing
 * without requiring an OpenAL native context.
 */
public final class PcmAudioUtils {
	private PcmAudioUtils() {
	}

	public enum AudioContainer {
		MP3,
		OGG,
		WAV
	}

	/**
	 * Sniffs audio container format from magic header bytes, Content-Type, and URL extension.
	 */
	public static AudioContainer detectContainer(byte[] headerBytes, int headerLen, String contentType, String url) {
		if (headerLen >= 4) {
			// "OggS"
			if (headerBytes[0] == 'O' && headerBytes[1] == 'g' && headerBytes[2] == 'g' && headerBytes[3] == 'S') {
				return AudioContainer.OGG;
			}
			// "RIFF" ... "WAVE"
			if (headerBytes[0] == 'R' && headerBytes[1] == 'I' && headerBytes[2] == 'F' && headerBytes[3] == 'F') {
				return AudioContainer.WAV;
			}
			// "ID3" tag -> MP3
			if (headerBytes[0] == 'I' && headerBytes[1] == 'D' && headerBytes[2] == '3') {
				return AudioContainer.MP3;
			}
			// Raw MPEG frame sync (0xFF 0xE0..0xFF)
			if ((headerBytes[0] & 0xFF) == 0xFF && (headerBytes[1] & 0xE0) == 0xE0) {
				return AudioContainer.MP3;
			}
		}

		String ct = contentType == null ? "" : contentType.toLowerCase();
		if (ct.contains("ogg") || ct.contains("vorbis")) {
			return AudioContainer.OGG;
		}
		if (ct.contains("wav") || ct.contains("wave")) {
			return AudioContainer.WAV;
		}

		String lowerUrl = url == null ? "" : url.toLowerCase();
		int q = lowerUrl.indexOf('?');
		String path = q >= 0 ? lowerUrl.substring(0, q) : lowerUrl;
		if (path.endsWith(".ogg") || path.endsWith(".oga")) {
			return AudioContainer.OGG;
		}
		if (path.endsWith(".wav")) {
			return AudioContainer.WAV;
		}
		return AudioContainer.MP3;
	}

	/**
	 * Converts 16-bit signed PCM shorts to little-endian bytes, optionally downmixing stereo to mono
	 * (required by OpenAL for true 3D positional panning & spatialization).
	 */
	public static byte[] shortsToPcm16LE(short[] samples, int sampleCount, int channels, boolean forceMono) {
		if (sampleCount <= 0) {
			return new byte[0];
		}
		if (channels == 2 && forceMono) {
			int frames = sampleCount / 2;
			byte[] out = new byte[frames * 2];
			for (int i = 0; i < frames; i++) {
				int mixed = (samples[i * 2] + samples[i * 2 + 1]) >> 1;
				out[i * 2] = (byte) (mixed & 0xFF);
				out[i * 2 + 1] = (byte) ((mixed >> 8) & 0xFF);
			}
			return out;
		}

		byte[] out = new byte[sampleCount * 2];
		for (int i = 0; i < sampleCount; i++) {
			short s = samples[i];
			out[i * 2] = (byte) (s & 0xFF);
			out[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
		}
		return out;
	}

	/**
	 * Downmixes 16-bit signed little-endian stereo PCM bytes to mono PCM16 LE bytes.
	 */
	public static byte[] downmixStereoPcm16LEToMono(byte[] stereoBytes, int length) {
		int frames = length / 4;
		byte[] mono = new byte[frames * 2];
		ByteBuffer in = ByteBuffer.wrap(stereoBytes, 0, frames * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int i = 0; i < frames; i++) {
			short left = in.getShort();
			short right = in.getShort();
			int mixed = (left + right) >> 1;
			mono[i * 2] = (byte) (mixed & 0xFF);
			mono[i * 2 + 1] = (byte) ((mixed >> 8) & 0xFF);
		}
		return mono;
	}

	/**
	 * Computes smooth distance attenuation in [0, 1] for 3D spatial speaker playback.
	 */
	public static float computeDistanceAttenuation(double distanceBlocks, int maxRangeBlocks) {
		if (maxRangeBlocks <= 0) {
			return 0.0F;
		}
		if (distanceBlocks <= 2.5D) {
			return 1.0F;
		}
		if (distanceBlocks >= maxRangeBlocks) {
			return 0.0F;
		}
		double normalized = (distanceBlocks - 2.5D) / Math.max(1.0D, maxRangeBlocks - 2.5D);
		double linear = Math.max(0.0D, 1.0D - normalized);
		// Gentle acoustic rolloff curve for natural feel inside builds & outdoors
		return (float) Math.pow(linear, 1.35D);
	}

	@FunctionalInterface
	public interface PcmChunkConsumer {
		/**
		 * Receives one decoded PCM16 LE chunk. Return {@code false} to stop decoding immediately.
		 */
		boolean accept(byte[] pcm16le, int sampleRate, int outputChannels, double chunkDurationSeconds);
	}

	/**
	 * Decodes an MP3 {@link InputStream} incrementally using JLayer, batching ~8 frames (~200ms)
	 * per callback for low-latency, stutter-free OpenAL buffer streaming.
	 */
	public static void decodeMp3Stream(
		InputStream inputStream,
		boolean forceMono,
		PcmChunkConsumer consumer
	) throws IOException {
		Bitstream bitstream = new Bitstream(inputStream);
		Decoder decoder = new Decoder();
		try {
			final int framesPerBatch = 8;
			java.io.ByteArrayOutputStream batchBuf = new java.io.ByteArrayOutputStream(32768);
			int batchFrames = 0;
			int lastSampleRate = 44100;
			int lastOutChannels = forceMono ? 1 : 2;
			int consecutiveErrors = 0;

			while (true) {
				Header header;
				try {
					header = bitstream.readFrame();
				} catch (Exception e) {
					consecutiveErrors++;
					if (consecutiveErrors > 16) {
						throw new IOException("MP3 stream frame read error: " + e.getMessage(), e);
					}
					continue;
				}
				if (header == null) {
					break;
				}
				consecutiveErrors = 0;

				try {
					SampleBuffer output = (SampleBuffer) decoder.decodeFrame(header, bitstream);
					if (output != null) {
						int sampleRate = output.getSampleFrequency();
						int channels = output.getChannelCount();
						int len = output.getBufferLength();
						if (sampleRate > 0 && channels > 0 && len > 0) {
							int outChannels = (channels == 2 && forceMono) ? 1 : Math.min(2, channels);
							byte[] pcm = shortsToPcm16LE(output.getBuffer(), len, channels, forceMono);
							// Flush immediately if format changed mid-stream
							if (batchBuf.size() > 0 && (sampleRate != lastSampleRate || outChannels != lastOutChannels)) {
								byte[] data = batchBuf.toByteArray();
								double dur = data.length / (double) (lastSampleRate * lastOutChannels * 2);
								if (!consumer.accept(data, lastSampleRate, lastOutChannels, dur)) {
									return;
								}
								batchBuf.reset();
								batchFrames = 0;
							}
							lastSampleRate = sampleRate;
							lastOutChannels = outChannels;
							batchBuf.write(pcm);
							batchFrames++;

							if (batchFrames >= framesPerBatch) {
								byte[] data = batchBuf.toByteArray();
								double dur = data.length / (double) (lastSampleRate * lastOutChannels * 2);
								if (!consumer.accept(data, lastSampleRate, lastOutChannels, dur)) {
									return;
								}
								batchBuf.reset();
								batchFrames = 0;
							}
						}
					}
				} catch (Exception decodeEx) {
					// Skip corrupt individual MP3 frame gracefully
				} finally {
					bitstream.closeFrame();
				}
			}

			if (batchBuf.size() > 0) {
				byte[] data = batchBuf.toByteArray();
				double dur = data.length / (double) (lastSampleRate * lastOutChannels * 2);
				consumer.accept(data, lastSampleRate, lastOutChannels, dur);
			}
		} finally {
			try {
				bitstream.close();
			} catch (Exception ignored) {
			}
		}
	}
}
