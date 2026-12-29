package com.cloudspeaker.client.gui;

import com.cloudspeaker.client.audio.ClientAudioManager;
import com.cloudspeaker.music.LoopMode;
import com.cloudspeaker.music.NetEaseApiClient;
import com.cloudspeaker.music.SpeakerConfig;
import com.cloudspeaker.music.SpeakerState;
import com.cloudspeaker.music.TrackInfo;
import com.cloudspeaker.network.SpeakerPayloads;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

/**
 * Interactive Hi-Fi console screen for both the 3D Speaker Block and Portable Speaker Item.
 * Allows pasting NetEase Cloud Music URLs (song/playlist/album/short link/ID) or direct MP3/OGG URLs,
 * managing the queue, adjusting volume/hearing range, and opening local Cookie/API settings.
 */
public class CloudSpeakerScreen extends Screen {
	private static final int PANEL_W = 368;
	private static final int PANEL_H = 248;
	private static final int QUEUE_ROW_H = 18;
	private static final int VISIBLE_ROWS = 4;

	private final boolean isPortable;
	private final BlockPos blockPos;
	private final int slotIndex;
	private final String speakerKey;

	private SpeakerState state;
	private EditBox urlInput;
	private Button playNowBtn;
	private Button addQueueBtn;
	private Button playPauseBtn;
	private Button loopBtn;
	private Button personalModeBtn;
	private VolumeSlider volumeSlider;
	private RangeSlider rangeSlider;

	private int panelX;
	private int panelY;
	private int queueX;
	private int queueY;
	private int queueW;
	private int queueH;
	private int scrollOffset = 0;

	private volatile boolean resolving = false;
	private volatile String feedbackText = "";
	private volatile int feedbackColor = 0xFFA8B2C2;
	private int animTick = 0;

	public CloudSpeakerScreen(
		boolean isPortable,
		BlockPos blockPos,
		int slotIndex,
		String speakerKey,
		SpeakerState initialState
	) {
		super(Component.translatable(isPortable ? "gui.cloudspeaker.title.portable" : "gui.cloudspeaker.title.block"));
		this.isPortable = isPortable;
		this.blockPos = blockPos;
		this.slotIndex = slotIndex;
		this.speakerKey = speakerKey;
		this.state = initialState == null ? (isPortable ? SpeakerState.EMPTY_PORTABLE : SpeakerState.EMPTY_BLOCK) : initialState;
	}

	public boolean matchesKey(String key) {
		return this.speakerKey.equals(key);
	}

	public void applySyncedState(SpeakerState nextState) {
		this.state = nextState;
		clampScroll();
		refreshControlLabels();
	}

	public void onStoppedFromServer() {
		if (this.state.playing()) {
			this.state = this.state.withPlaying(false, false);
			refreshControlLabels();
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		this.panelX = (this.width - PANEL_W) / 2;
		this.panelY = (this.height - PANEL_H) / 2;

		int pad = 12;
		int innerW = PANEL_W - pad * 2;
		int left = this.panelX + pad;

		// Top-right Settings button
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.settings"), btn ->
				this.minecraft.gui.setScreen(new CloudSpeakerSettingsScreen(this))
			).bounds(this.panelX + PANEL_W - 64, this.panelY + 7, 52, 18).build()
		);

