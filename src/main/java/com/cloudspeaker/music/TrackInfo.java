package com.cloudspeaker.music;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Immutable metadata record representing one playable track in a speaker queue.
 * For NetEase tracks, {@code neteaseId} is persisted so clients always resolve a fresh CDN stream URL.
 */
public record TrackInfo(
	String sourceType,
	long neteaseId,
	String title,
	String artist,
	String audioUrl,
	int durationSeconds
) {
	public static final String SOURCE_NETEASE = "netease";
	public static final String SOURCE_DIRECT = "direct";

	public static final Codec<TrackInfo> CODEC = RecordCodecBuilder.create(instance ->
		instance.group(
			Codec.STRING.fieldOf("source_type").forGetter(TrackInfo::sourceType),
			Codec.LONG.optionalFieldOf("netease_id", 0L).forGetter(TrackInfo::neteaseId),
			Codec.STRING.optionalFieldOf("title", "").forGetter(TrackInfo::title),
			Codec.STRING.optionalFieldOf("artist", "").forGetter(TrackInfo::artist),
			Codec.STRING.optionalFieldOf("audio_url", "").forGetter(TrackInfo::audioUrl),
			Codec.INT.optionalFieldOf("duration_seconds", 0).forGetter(TrackInfo::durationSeconds)
		).apply(instance, TrackInfo::new)
	);

	public static final StreamCodec<FriendlyByteBuf, TrackInfo> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.STRING_UTF8, TrackInfo::sourceType,
		ByteBufCodecs.VAR_LONG, TrackInfo::neteaseId,
		ByteBufCodecs.STRING_UTF8, TrackInfo::title,
		ByteBufCodecs.STRING_UTF8, TrackInfo::artist,
		ByteBufCodecs.STRING_UTF8, TrackInfo::audioUrl,
		ByteBufCodecs.VAR_INT, TrackInfo::durationSeconds,
		TrackInfo::new
	);

	public TrackInfo {
		sourceType = (sourceType == null || sourceType.isBlank()) ? SOURCE_NETEASE : sourceType;
		title = title == null ? "" : truncate(title.trim(), 160);
		artist = artist == null ? "" : truncate(artist.trim(), 120);
		audioUrl = audioUrl == null ? "" : truncate(audioUrl.trim(), 1024);
		durationSeconds = Math.max(0, durationSeconds);
	}

	public static TrackInfo netease(long songId, String title, String artist, int durationSeconds) {
		String safeTitle = (title == null || title.isBlank()) ? ("网易云歌曲 #" + songId) : title;
		return new TrackInfo(SOURCE_NETEASE, songId, safeTitle, artist == null ? "" : artist, "", durationSeconds);
	}

	public static TrackInfo direct(String url, String title) {
		String safeTitle = (title == null || title.isBlank()) ? inferTitleFromUrl(url) : title;
		return new TrackInfo(SOURCE_DIRECT, 0L, safeTitle, "直链音频", url, 0);
	}

	public boolean isNetEase() {
		return SOURCE_NETEASE.equals(this.sourceType) && this.neteaseId > 0L;
	}

	public boolean isDirect() {
		return SOURCE_DIRECT.equals(this.sourceType) && !this.audioUrl.isBlank();
	}

	public String displayLabel() {
		if (!this.artist.isBlank() && !this.artist.equals("直链音频")) {
			return this.title + " - " + this.artist;
		}
		return this.title.isBlank() ? (isNetEase() ? ("网易云 #" + this.neteaseId) : this.audioUrl) : this.title;
	}

	public String canonicalKey() {
		if (isNetEase()) {
			return "netease:" + this.neteaseId;
		}
		return "direct:" + this.audioUrl;
	}

	public CompoundTag toTag() {
		CompoundTag tag = new CompoundTag();
		tag.putString("SourceType", this.sourceType);
		tag.putLong("NeteaseId", this.neteaseId);
		tag.putString("Title", this.title);
		tag.putString("Artist", this.artist);
		tag.putString("AudioUrl", this.audioUrl);
		tag.putInt("DurationSeconds", this.durationSeconds);
		return tag;
	}

	public static TrackInfo fromTag(CompoundTag tag) {
		return new TrackInfo(
			tag.getStringOr("SourceType", SOURCE_NETEASE),
			tag.getLongOr("NeteaseId", 0L),
			tag.getStringOr("Title", ""),
			tag.getStringOr("Artist", ""),
			tag.getStringOr("AudioUrl", ""),
			tag.getIntOr("DurationSeconds", 0)
		);
	}

	public static String inferTitleFromUrl(String url) {
		if (url == null || url.isBlank()) {
			return "未知音轨";
		}
		String stripped = url;
		int q = stripped.indexOf('?');
		if (q >= 0) {
			stripped = stripped.substring(0, q);
		}
		int hash = stripped.indexOf('#');
		if (hash >= 0) {
			stripped = stripped.substring(0, hash);
		}
		int slash = stripped.lastIndexOf('/');
		String name = (slash >= 0 && slash < stripped.length() - 1) ? stripped.substring(slash + 1) : stripped;
		if (name.isBlank()) {
			return "直链音频";
		}
		return truncate(name, 80);
	}

	private static String truncate(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max);
	}
}
