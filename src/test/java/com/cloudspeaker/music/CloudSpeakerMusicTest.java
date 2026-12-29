package com.cloudspeaker.music;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CloudSpeakerMusicTest {

	@Test
	void parsesAllNetEaseAndDirectUrlFormats() {
		var webSong = NetEaseUrlParser.parse("https://music.163.com/#/song?id=1901371647").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_SONG, webSong.kind());
		assertEquals(1901371647L, webSong.id());

		var shareMsg = NetEaseUrlParser.parse(
			"分享陈奕迅的单曲《孤勇者》: https://y.music.163.com/m/song?id=1901371647&uct2=abc123 (@网易云音乐)"
		).orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_SONG, shareMsg.kind());
		assertEquals(1901371647L, shareMsg.id());

		var outerMp3 = NetEaseUrlParser.parse("http://music.163.com/song/media/outer/url?id=317151.mp3").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_SONG, outerMp3.kind());
		assertEquals(317151L, outerMp3.id());

		var playlist = NetEaseUrlParser.parse("https://music.163.com/#/playlist?id=24381616").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_PLAYLIST, playlist.kind());
		assertEquals(24381616L, playlist.id());

		var album = NetEaseUrlParser.parse("https://music.163.com/album?id=34923123").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_ALBUM, album.kind());
		assertEquals(34923123L, album.id());

		var program = NetEaseUrlParser.parse("https://music.163.com/#/program?id=2065341122").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_PROGRAM, program.kind());
		assertEquals(2065341122L, program.id());

		var shortLink = NetEaseUrlParser.parse("分享单曲 https://163cn.tv/AbCdEfG 快来听！").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_SHORT_LINK, shortLink.kind());
		assertEquals("https://163cn.tv/AbCdEfG", shortLink.rawUrl());

		var bareId = NetEaseUrlParser.parse("1901371647").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.NETEASE_SONG, bareId.kind());
		assertEquals(1901371647L, bareId.id());

		var directMp3 = NetEaseUrlParser.parse("https://cdn.example.com/music/theme.mp3?v=2").orElseThrow();
		assertEquals(NetEaseUrlParser.Kind.DIRECT_AUDIO_URL, directMp3.kind());
		assertEquals("https://cdn.example.com/music/theme.mp3?v=2", directMp3.rawUrl());

		assertEquals(Optional.empty(), NetEaseUrlParser.parse("   "));
		assertEquals(Optional.empty(), NetEaseUrlParser.parse("not a valid link"));
	}

	@Test
	void parsesNetEaseMetadataAndStreamJsonResponses() {
		String songJson = """
			{
			  "songs": [
			    {
			      "id": 1901371647,
			      "name": "孤勇者",
			      "artists": [{"name": "陈奕迅"}],
			      "duration": 256000
			    }
			  ]
			}
			""";
		List<TrackInfo> songs = NetEaseApiClient.parseSongDetailJson(songJson, 1901371647L);
		assertEquals(1, songs.size());
		assertEquals("孤勇者", songs.getFirst().title());
		assertEquals("陈奕迅", songs.getFirst().artist());
		assertEquals(256, songs.getFirst().durationSeconds());
		assertEquals("孤勇者 - 陈奕迅", songs.getFirst().displayLabel());

		String playlistJson = """
			{
			  "playlist": {
			    "tracks": [
			      {"id": 1001, "name": "Track A", "ar": [{"name": "Artist 1"}, {"name": "Artist 2"}], "dt": 180000},
			      {"id": 1002, "name": "Track B", "ar": [{"name": "Artist 3"}], "dt": 210000}
			    ]
			  }
			}
			""";
		List<TrackInfo> playlist = NetEaseApiClient.parsePlaylistJson(playlistJson, 10);
		assertEquals(2, playlist.size());
		assertEquals("Artist 1 / Artist 2", playlist.get(0).artist());
		assertEquals(180, playlist.get(0).durationSeconds());

		String freeStreamJson = """
			{"data":[{"id":1001,"url":"http://m701.music.126.net/sample.mp3","freeTrialInfo":null}]}
			""";
		var freeRes = NetEaseApiClient.parseEnhanceUrlJson(freeStreamJson);
		assertTrue(freeRes.success());
		assertFalse(freeRes.isTrialPreview());
		assertEquals("https://m701.music.126.net/sample.mp3", freeRes.streamUrl());

		String vipTrialJson = """
			{"data":[{"id":1002,"url":"http://m801.music.126.net/trial.mp3","freeTrialInfo":{"start":0,"end":30}}]}
			""";
		var trialRes = NetEaseApiClient.parseEnhanceUrlJson(vipTrialJson);
		assertTrue(trialRes.success());
		assertTrue(trialRes.isTrialPreview());

		String blockedJson = """
			{"data":[{"id":1003,"url":null}]}
			""";
		assertFalse(NetEaseApiClient.parseEnhanceUrlJson(blockedJson).success());
	}

	@Test
	void managesSpeakerQueueLoopModesAndNbtRoundTrip() {
		TrackInfo t1 = TrackInfo.netease(101L, "Song 1", "A", 120);
		TrackInfo t2 = TrackInfo.netease(102L, "Song 2", "B", 150);
		TrackInfo t3 = TrackInfo.direct("https://example.com/test.ogg", "Direct OGG");

		SpeakerState s = SpeakerState.EMPTY_BLOCK.withReplacedQueue(List.of(t1, t2), true);
		assertTrue(s.playing());
		assertEquals(0, s.currentIndex());
		assertEquals(1L, s.playbackRevision());

		s = s.withAppendedTracks(List.of(t3), true);
		assertEquals(3, s.queue().size());

		// Single loop keeps index on natural end
		SpeakerState single = s.withLoopMode(LoopMode.SINGLE_LOOP).withNextTrack(true);
		assertEquals(0, single.currentIndex());
		assertTrue(single.playing());

		// List loop wraps around at end
		SpeakerState atEnd = s.withTrackSelected(2, true);
		SpeakerState wrapped = atEnd.withNextTrack(true);
		assertEquals(0, wrapped.currentIndex());
		assertTrue(wrapped.playing());

		// Play-once stops at end
		SpeakerState stopped = atEnd.withLoopMode(LoopMode.PLAY_ONCE).withNextTrack(true);
		assertFalse(stopped.playing());

		// Remove track before current shifts currentIndex down cleanly
		SpeakerState afterRemove = atEnd.withTrackRemoved(0);
		assertEquals(2, afterRemove.queue().size());
		assertEquals(1, afterRemove.currentIndex());
		assertEquals(t3, afterRemove.currentTrack().orElseThrow());

		// NBT round-trip preserves all fields
		SpeakerState restored = SpeakerState.fromTag(afterRemove.toTag(), SpeakerState.EMPTY_BLOCK);
		assertEquals(afterRemove, restored);
	}

	@Test
	void detectsAudioContainersDownmixesStereoAndAttenuatesDistance() {
		assertEquals(PcmAudioUtils.AudioContainer.OGG,
			PcmAudioUtils.detectContainer(new byte[] {'O', 'g', 'g', 'S'}, 4, "", ""));
		assertEquals(PcmAudioUtils.AudioContainer.WAV,
			PcmAudioUtils.detectContainer(new byte[] {'R', 'I', 'F', 'F'}, 4, "", ""));
		assertEquals(PcmAudioUtils.AudioContainer.MP3,
			PcmAudioUtils.detectContainer(new byte[] {'I', 'D', '3', 0}, 4, "", ""));
		assertEquals(PcmAudioUtils.AudioContainer.OGG,
			PcmAudioUtils.detectContainer(new byte[0], 0, "audio/ogg", "https://a.test/x"));

		// Stereo (1000, -200) -> Mono average 400
		byte[] mono = PcmAudioUtils.shortsToPcm16LE(new short[] {1000, -200, 3000, 1000}, 4, 2, true);
		assertEquals(4, mono.length);
		ByteBuffer bb = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN);
		assertEquals(400, bb.getShort());
		assertEquals(2000, bb.getShort());

		// Distance attenuation
		assertEquals(1.0F, PcmAudioUtils.computeDistanceAttenuation(1.0D, 32), 1e-5F);
		float mid = PcmAudioUtils.computeDistanceAttenuation(16.0D, 32);
		assertTrue(mid > 0.1F && mid < 0.9F);
		assertEquals(0.0F, PcmAudioUtils.computeDistanceAttenuation(32.0D, 32), 1e-5F);
		assertEquals(0.0F, PcmAudioUtils.computeDistanceAttenuation(50.0D, 32), 1e-5F);
	}

	@Test
	void normalizesAndPersistsLocalConfig(@TempDir Path tempDir) {
		Path cfgFile = tempDir.resolve("cloudspeaker.json");
		SpeakerConfig.load(cfgFile);

		SpeakerConfig cfg = SpeakerConfig.get();
		cfg.neteaseCookie = "my_secret_token_123";
		cfg.customApiBaseUrl = "https://api.example.com///";
		cfg.audioQuality = "higher";
		SpeakerConfig.save();

		assertEquals("MUSIC_U=my_secret_token_123; os=pc; appver=2.9.7", cfg.buildNormalizedCookieHeader());
		assertEquals("https://api.example.com", cfg.customApiBaseUrl);
		assertEquals(192000, cfg.preferredBitrate());

		// Reload from disk and verify persistence
		SpeakerConfig.load(cfgFile);
		assertEquals("my_secret_token_123", SpeakerConfig.get().neteaseCookie);
		assertEquals("https://api.example.com", SpeakerConfig.get().customApiBaseUrl);
		assertEquals("higher", SpeakerConfig.get().audioQuality);
	}

	@Test
	void decodesValidMp3FramesEndToEndWithJLayer() throws Exception {
		// Construct 4 valid MPEG-1 Layer III 128kbps 44.1kHz stereo silent frames (417 bytes each)
		int frameSize = 417;
		int frameCount = 4;
		byte[] mp3Bytes = new byte[frameSize * frameCount];
		for (int f = 0; f < frameCount; f++) {
			int off = f * frameSize;
			mp3Bytes[off] = (byte) 0xFF;
			mp3Bytes[off + 1] = (byte) 0xFB;
			mp3Bytes[off + 2] = (byte) 0x90;
			mp3Bytes[off + 3] = 0x00;
		}

		int[] monoTotalBytes = {0};
		int[] sampleRates = {0};
		int[] outChannels = {0};
		PcmAudioUtils.decodeMp3Stream(
			new java.io.ByteArrayInputStream(mp3Bytes),
			true,
			(pcm, sr, ch, dur) -> {
				monoTotalBytes[0] += pcm.length;
				sampleRates[0] = sr;
				outChannels[0] = ch;
				return true;
			}
		);
		assertEquals(44100, sampleRates[0]);
		assertEquals(1, outChannels[0]);
		// 4 frames * 1152 samples/frame * 2 bytes/sample = 9216 bytes mono PCM
		assertEquals(frameCount * 1152 * 2, monoTotalBytes[0]);

		int[] stereoTotalBytes = {0};
		PcmAudioUtils.decodeMp3Stream(
			new java.io.ByteArrayInputStream(mp3Bytes),
			false,
			(pcm, sr, ch, dur) -> {
				stereoTotalBytes[0] += pcm.length;
				assertEquals(2, ch);
				return true;
			}
		);
		assertEquals(frameCount * 1152 * 4, stereoTotalBytes[0]);
	}

	@Test
	void roundTripsSpeakerStateThroughStreamCodec() {
		SpeakerState original = new SpeakerState(
			List.of(
				TrackInfo.netease(1901371647L, "孤勇者", "陈奕迅", 256),
				TrackInfo.direct("https://example.com/bgm.ogg", "BGM")
			),
			1,
			true,
			42L,
			1.25F,
			48,
			LoopMode.SINGLE_LOOP,
			true
		);
		net.minecraft.network.FriendlyByteBuf buf =
			new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
		try {
			SpeakerState.STREAM_CODEC.encode(buf, original);
			SpeakerState decoded = SpeakerState.STREAM_CODEC.decode(buf);
			assertEquals(original, decoded);
		} finally {
			buf.release();
		}
	}
}