		// URL Input Row (y = panelY + 32)
		int inputRowY = this.panelY + 32;
		int pasteW = 40;
		int inputW = innerW - pasteW - 4;
		String prevText = this.urlInput != null ? this.urlInput.getValue() : "";
		this.urlInput = new EditBox(this.font, left, inputRowY, inputW, 18, Component.translatable("gui.cloudspeaker.url_hint"));
		this.urlInput.setMaxLength(1024);
		this.urlInput.setHint(Component.translatable("gui.cloudspeaker.url_hint"));
		this.urlInput.setValue(prevText);
		this.addRenderableWidget(this.urlInput);

		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.paste"), btn -> {
				String clip = this.minecraft.keyboardHandler.getClipboard();
				if (clip != null && !clip.isBlank()) {
					this.urlInput.setValue(clip.trim());
					setFeedback("已从剪贴板粘贴链接，点击「立即播放」或按回车", 0xFF7DD3FC);
				} else {
					setFeedback("剪贴板为空", 0xFFFBBF24);
				}
			}).bounds(left + inputW + 4, inputRowY, pasteW, 18).build()
		);

		// Action buttons row (y = panelY + 54)
		int actionY = this.panelY + 54;
		int halfActionW = (innerW - 6) / 2;
		this.playNowBtn = this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.play_url"), btn -> resolveAndSubmit(false))
				.bounds(left, actionY, halfActionW, 18).build()
		);
		this.addQueueBtn = this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.append_url"), btn -> resolveAndSubmit(true))
				.bounds(left + halfActionW + 6, actionY, halfActionW, 18).build()
		);

		// Transport controls row (y = panelY + 114)
		int transportY = this.panelY + 114;
		int x = left;
		this.addRenderableWidget(
			Button.builder(Component.literal("⏮"), btn -> sendCommand(SpeakerPayloads.CommandAction.PREV_TRACK, List.of(), 0, 0.0F, 0L))
				.bounds(x, transportY, 26, 18).build()
		);
		x += 30;
		this.playPauseBtn = this.addRenderableWidget(
			Button.builder(Component.literal("▶ 播放"), btn -> sendCommand(SpeakerPayloads.CommandAction.TOGGLE_PLAY, List.of(), 0, 0.0F, 0L))
				.bounds(x, transportY, 64, 18).build()
		);
		x += 68;
		this.addRenderableWidget(
			Button.builder(Component.literal("⏭"), btn -> sendCommand(SpeakerPayloads.CommandAction.NEXT_TRACK, List.of(), 0, 0.0F, 0L))
				.bounds(x, transportY, 26, 18).build()
		);
		x += 32;
		this.loopBtn = this.addRenderableWidget(
			Button.builder(Component.translatable(this.state.loopMode().translationKey()), btn ->
				sendCommand(SpeakerPayloads.CommandAction.CYCLE_LOOP, List.of(), 0, 0.0F, 0L)
			).bounds(x, transportY, 72, 18).build()
		);
		x += 76;

		if (this.isPortable) {
			this.personalModeBtn = this.addRenderableWidget(
				Button.builder(Component.empty(), btn ->
					sendCommand(SpeakerPayloads.CommandAction.TOGGLE_PERSONAL_ONLY, List.of(), 0, 0.0F, 0L)
				).bounds(x, transportY, 84, 18).build()
			);
			x += 88;
		} else {
			this.personalModeBtn = null;
		}

		int clearW = Math.max(46, (left + innerW) - x);
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.clear"), btn ->
				sendCommand(SpeakerPayloads.CommandAction.CLEAR_QUEUE, List.of(), 0, 0.0F, 0L)
			).bounds(left + innerW - clearW, transportY, clearW, 18).build()
		);

		// Volume & Hearing Range sliders (y = panelY + 137)
		int sliderY = this.panelY + 137;
		int sliderW = (innerW - 6) / 2;
		this.volumeSlider = this.addRenderableWidget(new VolumeSlider(left, sliderY, sliderW, 18, this.state.volume()));
		this.rangeSlider = this.addRenderableWidget(new RangeSlider(left + sliderW + 6, sliderY, sliderW, 18, this.state.rangeBlocks()));

		// Queue area geometry
		this.queueX = left;
		this.queueY = this.panelY + 168;
		this.queueW = innerW;
		this.queueH = QUEUE_ROW_H * VISIBLE_ROWS;

		refreshControlLabels();
		this.setInitialFocus(this.urlInput);
	}

	private void refreshControlLabels() {
		if (this.playPauseBtn != null) {
			this.playPauseBtn.setMessage(Component.translatable(
				this.state.playing() ? "gui.cloudspeaker.pause" : "gui.cloudspeaker.play"
			));
		}
		if (this.loopBtn != null) {
			this.loopBtn.setMessage(Component.translatable(this.state.loopMode().translationKey()));
		}
		if (this.personalModeBtn != null) {
			this.personalModeBtn.setMessage(Component.translatable(
				this.state.personalOnly() ? "gui.cloudspeaker.mode.personal" : "gui.cloudspeaker.mode.public"
			));
		}
		if (this.playNowBtn != null) {
			this.playNowBtn.active = !this.resolving;
		}
		if (this.addQueueBtn != null) {
			this.addQueueBtn.active = !this.resolving;
		}
	}

	private void resolveAndSubmit(boolean append) {
		if (this.resolving || this.urlInput == null) {
			return;
		}
		String raw = this.urlInput.getValue().trim();
		if (raw.isEmpty()) {
			setFeedback("请先粘贴网易云音乐链接（支持单曲/歌单/专辑/短链）或 MP3/OGG 直链", 0xFFFBBF24);
			return;
		}

		this.resolving = true;
		refreshControlLabels();
		setFeedback("⏳ 正在解析链接，请稍候...", 0xFF7DD3FC);

		SpeakerConfig cfg = SpeakerConfig.copyForTesting();
		CompletableFuture.supplyAsync(() -> NetEaseApiClient.resolveInput(raw, cfg))
			.thenAccept(result -> this.minecraft.execute(() -> {
				this.resolving = false;
				refreshControlLabels();
				if (result.success() && !result.tracks().isEmpty()) {
					SpeakerPayloads.CommandAction action = append
						? SpeakerPayloads.CommandAction.APPEND_QUEUE
						: SpeakerPayloads.CommandAction.REPLACE_QUEUE;
					sendCommand(action, result.tracks(), 0, 0.0F, 0L);
					this.urlInput.setValue("");
					setFeedback("✔ " + result.message(), 0xFF4ADE80);
				} else {
					setFeedback("✖ " + result.message(), 0xFFF87171);
				}
			}));
	}

	private void sendCommand(
		SpeakerPayloads.CommandAction action,
		List<TrackInfo> tracks,
		int intArg,
		float floatArg,
		long longArg
	) {
		// Optimistic local state update so UI responds instantaneously
		this.state = switch (action) {
			case REPLACE_QUEUE -> this.state.withReplacedQueue(tracks, true);
			case APPEND_QUEUE -> this.state.withAppendedTracks(tracks, true);
			case TOGGLE_PLAY -> this.state.withPlaying(!this.state.playing(), true);
			case NEXT_TRACK -> this.state.withNextTrack(false);
			case PREV_TRACK -> this.state.withPreviousTrack();
			case SELECT_TRACK -> this.state.withTrackSelected(intArg, true);
			case REMOVE_TRACK -> this.state.withTrackRemoved(intArg);
			case CLEAR_QUEUE -> this.state.withReplacedQueue(List.of(), false);
			case SET_VOLUME -> this.state.withVolume(floatArg);
			case SET_RANGE -> this.state.withRange(intArg);
			case CYCLE_LOOP -> this.state.withLoopMode(this.state.loopMode().next());
			case TOGGLE_PERSONAL_ONLY -> this.state.withPersonalOnly(!this.state.personalOnly());
			case TRACK_FINISHED -> this.state;
		};
		clampScroll();
		refreshControlLabels();

		if (ClientPlayNetworking.canSend(SpeakerPayloads.SpeakerCommandPayload.TYPE)) {
			ClientPlayNetworking.send(new SpeakerPayloads.SpeakerCommandPayload(
				this.isPortable,
				this.blockPos,
				this.slotIndex,
				action,
				tracks,
				intArg,
				floatArg,
				longArg
			));
		}
	}

	private void setFeedback(String text, int argb) {
		this.feedbackText = text;
		this.feedbackColor = argb;
	}

	@Override
	public void tick() {
		super.tick();
		this.animTick++;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (this.urlInput != null && this.urlInput.isFocused()
			&& (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER)) {
			resolveAndSubmit(false);
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= this.queueX && mouseX <= this.queueX + this.queueW
			&& mouseY >= this.queueY && mouseY <= this.queueY + this.queueH) {
			if (scrollY < 0) {
				this.scrollOffset++;
			} else if (scrollY > 0) {
				this.scrollOffset--;
			}
			clampScroll();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.isLeftMouse()) {
			double mx = event.x();
			double my = event.y();
			if (mx >= this.queueX && mx <= this.queueX + this.queueW
				&& my >= this.queueY && my <= this.queueY + this.queueH) {
				int row = (int) ((my - this.queueY) / QUEUE_ROW_H);
				int idx = this.scrollOffset + row;
				if (idx >= 0 && idx < this.state.queue().size()) {
					// Right-side 18px zone is the remove "×" button
					if (mx >= this.queueX + this.queueW - 18) {
						sendCommand(SpeakerPayloads.CommandAction.REMOVE_TRACK, List.of(), idx, 0.0F, 0L);
					} else {
						sendCommand(SpeakerPayloads.CommandAction.SELECT_TRACK, List.of(), idx, 0.0F, 0L);
					}
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		super.extractBackground(graphics);
		// Outer drop shadow & sleek dark Hi-Fi chassis
		graphics.fill(this.panelX - 2, this.panelY - 2, this.panelX + PANEL_W + 2, this.panelY + PANEL_H + 2, 0xCC09090D);
		graphics.fillGradient(this.panelX, this.panelY, this.panelX + PANEL_W, this.panelY + PANEL_H, 0xF0171821, 0xF0111219);
		graphics.outline(this.panelX, this.panelY, PANEL_W, PANEL_H, 0xFF333648);
		// Signature NetEase crimson accent bar across top edge
		graphics.fill(this.panelX + 1, this.panelY + 1, this.panelX + PANEL_W - 1, this.panelY + 3, 0xFFE63946);
		// Header separator
		graphics.horizontalLine(this.panelX + 10, this.panelX + PANEL_W - 11, this.panelY + 27, 0xFF282B3A);

		// Now Playing Card (y = panelY + 76 .. panelY + 110)
		int cardX = this.panelX + 12;
		int cardY = this.panelY + 76;
		int cardW = PANEL_W - 24;
		int cardH = 34;
		graphics.fill(cardX, cardY, cardX + cardW, cardY + cardH, 0xCC1E202C);
		graphics.outline(cardX, cardY, cardW, cardH, 0xFF32364A);
		graphics.fill(cardX, cardY, cardX + 3, cardY + cardH, this.state.playing() ? 0xFFE63946 : 0xFF4B5563);

		// Queue container background
		graphics.fill(this.queueX, this.queueY, this.queueX + this.queueW, this.queueY + this.queueH, 0xBB101118);
		graphics.outline(this.queueX, this.queueY, this.queueW, this.queueH, 0xFF292C3D);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		// Title
		graphics.text(this.font, this.title, this.panelX + 12, this.panelY + 12, 0xFFF8FAFC);

		// Now Playing details inside the card
		int cardX = this.panelX + 12;
		int cardY = this.panelY + 76;
		int cardW = PANEL_W - 24;
		Optional<TrackInfo> curOpt = this.state.currentTrack();
		ClientAudioManager audio = ClientAudioManager.getInstance();

		if (curOpt.isPresent()) {
			TrackInfo track = curOpt.get();
			String titleLine = trimToWidth(track.displayLabel(), cardW - 56);
			graphics.text(this.font, titleLine, cardX + 10, cardY + 6, 0xFFFFFFFF);

			// Live status line (audio telemetry or resolver feedback)
			String liveStatus = audio.getStatusText(this.speakerKey);
			boolean audioFailed = audio.isFailed(this.speakerKey);
			String subLine;
			int subColor;
			if (!this.feedbackText.isEmpty() && this.resolving) {
				subLine = this.feedbackText;
				subColor = this.feedbackColor;
			} else if (audioFailed) {
				subLine = "✖ " + liveStatus;
				subColor = 0xFFF87171;
			} else if (this.state.playing()) {
				String timeStr = formatTime((int) audio.getPlayedSeconds(this.speakerKey));
				if (track.durationSeconds() > 0) {
					timeStr += " / " + formatTime(track.durationSeconds());
				}
				subLine = (liveStatus.isEmpty() ? "正在播放" : liveStatus) + "  ·  " + timeStr;
				subColor = liveStatus.contains("试听") ? 0xFFFBBF24 : 0xFF4ADE80;
			} else {
				subLine = "已暂停" + (track.durationSeconds() > 0 ? ("  ·  总时长 " + formatTime(track.durationSeconds())) : "");
				subColor = 0xFF94A3B8;
			}
			graphics.text(this.font, trimToWidth(subLine, cardW - 54), cardX + 10, cardY + 19, subColor);

			// Animated crimson equalizer bars on right side of Now Playing card
			int eqBaseX = cardX + cardW - 36;
			int eqBottomY = cardY + 27;
			for (int b = 0; b < 5; b++) {
				int barH = this.state.playing() && !audioFailed
					? 4 + (int) ((Math.sin(this.animTick * 0.35 + b * 1.15) * 0.5 + 0.5) * 14.0)
					: 3;
				int bx = eqBaseX + b * 6;
				int col = (b == 2) ? 0xFFFFB703 : 0xFFE63946;
				graphics.fill(bx, eqBottomY - barH, bx + 4, eqBottomY, this.state.playing() ? col : 0xFF475569);
			}
		} else {
			String emptyLine = this.feedbackText.isEmpty()
				? "暂无播放曲目 — 在上方粘贴网易云歌曲/歌单链接开始播放"
				: this.feedbackText;
			int col = this.feedbackText.isEmpty() ? 0xFF94A3B8 : this.feedbackColor;
			graphics.text(this.font, trimToWidth(emptyLine, cardW - 18), cardX + 10, cardY + 13, col);
		}

		// Queue header + feedback notice
		int qHeaderY = this.panelY + 158;
		String queueTitle = "播放队列 (" + this.state.queue().size() + "/" + SpeakerState.MAX_QUEUE_SIZE + ")";
		graphics.text(this.font, queueTitle, this.queueX, qHeaderY, 0xFFCBD5E1);
		if (!this.feedbackText.isEmpty() && curOpt.isPresent()) {
			String shortFb = trimToWidth(this.feedbackText, this.queueW - 115);
			int fbW = this.font.width(shortFb);
			graphics.text(this.font, shortFb, this.queueX + this.queueW - fbW, qHeaderY, this.feedbackColor);
		}

		// Queue rows
		List<TrackInfo> queue = this.state.queue();
		int mouseX = graphics.mouseX();
		int mouseY = graphics.mouseY();
		if (queue.isEmpty()) {
			graphics.centeredText(
				this.font,
				Component.translatable("gui.cloudspeaker.queue_empty"),
				this.queueX + this.queueW / 2,
				this.queueY + this.queueH / 2 - 4,
				0xFF64748B
			);
		} else {
			for (int row = 0; row < VISIBLE_ROWS; row++) {
				int idx = this.scrollOffset + row;
				if (idx >= queue.size()) {
					break;
				}
				int ry = this.queueY + row * QUEUE_ROW_H;
				boolean isCurrent = idx == this.state.currentIndex();
				boolean hovered = mouseX >= this.queueX && mouseX <= this.queueX + this.queueW
					&& mouseY >= ry && mouseY < ry + QUEUE_ROW_H;

				int rowBg = isCurrent ? 0x993B1620 : (hovered ? 0x66292E42 : ((row % 2 == 0) ? 0x33191B26 : 0x00000000));
				if (rowBg != 0) {
					graphics.fill(this.queueX + 1, ry + 1, this.queueX + this.queueW - 1, ry + QUEUE_ROW_H, rowBg);
				}
				if (isCurrent) {
					graphics.fill(this.queueX + 1, ry + 1, this.queueX + 3, ry + QUEUE_ROW_H, 0xFFE63946);
				}

				TrackInfo item = queue.get(idx);
				String prefix = (isCurrent && this.state.playing()) ? "▶ " : ((idx + 1) + ". ");
				String durationStr = item.durationSeconds() > 0 ? formatTime(item.durationSeconds()) : "";
				int durW = durationStr.isEmpty() ? 0 : this.font.width(durationStr) + 8;
				String label = trimToWidth(prefix + item.displayLabel(), this.queueW - 30 - durW);
				graphics.text(this.font, label, this.queueX + 7, ry + 5, isCurrent ? 0xFFFFFFFF : 0xFFCBD5E1);

				if (!durationStr.isEmpty()) {
					graphics.text(this.font, durationStr, this.queueX + this.queueW - 22 - durW + 6, ry + 5, 0xFF94A3B8);
				}

				boolean delHover = hovered && mouseX >= this.queueX + this.queueW - 18;
				graphics.text(this.font, "×", this.queueX + this.queueW - 12, ry + 5, delHover ? 0xFFF87171 : 0xFF64748B);
			}

			// Minimal scrollbar indicator when queue exceeds visible rows
			if (queue.size() > VISIBLE_ROWS) {
				int maxScroll = queue.size() - VISIBLE_ROWS;
				int thumbH = Math.max(12, (int) ((VISIBLE_ROWS / (double) queue.size()) * (this.queueH - 4)));
				int thumbY = this.queueY + 2 + (int) ((this.scrollOffset / (double) maxScroll) * (this.queueH - 4 - thumbH));
				graphics.fill(this.queueX + this.queueW - 3, thumbY, this.queueX + this.queueW - 1, thumbY + thumbH, 0xAAE63946);
			}
		}

		super.extractRenderState(graphics);
	}

	private void clampScroll() {
		int maxScroll = Math.max(0, this.state.queue().size() - VISIBLE_ROWS);
		this.scrollOffset = Math.max(0, Math.min(maxScroll, this.scrollOffset));
	}

	private String trimToWidth(String text, int maxPixels) {
		if (text == null || maxPixels <= 8) {
			return "";
		}
		if (this.font.width(text) <= maxPixels) {
			return text;
		}
		String ellipsis = "...";
		int target = maxPixels - this.font.width(ellipsis);
		if (target <= 0) {
			return ellipsis;
		}
		return this.font.plainSubstrByWidth(text, target) + ellipsis;
	}

	private static String formatTime(int totalSeconds) {
		int s = Math.max(0, totalSeconds);
		int mins = s / 60;
		int secs = s % 60;
		return String.format("%02d:%02d", mins, secs);
	}

	private final class VolumeSlider extends AbstractSliderButton {
		VolumeSlider(int x, int y, int width, int height, float initialVolume) {
			super(x, y, width, height, Component.empty(), Math.max(0.0D, Math.min(1.0D, initialVolume / 1.5D)));
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			int pct = (int) Math.round(this.value * 150.0D);
			this.setMessage(Component.translatable("gui.cloudspeaker.volume", pct));
		}

		@Override
		protected void applyValue() {
			float vol = (float) (this.value * 1.5D);
			sendCommand(SpeakerPayloads.CommandAction.SET_VOLUME, List.of(), 0, vol, 0L);
		}
	}

	private final class RangeSlider extends AbstractSliderButton {
		RangeSlider(int x, int y, int width, int height, int initialRange) {
			super(
				x, y, width, height, Component.empty(),
				(initialRange - SpeakerState.MIN_RANGE) / (double) (SpeakerState.MAX_RANGE - SpeakerState.MIN_RANGE)
			);
			updateMessage();
		}

		private int currentRange() {
			return SpeakerState.MIN_RANGE + (int) Math.round(this.value * (SpeakerState.MAX_RANGE - SpeakerState.MIN_RANGE));
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.translatable("gui.cloudspeaker.range", currentRange()));
		}

		@Override
		protected void applyValue() {
			sendCommand(SpeakerPayloads.CommandAction.SET_RANGE, List.of(), currentRange(), 0.0F, 0L);
		}
	}
}
