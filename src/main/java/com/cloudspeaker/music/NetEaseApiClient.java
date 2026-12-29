package com.cloudspeaker.music;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves NetEase Cloud Music URLs (songs, playlists, albums, DJ programs, short links)
 * and obtains fresh playable audio stream URLs using official APIs, optional MUSIC_U cookie,
 * or an optional user-configured compatible NetEase API server.
 */
public final class NetEaseApiClient {
	private static final Logger LOGGER = LoggerFactory.getLogger("cloudspeaker");
	private static final String USER_AGENT =
		"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";
	private static final String NETEASE_REFERER = "https://music.163.com/";

	private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NORMAL)
		.connectTimeout(Duration.ofSeconds(10))
		.build();

	private static final HttpClient NO_REDIRECT_CLIENT = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NEVER)
		.connectTimeout(Duration.ofSeconds(8))
		.build();

	private NetEaseApiClient() {
	}

	public record ResolveResult(boolean success, List<TrackInfo> tracks, String message) {
		public static ResolveResult ok(List<TrackInfo> tracks, String message) {
			return new ResolveResult(true, List.copyOf(tracks), message);
		}

		public static ResolveResult error(String message) {
			return new ResolveResult(false, List.of(), message);
		}
	}

	public record StreamResolution(boolean success, String streamUrl, boolean isTrialPreview, String message) {
		public static StreamResolution ok(String url, boolean trial, String message) {
			return new StreamResolution(true, url, trial, message);
		}

		public static StreamResolution error(String message) {
			return new StreamResolution(false, "", false, message);
		}
	}

	/**
	 * Resolves any user-pasted NetEase URL / share message / song ID / direct URL into 1..N {@link TrackInfo}s.
	 * Safe to call on a background executor thread (never call on the Minecraft tick/render thread).
	 */
	public static ResolveResult resolveInput(String rawInput, SpeakerConfig config) {
		Optional<NetEaseUrlParser.ParsedTarget> parsedOpt = NetEaseUrlParser.parse(rawInput);
		if (parsedOpt.isEmpty()) {
			return ResolveResult.error("无法识别链接格式，请粘贴网易云单曲/歌单/专辑/短链，或直链 MP3/OGG URL");
		}

		NetEaseUrlParser.ParsedTarget target = parsedOpt.get();
		if (target.kind() == NetEaseUrlParser.Kind.NETEASE_SHORT_LINK) {
			String expanded = expandShortUrl(target.rawUrl());
			if (expanded != null && !expanded.equals(target.rawUrl())) {
				Optional<NetEaseUrlParser.ParsedTarget> reparsed = NetEaseUrlParser.parse(expanded);
				if (reparsed.isPresent() && reparsed.get().kind() != NetEaseUrlParser.Kind.NETEASE_SHORT_LINK) {
					target = reparsed.get();
				} else {
					return ResolveResult.error("短链跳转后未找到网易云歌曲或歌单 ID：" + expanded);
				}
			} else {
				return ResolveResult.error("无法解析网易云短链，请检查网络或直接复制完整歌曲链接");
			}
		}

		return switch (target.kind()) {
			case NETEASE_SONG -> resolveSingleSong(target.id(), config);
			case NETEASE_PLAYLIST -> resolvePlaylist(target.id(), config);
			case NETEASE_ALBUM -> resolveAlbum(target.id(), config);
			case NETEASE_PROGRAM -> resolveProgram(target.id(), config);
			case DIRECT_AUDIO_URL -> ResolveResult.ok(
				List.of(TrackInfo.direct(target.rawUrl(), "")),
				"已添加直链音频"
			);
			case NETEASE_SHORT_LINK -> ResolveResult.error("短链解析失败");
		};
	}

	/**
	 * Resolves a fresh playable HTTP(S) audio stream URL for a {@link TrackInfo}.
	 */
	public static StreamResolution resolvePlayableStream(TrackInfo track, SpeakerConfig config) {
		if (track == null) {
			return StreamResolution.error("无效音轨");
		}
		if (track.isDirect()) {
			return StreamResolution.ok(track.audioUrl(), false, "直链播放");
		}
		if (!track.isNetEase()) {
			return StreamResolution.error("不支持的音轨类型：" + track.sourceType());
		}

		long songId = track.neteaseId();
		String customBase = config.customApiBaseUrl == null ? "" : config.customApiBaseUrl.trim();
		String cookieHeader = config.buildNormalizedCookieHeader();

		// 1. User-configured custom API endpoint (NeteaseCloudMusicApi / Meting template)
		if (!customBase.isEmpty()) {
			StreamResolution customRes = resolveViaCustomApi(songId, customBase, cookieHeader, config);
			if (customRes.success()) {
				return customRes;
			}
			LOGGER.debug("Custom API stream lookup failed for song {}: {}", songId, customRes.message());
		}

		// 2. Official NetEase enhance player API (supports MUSIC_U cookie for VIP/high-bitrate songs)
		StreamResolution enhanceRes = resolveViaOfficialEnhanceApi(songId, cookieHeader, config.preferredBitrate());
		if (enhanceRes.success() && !enhanceRes.isTrialPreview()) {
			return enhanceRes;
		}

		// 3. Official outer-chain MP3 redirect probe (works for free tracks without login)
		String outerUrl = "https://music.163.com/song/media/outer/url?id=" + songId + ".mp3";
		String redirected = probeOuterAudioUrl(outerUrl, cookieHeader);
		if (redirected != null) {
			return StreamResolution.ok(redirected, false, "网易云官方外链");
		}

		// If enhance API returned a free trial clip (30s preview of a VIP song), allow playing it with a clear warning
		if (enhanceRes.success() && enhanceRes.isTrialPreview()) {
			return StreamResolution.ok(
				enhanceRes.streamUrl(),
				true,
				"该曲目为 VIP 歌曲，当前播放试听片段（可在「设置」配置 MUSIC_U Cookie 或自定义 API）"
			);
		}

		return StreamResolution.error(
			"该网易云歌曲可能受 VIP/版权限制无法直连播放；可在音响「设置」中配置个人 MUSIC_U Cookie 或自定义解析 API"
		);
	}

	private static ResolveResult resolveSingleSong(long songId, SpeakerConfig config) {
		String customBase = config.customApiBaseUrl == null ? "" : config.customApiBaseUrl.trim();
		String cookie = config.buildNormalizedCookieHeader();

		if (!customBase.isEmpty() && !customBase.contains("{id}")) {
			try {
				String body = httpGet(customBase + "/song/detail?ids=" + songId, cookie);
				List<TrackInfo> parsed = parseSongDetailJson(body, songId);
				if (!parsed.isEmpty()) {
					return ResolveResult.ok(parsed, "已解析网易云单曲：" + parsed.getFirst().displayLabel());
				}
			} catch (Exception e) {
				LOGGER.debug("Custom API song detail failed for {}: {}", songId, e.getMessage());
			}
		}

		try {
			String url = "https://music.163.com/api/song/detail/?id=" + songId + "&ids=[" + songId + "]";
			String body = httpGet(url, cookie);
			List<TrackInfo> parsed = parseSongDetailJson(body, songId);
			if (!parsed.isEmpty()) {
				return ResolveResult.ok(parsed, "已解析网易云单曲：" + parsed.getFirst().displayLabel());
			}
		} catch (Exception e) {
			LOGGER.warn("Official song detail lookup failed for {}, falling back to ID-only track: {}", songId, e.getMessage());
		}

		// Even if metadata API is throttled, still allow playing by song ID!
		TrackInfo fallback = TrackInfo.netease(songId, "网易云歌曲 #" + songId, "", 0);
		return ResolveResult.ok(List.of(fallback), "已添加网易云歌曲 #" + songId);
	}

	private static ResolveResult resolvePlaylist(long playlistId, SpeakerConfig config) {
		int limit = config.maxPlaylistTracks;
		String customBase = config.customApiBaseUrl == null ? "" : config.customApiBaseUrl.trim();
		String cookie = config.buildNormalizedCookieHeader();

		if (!customBase.isEmpty() && !customBase.contains("{id}")) {
			try {
				String body = httpGet(customBase + "/playlist/track/all?id=" + playlistId + "&limit=" + limit, cookie);
				List<TrackInfo> tracks = parseTrackArrayFromRoot(body, "songs", limit);
				if (!tracks.isEmpty()) {
					return ResolveResult.ok(tracks, "已导入歌单，共 " + tracks.size() + " 首曲目");
				}
			} catch (Exception e) {
				LOGGER.debug("Custom API playlist/track/all failed for {}: {}", playlistId, e.getMessage());
			}
		}

		String[] endpoints = new String[] {
			"https://music.163.com/api/v6/playlist/detail?id=" + playlistId + "&n=" + limit,
			"https://music.163.com/api/playlist/detail?id=" + playlistId
		};
		for (String endpoint : endpoints) {
			try {
				String body = httpGet(endpoint, cookie);
				List<TrackInfo> tracks = parsePlaylistJson(body, limit);
				if (!tracks.isEmpty()) {
					return ResolveResult.ok(tracks, "已导入歌单，共 " + tracks.size() + " 首曲目");
				}
			} catch (Exception e) {
				LOGGER.debug("Playlist endpoint {} failed: {}", endpoint, e.getMessage());
			}
		}

		return ResolveResult.error("无法读取歌单 #" + playlistId + "（可能为私密歌单或受接口限制）");
	}

	private static ResolveResult resolveAlbum(long albumId, SpeakerConfig config) {
		int limit = config.maxPlaylistTracks;
		String customBase = config.customApiBaseUrl == null ? "" : config.customApiBaseUrl.trim();
		String cookie = config.buildNormalizedCookieHeader();

		List<String> endpoints = new ArrayList<>();
		if (!customBase.isEmpty() && !customBase.contains("{id}")) {
			endpoints.add(customBase + "/album?id=" + albumId);
		}
		endpoints.add("https://music.163.com/api/album/" + albumId);

		for (String endpoint : endpoints) {
			try {
				String body = httpGet(endpoint, cookie);
				List<TrackInfo> tracks = parseAlbumJson(body, limit);
				if (!tracks.isEmpty()) {
					return ResolveResult.ok(tracks, "已导入专辑，共 " + tracks.size() + " 首曲目");
				}
			} catch (Exception e) {
				LOGGER.debug("Album endpoint {} failed: {}", endpoint, e.getMessage());
			}
		}
		return ResolveResult.error("无法读取专辑 #" + albumId);
	}

	private static ResolveResult resolveProgram(long programId, SpeakerConfig config) {
		String cookie = config.buildNormalizedCookieHeader();
		try {
			String body = httpGet("https://music.163.com/api/dj/program/detail?id=" + programId, cookie);
			JsonObject root = JsonParser.parseString(body).getAsJsonObject();
			if (root.has("program") && root.get("program").isJsonObject()) {
				JsonObject program = root.getAsJsonObject("program");
				if (program.has("mainSong") && program.get("mainSong").isJsonObject()) {
					TrackInfo info = parseSingleSongObject(program.getAsJsonObject("mainSong"));
					if (info != null) {
						return ResolveResult.ok(List.of(info), "已解析网易云电台节目：" + info.displayLabel());
					}
				}
			}
		} catch (Exception e) {
			LOGGER.debug("DJ program lookup failed for {}: {}", programId, e.getMessage());
		}
		return ResolveResult.error("无法解析网易云电台节目 #" + programId);
	}

	private static StreamResolution resolveViaCustomApi(
		long songId,
		String customBase,
		String cookieHeader,
		SpeakerConfig config
	) {
		// Template mode (e.g. Meting API: https://api.example.com/?type=url&id={id})
		if (customBase.contains("{id}")) {
			String url = customBase.replace("{id}", Long.toString(songId));
			String probed = probeAudioOrJsonUrl(url, cookieHeader);
			if (probed != null) {
				return StreamResolution.ok(probed, false, "自定义模板 API");
			}
			return StreamResolution.error("自定义模板 API 未返回有效音频地址");
		}

		// Standard NeteaseCloudMusicApi mode
		String[] candidateUrls = new String[] {
			customBase + "/song/url/v1?id=" + songId + "&level=" + config.audioQuality,
			customBase + "/song/url?id=" + songId + "&br=" + config.preferredBitrate()
		};
		for (String apiUrl : candidateUrls) {
			try {
				String finalApiUrl = apiUrl;
				if (!cookieHeader.isEmpty()) {
					finalApiUrl += "&cookie=" + URLEncoder.encode(cookieHeader, StandardCharsets.UTF_8);
				}
				String body = httpGet(finalApiUrl, cookieHeader);
				StreamResolution parsed = parseEnhanceUrlJson(body);
				if (parsed.success() && isSupportedDecoderUrl(parsed.streamUrl())) {
					return parsed;
				}
			} catch (Exception e) {
				LOGGER.debug("Custom API {} failed: {}", apiUrl, e.getMessage());
			}
		}
		return StreamResolution.error("自定义 API 未返回可解码的 MP3/OGG/WAV 地址");
	}

	private static StreamResolution resolveViaOfficialEnhanceApi(long songId, String cookieHeader, int bitrate) {
		String[] endpoints = new String[] {
			"https://interface3.music.163.com/api/song/enhance/player/url?ids=[" + songId + "]&br=" + bitrate,
			"https://music.163.com/api/song/enhance/player/url?ids=[" + songId + "]&br=" + bitrate
		};
		for (String endpoint : endpoints) {
			try {
				String body = httpGet(endpoint, cookieHeader);
				StreamResolution res = parseEnhanceUrlJson(body);
				if (res.success()) {
					return res;
				}
			} catch (Exception e) {
				LOGGER.debug("Official enhance API {} failed: {}", endpoint, e.getMessage());
			}
		}
		return StreamResolution.error("官方音频流接口未返回地址");
	}

	/**
	 * Parses NetEase {@code /song/enhance/player/url} and {@code /song/url/v1} JSON responses.
	 * Package-private for unit tests.
	 */
	static StreamResolution parseEnhanceUrlJson(String json) {
		if (json == null || json.isBlank()) {
			return StreamResolution.error("空响应");
		}
		try {
			JsonObject root = JsonParser.parseString(json).getAsJsonObject();
			if (!root.has("data") || !root.get("data").isJsonArray()) {
				return StreamResolution.error("响应缺少 data 字段");
			}
			JsonArray arr = root.getAsJsonArray("data");
			if (arr.isEmpty() || !arr.get(0).isJsonObject()) {
				return StreamResolution.error("响应 data 为空");
			}
			JsonObject item = arr.get(0).getAsJsonObject();
			if (!item.has("url") || item.get("url").isJsonNull()) {
				return StreamResolution.error("音频 URL 为空（VIP/版权受限）");
			}
			String url = item.get("url").getAsString().trim();
			if (url.isEmpty()) {
				return StreamResolution.error("音频 URL 为空");
			}
			if (url.startsWith("http://")) {
				url = "https://" + url.substring("http://".length());
			}
			boolean trial = item.has("freeTrialInfo") && !item.get("freeTrialInfo").isJsonNull();
			return StreamResolution.ok(url, trial, trial ? "VIP 试听片段" : "网易云官方流");
		} catch (Exception e) {
			return StreamResolution.error("解析音频地址响应失败：" + e.getMessage());
		}
	}

	/**
	 * Parses NetEase song detail JSON ({@code songs: [...]}). Package-private for unit tests.
	 */
	static List<TrackInfo> parseSongDetailJson(String json, long fallbackId) {
		List<TrackInfo> out = new ArrayList<>();
		if (json == null || json.isBlank()) {
			return out;
		}
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		if (root.has("songs") && root.get("songs").isJsonArray()) {
			for (JsonElement el : root.getAsJsonArray("songs")) {
				if (el.isJsonObject()) {
					TrackInfo info = parseSingleSongObject(el.getAsJsonObject());
					if (info != null) {
						out.add(info);
					}
				}
			}
		}
		if (out.isEmpty() && fallbackId > 0L) {
			return List.of();
		}
		return out;
	}

	/**
	 * Parses NetEase playlist detail JSON ({@code result.tracks} or {@code playlist.tracks}).
	 * Package-private for unit tests.
	 */
	static List<TrackInfo> parsePlaylistJson(String json, int maxTracks) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		JsonArray tracksArr = null;
		if (root.has("playlist") && root.get("playlist").isJsonObject()) {
			JsonObject pl = root.getAsJsonObject("playlist");
			if (pl.has("tracks") && pl.get("tracks").isJsonArray()) {
				tracksArr = pl.getAsJsonArray("tracks");
			}
		}
		if ((tracksArr == null || tracksArr.isEmpty()) && root.has("result") && root.get("result").isJsonObject()) {
			JsonObject res = root.getAsJsonObject("result");
			if (res.has("tracks") && res.get("tracks").isJsonArray()) {
				tracksArr = res.getAsJsonArray("tracks");
			}
		}
		if (tracksArr == null) {
			return List.of();
		}
		return parseTrackArray(tracksArr, maxTracks);
	}

	static List<TrackInfo> parseAlbumJson(String json, int maxTracks) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		if (root.has("songs") && root.get("songs").isJsonArray()) {
			return parseTrackArray(root.getAsJsonArray("songs"), maxTracks);
		}
		if (root.has("album") && root.get("album").isJsonObject()) {
			JsonObject album = root.getAsJsonObject("album");
			if (album.has("songs") && album.get("songs").isJsonArray()) {
				return parseTrackArray(album.getAsJsonArray("songs"), maxTracks);
			}
		}
		return List.of();
	}

	private static List<TrackInfo> parseTrackArrayFromRoot(String json, String field, int maxTracks) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		if (root.has(field) && root.get(field).isJsonArray()) {
			return parseTrackArray(root.getAsJsonArray(field), maxTracks);
		}
		return List.of();
	}

	private static List<TrackInfo> parseTrackArray(JsonArray arr, int maxTracks) {
		List<TrackInfo> tracks = new ArrayList<>();
		for (JsonElement el : arr) {
			if (tracks.size() >= maxTracks) {
				break;
			}
			if (el.isJsonObject()) {
				TrackInfo info = parseSingleSongObject(el.getAsJsonObject());
				if (info != null) {
					tracks.add(info);
				}
			}
		}
		return tracks;
	}

	private static TrackInfo parseSingleSongObject(JsonObject song) {
		long id = getLong(song, "id", 0L);
		if (id <= 0L) {
			return null;
		}
		String title = getString(song, "name", "网易云歌曲 #" + id);
		String artist = extractArtists(song);
		long durationMs = getLong(song, "dt", getLong(song, "duration", 0L));
		int durationSec = durationMs > 0L ? (int) Math.max(1L, Math.round(durationMs / 1000.0)) : 0;
		return TrackInfo.netease(id, title, artist, durationSec);
	}

	private static String extractArtists(JsonObject song) {
		JsonArray arr = null;
		if (song.has("ar") && song.get("ar").isJsonArray()) {
			arr = song.getAsJsonArray("ar");
		} else if (song.has("artists") && song.get("artists").isJsonArray()) {
			arr = song.getAsJsonArray("artists");
		}
		if (arr == null || arr.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (JsonElement el : arr) {
			if (el.isJsonObject()) {
				String name = getString(el.getAsJsonObject(), "name", "");
				if (!name.isBlank()) {
					if (!sb.isEmpty()) {
						sb.append(" / ");
					}
					sb.append(name);
				}
			}
		}
		return sb.toString();
	}

	private static String expandShortUrl(String shortUrl) {
		String current = shortUrl;
		for (int hops = 0; hops < 5; hops++) {
			try {
				HttpRequest req = HttpRequest.newBuilder(URI.create(current))
					.timeout(Duration.ofSeconds(8))
					.header("User-Agent", USER_AGENT)
					.GET()
					.build();
				HttpResponse<Void> resp = NO_REDIRECT_CLIENT.send(req, HttpResponse.BodyHandlers.discarding());
				int code = resp.statusCode();
				if (code >= 300 && code < 400) {
					Optional<String> loc = resp.headers().firstValue("Location");
					if (loc.isEmpty()) {
						break;
					}
					URI nextUri = URI.create(current).resolve(loc.get().trim());
					current = nextUri.toString();
					Optional<NetEaseUrlParser.ParsedTarget> check = NetEaseUrlParser.parse(current);
					if (check.isPresent() && check.get().kind() != NetEaseUrlParser.Kind.NETEASE_SHORT_LINK) {
						return current;
					}
				} else {
					break;
				}
			} catch (Exception e) {
				LOGGER.debug("Short link expansion stopped at {}: {}", current, e.getMessage());
				break;
			}
		}
		return current;
	}

	private static String probeOuterAudioUrl(String outerUrl, String cookieHeader) {
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(outerUrl))
				.timeout(Duration.ofSeconds(8))
				.header("User-Agent", USER_AGENT)
				.header("Referer", NETEASE_REFERER)
				.GET();
			if (!cookieHeader.isEmpty()) {
				builder.header("Cookie", cookieHeader);
			}
			HttpResponse<Void> resp = NO_REDIRECT_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.discarding());
			int code = resp.statusCode();
			if (code >= 300 && code < 400) {
				String loc = resp.headers().firstValue("Location").orElse("").trim();
				if (loc.isEmpty() || loc.endsWith("/404") || loc.contains("music.163.com/404")) {
					return null;
				}
				if (loc.startsWith("http://")) {
					loc = "https://" + loc.substring("http://".length());
				}
				return loc;
			}
			if (code == 200) {
				String ct = resp.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
				if (ct.contains("audio") || ct.contains("octet-stream")) {
					return outerUrl;
				}
			}
		} catch (Exception e) {
			LOGGER.debug("Outer URL probe failed for {}: {}", outerUrl, e.getMessage());
		}
		return null;
	}

	private static String probeAudioOrJsonUrl(String url, String cookieHeader) {
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(8))
				.header("User-Agent", USER_AGENT)
				.GET();
			if (!cookieHeader.isEmpty()) {
				builder.header("Cookie", cookieHeader);
			}
			HttpResponse<String> resp = HTTP_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
			int code = resp.statusCode();
			if (code < 200 || code >= 300) {
				return null;
			}
			String ct = resp.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
			if (ct.contains("audio") || ct.contains("octet-stream")) {
				return resp.uri().toString();
			}
			String body = resp.body();
			if (body != null && body.trim().startsWith("{")) {
				StreamResolution res = parseEnhanceUrlJson(body);
				if (res.success()) {
					return res.streamUrl();
				}
				JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
				if (obj.has("url") && !obj.get("url").isJsonNull()) {
					return obj.get("url").getAsString().trim();
				}
			} else if (body != null && body.trim().startsWith("[")) {
				JsonArray arr = JsonParser.parseString(body).getAsJsonArray();
				if (!arr.isEmpty() && arr.get(0).isJsonObject()) {
					JsonObject obj = arr.get(0).getAsJsonObject();
					if (obj.has("url") && !obj.get("url").isJsonNull()) {
						return obj.get("url").getAsString().trim();
					}
				}
			}
		} catch (Exception e) {
			LOGGER.debug("Template API probe failed for {}: {}", url, e.getMessage());
		}
		return null;
	}

	private static boolean isSupportedDecoderUrl(String url) {
		if (url == null || url.isBlank()) {
			return false;
		}
		String lower = url.toLowerCase(Locale.ROOT);
		int q = lower.indexOf('?');
		String path = q >= 0 ? lower.substring(0, q) : lower;
		// Built-in pure-Java decoders support MP3, OGG, and WAV streams (reject FLAC/M4A so we fall back to MP3)
		return !(path.endsWith(".flac") || path.endsWith(".m4a") || path.endsWith(".aac") || path.endsWith(".ape"));
	}

	private static String httpGet(String url, String cookieHeader) throws IOException, InterruptedException {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(10))
			.header("User-Agent", USER_AGENT)
			.header("Referer", NETEASE_REFERER)
			.header("Accept", "application/json, text/plain, */*")
			.GET();
		if (cookieHeader != null && !cookieHeader.isBlank()) {
			builder.header("Cookie", cookieHeader);
		}
		HttpResponse<String> resp = HTTP_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
			throw new IOException("HTTP " + resp.statusCode() + " from " + url);
		}
		return resp.body();
	}

	private static String getString(JsonObject obj, String key, String fallback) {
		if (obj.has(key) && !obj.get(key).isJsonNull()) {
			return obj.get(key).getAsString();
		}
		return fallback;
	}

	private static long getLong(JsonObject obj, String key, long fallback) {
		if (obj.has(key) && !obj.get(key).isJsonNull()) {
			try {
				return obj.get(key).getAsLong();
			} catch (Exception ignored) {
				return fallback;
			}
		}
		return fallback;
	}
}
