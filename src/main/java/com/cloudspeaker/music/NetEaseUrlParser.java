package com.cloudspeaker.music;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses raw user input (pasted links, NetEase App share messages, short links, raw numeric IDs,
 * or direct MP3/OGG/WAV URLs) into structured targets.
 */
public final class NetEaseUrlParser {
	private static final Pattern URL_EXTRACT_PATTERN =
		Pattern.compile("(https?://[^\\s\\u3000\"'<>\\)\\]）】》]+)", Pattern.CASE_INSENSITIVE);
	private static final Pattern PURE_ID_PATTERN = Pattern.compile("^\\d{4,15}$");
	private static final Pattern SHORT_LINK_PATTERN =
		Pattern.compile("https?://(?:163cn\\.tv|163cn\\.link)/[A-Za-z0-9_-]+", Pattern.CASE_INSENSITIVE);

	// Matches query parameter id=12345 (works with #/song?id=, /song?id=, /m/song?id=, outer/url?id=123.mp3)
	private static final Pattern QUERY_ID_PATTERN = Pattern.compile("[?&]id=(\\d+)(?:\\.mp3)?", Pattern.CASE_INSENSITIVE);
	// Matches path-style IDs like /song/123456 or /playlist/123456 or /album/123456 or /program/123456
	private static final Pattern PATH_TYPE_ID_PATTERN =
		Pattern.compile("/(song|playlist|album|program|dj)(?:/|\\?id=)(\\d+)", Pattern.CASE_INSENSITIVE);
	// Matches song/media/outer/url?id=12345.mp3
	private static final Pattern OUTER_URL_PATTERN =
		Pattern.compile("music\\.163\\.com/song/media/outer/url\\?id=(\\d+)", Pattern.CASE_INSENSITIVE);

	private NetEaseUrlParser() {
	}

	public enum Kind {
		NETEASE_SONG,
		NETEASE_PLAYLIST,
		NETEASE_ALBUM,
		NETEASE_PROGRAM,
		NETEASE_SHORT_LINK,
		DIRECT_AUDIO_URL
	}

	public record ParsedTarget(Kind kind, long id, String rawUrl) {
	}

	/**
	 * Parses user-pasted text into a {@link ParsedTarget}.
	 * Automatically extracts URLs embedded inside NetEase Cloud Music share text such as:
	 * {@code 分享陈奕迅的单曲《孤勇者》: https://y.music.163.com/m/song?id=1901371647 (@网易云音乐)}.
	 */
	public static Optional<ParsedTarget> parse(String rawInput) {
		if (rawInput == null) {
			return Optional.empty();
		}
		String trimmed = rawInput.trim();
		if (trimmed.isEmpty()) {
			return Optional.empty();
		}

		// Bare NetEase song ID (e.g. "1901371647")
		if (PURE_ID_PATTERN.matcher(trimmed).matches()) {
			try {
				long id = Long.parseLong(trimmed);
				if (id > 0L) {
					return Optional.of(new ParsedTarget(Kind.NETEASE_SONG, id, trimmed));
				}
			} catch (NumberFormatException ignored) {
				return Optional.empty();
			}
		}

		// Extract first http(s) URL from arbitrary pasted share text
		String candidateUrl = extractFirstUrl(trimmed);
		if (candidateUrl == null) {
			// Handle schemeless URLs like "music.163.com/#/song?id=12345" or "163cn.tv/abc"
			if (trimmed.startsWith("music.163.com")
				|| trimmed.startsWith("y.music.163.com")
				|| trimmed.startsWith("m.music.163.com")
				|| trimmed.startsWith("163cn.tv")
				|| trimmed.startsWith("163cn.link")) {
				candidateUrl = "https://" + trimmed.split("\\s+")[0];
			} else {
				return Optional.empty();
			}
		}

		// Clean trailing punctuation commonly copied from chat messages
		candidateUrl = stripTrailingPunctuation(candidateUrl);
		String lower = candidateUrl.toLowerCase(Locale.ROOT);

		// Short links (163cn.tv / 163cn.link) require HTTP redirect resolution
		if (SHORT_LINK_PATTERN.matcher(candidateUrl).find()) {
			return Optional.of(new ParsedTarget(Kind.NETEASE_SHORT_LINK, 0L, candidateUrl));
		}

		// NetEase outer chain mp3 URL
		Matcher outerMatcher = OUTER_URL_PATTERN.matcher(candidateUrl);
		if (outerMatcher.find()) {
			long id = parsePositiveLong(outerMatcher.group(1));
			if (id > 0L) {
				return Optional.of(new ParsedTarget(Kind.NETEASE_SONG, id, candidateUrl));
			}
		}

		// Any NetEase domain URL
		if (isNetEaseDomain(lower)) {
			// Determine entity kind from path/fragment
			Kind detectedKind = detectNetEaseKind(lower);
			if (detectedKind != null) {
				Matcher queryMatcher = QUERY_ID_PATTERN.matcher(candidateUrl);
				if (queryMatcher.find()) {
					long id = parsePositiveLong(queryMatcher.group(1));
					if (id > 0L) {
						return Optional.of(new ParsedTarget(detectedKind, id, candidateUrl));
					}
				}
			}

			Matcher pathMatcher = PATH_TYPE_ID_PATTERN.matcher(candidateUrl);
			if (pathMatcher.find()) {
				Kind kind = kindFromToken(pathMatcher.group(1));
				long id = parsePositiveLong(pathMatcher.group(2));
				if (kind != null && id > 0L) {
					return Optional.of(new ParsedTarget(kind, id, candidateUrl));
				}
			}

			// Fallback: NetEase URL with ?id= defaults to song
			Matcher fallbackQuery = QUERY_ID_PATTERN.matcher(candidateUrl);
			if (fallbackQuery.find()) {
				long id = parsePositiveLong(fallbackQuery.group(1));
				if (id > 0L) {
					return Optional.of(new ParsedTarget(Kind.NETEASE_SONG, id, candidateUrl));
				}
			}

			// Could be a NetEase redirect/share URL (e.g., y.music.163.com/...)
			return Optional.of(new ParsedTarget(Kind.NETEASE_SHORT_LINK, 0L, candidateUrl));
		}

		// Direct HTTP/HTTPS audio stream URL
		if (lower.startsWith("http://") || lower.startsWith("https://")) {
			return Optional.of(new ParsedTarget(Kind.DIRECT_AUDIO_URL, 0L, candidateUrl));
		}

		return Optional.empty();
	}

