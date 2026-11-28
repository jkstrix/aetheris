package com.comedymonkey.worldrender.integration;

import java.util.List;

import com.comedymonkey.worldrender.core.EngineController;
import com.comedymonkey.worldrender.diag.EngineReport;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;

/**
 * The engine's overlay: its state, frame timings and memory use as text in the top-left corner. Hidden while the
 * game's own debug screen (F3) is open, which uses the same corner.
 */
public final class DebugOverlay implements LayeredDraw.Layer {
	/** The text is rebuilt this often; the numbers are smoothed, and building text every frame would be waste. */
	private static final long REFRESH_NANOS = 250_000_000L;
	private static final int BACKGROUND = 0x90000000, TEXT = 0xFFE0E0E0;

	private final EngineController controller;
	private List<String> lines = List.of();
	private long refreshed;

	public DebugOverlay(EngineController controller) {
		this.controller = controller;
	}

	@Override
	public void render(GuiGraphics graphics, DeltaTracker delta) {
		Minecraft mc = Minecraft.getInstance();
		if (!WorldRenderConfig.showOverlay() || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen())
			return;
		long now = System.nanoTime();
		if (now - refreshed > REFRESH_NANOS) {
			refreshed = now;
			lines = EngineReport.lines(controller, WorldRenderConfig.settings().enabled());
		}
		Font font = mc.font;
		int y = 2;
		for (String line : lines) {
			graphics.fill(1, y - 1, 3 + font.width(line), y + font.lineHeight - 1, BACKGROUND);
			graphics.drawString(font, line, 2, y, TEXT, false);
			y += font.lineHeight;
		}
	}
}
