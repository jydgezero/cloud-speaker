package com.cloudspeaker.client.gui;

import com.cloudspeaker.music.SpeakerConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Local client settings screen for configuring NetEase MUSIC_U Cookie (for personal VIP songs),
 * optional custom NetEase API server URL, preferred MP3 bitrate quality, local gain, and pause behavior.
 * Stored strictly locally in {@code config/cloudspeaker.json} — never transmitted to servers.
 */
public class CloudSpeakerSettingsScreen extends Screen {
	private static final int PANEL_W = 356;
	private static final int PANEL_H = 228;

	private final Screen parent;
	private int panelX;
	private int panelY;

	private EditBox cookieBox;
	private EditBox customApiBox;
	private Button qualityBtn;
	private Button pauseToggleBtn;
	private Button noticeToggleBtn;

	private String selectedQuality;
	private float selectedGain;
	private boolean selectedPause;
	private boolean selectedNotice;

	public CloudSpeakerSettingsScreen(Screen parent) {
		super(Component.translatable("gui.cloudspeaker.settings.title"));
		this.parent = parent;
		SpeakerConfig cfg = SpeakerConfig.get();
		this.selectedQuality = cfg.audioQuality;
		this.selectedGain = cfg.localGainMultiplier;
		this.selectedPause = cfg.pauseWhenGamePaused;
		this.selectedNotice = cfg.showNowPlayingNotice;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		this.panelX = (this.width - PANEL_W) / 2;
		this.panelY = (this.height - PANEL_H) / 2;

		int pad = 14;
		int left = this.panelX + pad;
		int innerW = PANEL_W - pad * 2;
		SpeakerConfig cfg = SpeakerConfig.get();

		// MUSIC_U Cookie field
		int cookieY = this.panelY + 42;
		int pasteW = 42;
		int clearW = 36;
		int fieldW = innerW - pasteW - clearW - 8;

		String curCookie = this.cookieBox != null ? this.cookieBox.getValue() : cfg.neteaseCookie;
		this.cookieBox = new EditBox(this.font, left, cookieY, fieldW, 18, Component.literal("MUSIC_U"));
		this.cookieBox.setMaxLength(4096);
		this.cookieBox.setHint(Component.translatable("gui.cloudspeaker.settings.cookie_hint"));
		this.cookieBox.setValue(curCookie);
		this.addRenderableWidget(this.cookieBox);

		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.paste"), btn -> {
				String clip = this.minecraft.keyboardHandler.getClipboard();
				if (clip != null) {
					this.cookieBox.setValue(clip.trim());
				}
			}).bounds(left + fieldW + 4, cookieY, pasteW, 18).build()
		);
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.clear"), btn -> this.cookieBox.setValue(""))
				.bounds(left + fieldW + pasteW + 8, cookieY, clearW, 18).build()
		);

		// Custom API Base URL field
		int apiY = this.panelY + 80;
		String curApi = this.customApiBox != null ? this.customApiBox.getValue() : cfg.customApiBaseUrl;
		this.customApiBox = new EditBox(this.font, left, apiY, fieldW, 18, Component.literal("Custom API"));
		this.customApiBox.setMaxLength(512);
		this.customApiBox.setHint(Component.translatable("gui.cloudspeaker.settings.api_hint"));
		this.customApiBox.setValue(curApi);
		this.addRenderableWidget(this.customApiBox);

		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.paste"), btn -> {
				String clip = this.minecraft.keyboardHandler.getClipboard();
				if (clip != null) {
					this.customApiBox.setValue(clip.trim());
				}
			}).bounds(left + fieldW + 4, apiY, pasteW, 18).build()
		);
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.clear"), btn -> this.customApiBox.setValue(""))
				.bounds(left + fieldW + pasteW + 8, apiY, clearW, 18).build()
		);

		// Quality & Local Gain row
		int row3Y = this.panelY + 116;
		int halfW = (innerW - 6) / 2;
		this.qualityBtn = this.addRenderableWidget(
			Button.builder(qualityLabel(), btn -> {
				this.selectedQuality = switch (this.selectedQuality) {
					case "standard" -> "higher";
					case "higher" -> "exhigh";
					default -> "standard";
				};
				btn.setMessage(qualityLabel());
			}).bounds(left, row3Y, halfW, 18).build()
		);
		this.addRenderableWidget(new LocalGainSlider(left + halfW + 6, row3Y, halfW, 18, this.selectedGain));

		// Pause-on-ESC & Now-Playing toast row
		int row4Y = this.panelY + 140;
		this.pauseToggleBtn = this.addRenderableWidget(
			Button.builder(pauseLabel(), btn -> {
				this.selectedPause = !this.selectedPause;
				btn.setMessage(pauseLabel());
			}).bounds(left, row4Y, halfW, 18).build()
		);
		this.noticeToggleBtn = this.addRenderableWidget(
			Button.builder(noticeLabel(), btn -> {
				this.selectedNotice = !this.selectedNotice;
				btn.setMessage(noticeLabel());
			}).bounds(left + halfW + 6, row4Y, halfW, 18).build()
		);

		// Save & Back buttons
		int bottomY = this.panelY + PANEL_H - 28;
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.settings.save"), btn -> {
				saveAndReturn();
			}).bounds(left, bottomY, halfW, 20).build()
		);
		this.addRenderableWidget(
			Button.builder(Component.translatable("gui.cloudspeaker.settings.cancel"), btn -> {
				onClose();
			}).bounds(left + halfW + 6, bottomY, halfW, 20).build()
		);
	}

	private Component qualityLabel() {
		String text = switch (this.selectedQuality) {
			case "standard" -> "标准 128k";
			case "higher" -> "较高 192k";
			default -> "极高 320k";
		};
		return Component.translatable("gui.cloudspeaker.settings.quality", text);
	}

	private Component pauseLabel() {
		return Component.translatable(
			this.selectedPause ? "gui.cloudspeaker.settings.pause_on" : "gui.cloudspeaker.settings.pause_off"
		);
	}

	private Component noticeLabel() {
		return Component.translatable(
			this.selectedNotice ? "gui.cloudspeaker.settings.notice_on" : "gui.cloudspeaker.settings.notice_off"
		);
	}

	private void saveAndReturn() {
		SpeakerConfig cfg = SpeakerConfig.get();
		cfg.neteaseCookie = this.cookieBox.getValue().trim();
		cfg.customApiBaseUrl = this.customApiBox.getValue().trim();
		cfg.audioQuality = this.selectedQuality;
		cfg.localGainMultiplier = this.selectedGain;
		cfg.pauseWhenGamePaused = this.selectedPause;
		cfg.showNowPlayingNotice = this.selectedNotice;
		SpeakerConfig.save();
		onClose();
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		super.extractBackground(graphics);
		graphics.fill(this.panelX - 2, this.panelY - 2, this.panelX + PANEL_W + 2, this.panelY + PANEL_H + 2, 0xCC09090D);
		graphics.fillGradient(this.panelX, this.panelY, this.panelX + PANEL_W, this.panelY + PANEL_H, 0xF2171821, 0xF2111219);
		graphics.outline(this.panelX, this.panelY, PANEL_W, PANEL_H, 0xFF333648);
		graphics.fill(this.panelX + 1, this.panelY + 1, this.panelX + PANEL_W - 1, this.panelY + 3, 0xFFE63946);
		graphics.horizontalLine(this.panelX + 10, this.panelX + PANEL_W - 11, this.panelY + 25, 0xFF282B3A);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		int left = this.panelX + 14;
		graphics.text(this.font, this.title, left, this.panelY + 11, 0xFFF8FAFC);

		graphics.text(
			this.font,
			Component.translatable("gui.cloudspeaker.settings.cookie_label"),
			left, this.panelY + 31, 0xFFCBD5E1
		);
		graphics.text(
			this.font,
			Component.translatable("gui.cloudspeaker.settings.api_label"),
			left, this.panelY + 69, 0xFFCBD5E1
		);

		// Privacy & format note
		graphics.text(
			this.font,
			Component.translatable("gui.cloudspeaker.settings.privacy_note"),
			left, this.panelY + 167, 0xFF94A3B8
		);
		graphics.text(
			this.font,
			Component.translatable("gui.cloudspeaker.settings.api_note"),
			left, this.panelY + 179, 0xFF64748B
		);

		super.extractRenderState(graphics);
	}

	private final class LocalGainSlider extends AbstractSliderButton {
		LocalGainSlider(int x, int y, int width, int height, float initialGain) {
			super(x, y, width, height, Component.empty(), Math.max(0.0D, Math.min(1.0D, initialGain / 2.0D)));
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			int pct = (int) Math.round(this.value * 200.0D);
			this.setMessage(Component.translatable("gui.cloudspeaker.settings.local_gain", pct));
		}

		@Override
		protected void applyValue() {
			selectedGain = (float) (this.value * 2.0D);
		}
	}
}