	private static String extractFirstUrl(String text) {
		Matcher m = URL_EXTRACT_PATTERN.matcher(text);
		return m.find() ? m.group(1) : null;
	}

	private static String stripTrailingPunctuation(String url) {
		int end = url.length();
		while (end > 0) {
			char c = url.charAt(end - 1);
			if (c == ',' || c == '.' || c == ';' || c == '!' || c == '。' || c == '，' || c == '！') {
				end--;
			} else {
				break;
			}
		}
		return url.substring(0, end);
	}

	private static boolean isNetEaseDomain(String lowerUrl) {
		return lowerUrl.contains("://music.163.com/")
			|| lowerUrl.contains("://y.music.163.com/")
			|| lowerUrl.contains("://m.music.163.com/")
			|| lowerUrl.contains("://st.music.163.com/")
			|| lowerUrl.contains("://music.163.com#")
			|| lowerUrl.contains("://music.163.com?");
	}

	private static Kind detectNetEaseKind(String lowerUrl) {
		if (lowerUrl.contains("/playlist") || lowerUrl.contains("#/playlist") || lowerUrl.contains("/my/m/music/playlist")) {
			return Kind.NETEASE_PLAYLIST;
		}
		if (lowerUrl.contains("/album") || lowerUrl.contains("#/album")) {
			return Kind.NETEASE_ALBUM;
		}
		if (lowerUrl.contains("/program") || lowerUrl.contains("#/program") || lowerUrl.contains("/dj?") || lowerUrl.contains("#/dj")) {
			return Kind.NETEASE_PROGRAM;
		}
		if (lowerUrl.contains("/song") || lowerUrl.contains("#/song")) {
			return Kind.NETEASE_SONG;
		}
		return null;
	}

	private static Kind kindFromToken(String token) {
		return switch (token.toLowerCase(Locale.ROOT)) {
			case "song" -> Kind.NETEASE_SONG;
			case "playlist" -> Kind.NETEASE_PLAYLIST;
			case "album" -> Kind.NETEASE_ALBUM;
			case "program", "dj" -> Kind.NETEASE_PROGRAM;
			default -> null;
		};
	}

	private static long parsePositiveLong(String s) {
		try {
			long v = Long.parseLong(s);
			return v > 0L ? v : 0L;
		} catch (NumberFormatException e) {
			return 0L;
		}
	}
}
