package com.cloudspeaker.music;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local JSON configuration for NetEase API / Cookie settings and audio preferences.
 * Stored per-installation under {@code config/cloudspeaker.json} so sensitive credentials
 * (like a personal {@code MUSIC_U} cookie) NEVER leave the player's machine or get synced over the network.
 */
public final class SpeakerConfig {
	private static final Logger LOGGER = LoggerFactory.getLogger("cloudspeaker");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private static volatile SpeakerConfig instance = new SpeakerConfig();
	private static volatile Path configPath;

	public String neteaseCookie = "";
	public String customApiBaseUrl = "";
	public String audioQuality = "exhigh"; // standard | higher | exhigh
	public float localGainMultiplier = 1.0F;
	public boolean pauseWhenGamePaused = true;
	public boolean showNowPlayingNotice = true;
	public int maxPlaylistTracks = 60;

	public static SpeakerConfig get() {
		return instance;
	}

	public static synchronized void load(Path path) {
		configPath = path;
		if (Files.exists(path)) {
			try {
				String json = Files.readString(path, StandardCharsets.UTF_8);
				SpeakerConfig loaded = GSON.fromJson(json, SpeakerConfig.class);
				if (loaded != null) {
					loaded.sanitize();
					instance = loaded;
					return;
				}
			} catch (Exception e) {
				LOGGER.warn("Failed to read Cloud Speaker config from {}, using defaults: {}", path, e.getMessage());
			}
		}
		instance = new SpeakerConfig();
		save();
	}

	public static synchronized void save() {
		instance.sanitize();
		if (configPath == null) {
			return;
		}
		try {
			Files.createDirectories(configPath.getParent());
			Files.writeString(configPath, GSON.toJson(instance), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOGGER.warn("Failed to write Cloud Speaker config to {}: {}", configPath, e.getMessage());
		}
	}

	public void sanitize() {
		if (this.neteaseCookie == null) {
			this.neteaseCookie = "";
		} else {
			this.neteaseCookie = this.neteaseCookie.trim();
		}
		if (this.customApiBaseUrl == null) {
			this.customApiBaseUrl = "";
		} else {
			this.customApiBaseUrl = this.customApiBaseUrl.trim();
			while (this.customApiBaseUrl.endsWith("/")) {
				this.customApiBaseUrl = this.customApiBaseUrl.substring(0, this.customApiBaseUrl.length() - 1);
			}
		}
		if (this.audioQuality == null
			|| (!this.audioQuality.equals("standard")
				&& !this.audioQuality.equals("higher")
				&& !this.audioQuality.equals("exhigh"))) {
			this.audioQuality = "exhigh";
		}
		this.localGainMultiplier = Math.max(0.0F, Math.min(2.0F, this.localGainMultiplier));
		this.maxPlaylistTracks = Math.max(1, Math.min(200, this.maxPlaylistTracks));
	}

	/**
	 * Normalizes user input into a valid HTTP Cookie header containing MUSIC_U.
	 * Accepts either a bare MUSIC_U value or a full cookie string such as "MUSIC_U=...; __csrf=...".
	 */
	public String buildNormalizedCookieHeader() {
		String raw = this.neteaseCookie == null ? "" : this.neteaseCookie.trim();
		if (raw.isEmpty()) {
			return "";
		}
		if (raw.contains("MUSIC_U=")) {
			return raw;
		}
		return "MUSIC_U=" + raw + "; os=pc; appver=2.9.7";
	}

	public int preferredBitrate() {
		return switch (this.audioQuality) {
			case "standard" -> 128000;
			case "higher" -> 192000;
			default -> 320000;
		};
	}

	public static SpeakerConfig copyForTesting() {
		SpeakerConfig copy = new SpeakerConfig();
		copy.neteaseCookie = instance.neteaseCookie;
		copy.customApiBaseUrl = instance.customApiBaseUrl;
		copy.audioQuality = instance.audioQuality;
		copy.localGainMultiplier = instance.localGainMultiplier;
		copy.pauseWhenGamePaused = instance.pauseWhenGamePaused;
		copy.showNowPlayingNotice = instance.showNowPlayingNotice;
		copy.maxPlaylistTracks = instance.maxPlaylistTracks;
		return copy;
	}
}
