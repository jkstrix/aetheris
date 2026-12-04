package com.comedymonkey.aetheris.integration;

import java.util.List;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.core.EngineReport;
import com.comedymonkey.aetheris.diag.WholeFrame;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;

/**
 * The engine's overlay, as text in the top-left corner: a two-line summary, or the full report of state, timings and
 * memory. Hidden while the game's own debug screen (F3) is open, which uses the same corner.
 * <p>
 * Text is expensive to draw in this game: the full report, a couple of thousand characters, costs about a millisecond
 * every frame, which at high frame rates is more than the engine's rendering. So the summary is what the key shows
 * first, and frame rates should be read from it, not from the full report.
 */
public final class DebugOverlay implements LayeredDraw.Layer {
	/** The text is rebuilt this often; the numbers are smoothed, and building text every frame would be waste. */
	private static final long REFRESH_NANOS = 250_000_000L;
	private static final int BACKGROUND = 0x90000000, TEXT = 0xFFE0E0E0;

	private final EngineController controller;
	private List<String> lines = List.of();
	private int[] widths = new int[0];
	private long refreshed;
	/** Whether to show everything, or only the summary. Not remembered between runs: the summary is what to play with. */
	private static boolean full;

	/**
	 * Steps the overlay through its three states: hidden, the summary, the full report.
	 *
	 * @return a word for the state it is now in
	 */
	static String cycle() {
		if (!AetherisConfig.SHOW_OVERLAY.get()) {
			AetherisConfig.SHOW_OVERLAY.set(true);
			full = false;
			return "summary";
		}
		if (!full) {
			full = true;
			return "full report";
		}
		full = false;
		AetherisConfig.SHOW_OVERLAY.set(false);
		return "hidden";
	}

	/** 0: hidden, 1: the summary, 2: the full report. */
	public static int mode() {
		return !AetherisConfig.showOverlay() ? 0 : full ? 2 : 1;
	}

	public static void setMode(int mode) {
		AetherisConfig.SHOW_OVERLAY.set(mode != 0);
		full = mode == 2;
	}

	public DebugOverlay(EngineController controller) {
		this.controller = controller;
	}

	// the game marks its batching call as deprecated, but offers nothing else that batches in this version
	@SuppressWarnings("deprecation")
	@Override
	public void render(GuiGraphics graphics, DeltaTracker delta) {
		Minecraft mc = Minecraft.getInstance();
		if (!AetherisConfig.showOverlay() || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen())
			return;
		// (what showing it costs, as a part of the whole frame: the full report costs about a millisecond)
		WholeFrame.enter(WholeFrame.OVERLAY);
		try {
			draw(graphics, mc);
		} finally {
			WholeFrame.leave(WholeFrame.OVERLAY);
		}
	}

	@SuppressWarnings("deprecation")
	private void draw(GuiGraphics graphics, Minecraft mc) {
		long now = System.nanoTime();
		if (now - refreshed > REFRESH_NANOS) {
			refreshed = now;
			boolean enabled = AetherisConfig.settings().enabled();
			if (full) {
				lines = new java.util.ArrayList<>(EngineReport.lines(controller, enabled));
				lines.add(AetherisClient.segments().line());
				// (only when presenting through Vulkan is switched on: otherwise the report is as it always was)
				if (AetherisConfig.PRESENT_THROUGH_VULKAN.get())
					lines.add(VulkanPresenting.describe());
				// (likewise only when frame generation is switched on)
				if (AetherisConfig.FRAME_GENERATION.get())
					lines.add(FrameGenerating.describe());
				// (and motion blur, only when it is switched on)
				if (AetherisConfig.MOTION_BLUR.get())
					lines.add(MotionBlurring.describe(controller.engine()));
				// (and the portal crossing, only while one is drawn: it is on by default and otherwise has nothing to say)
				if (PortalCrossing.underWay())
					lines.add(PortalCrossing.describe(controller.engine()));
				// (and automatic exposure only when it is switched on)
				if (AetherisConfig.AUTO_EXPOSURE.get())
					lines.add(AutoExposure.describe());
				lines.add("(this full report costs about a millisecond a frame to draw)");
			} else {
				lines = EngineReport.brief(controller, enabled);
			}
			// measured when the text changes, not every frame
			widths = new int[lines.size()];
			for (int i = 0; i < widths.length; i++)
				widths[i] = mc.font.width(lines.get(i));
		}
		Font font = mc.font;
		// Drawn as two batches, all the backgrounds and then all the text. Left to itself the game sends each rectangle
		// and each line to the GPU separately, and a couple of dozen lines of that cost more than drawing the terrain.
		graphics.drawManaged(() -> {
			int y = 2;
			for (int i = 0; i < lines.size(); i++) {
				graphics.fill(1, y - 1, 3 + widths[i], y + font.lineHeight - 1, BACKGROUND);
				y += font.lineHeight;
			}
		});
		graphics.drawManaged(() -> {
			int y = 2;
			for (String line : lines) {
				graphics.drawString(font, line, 2, y, TEXT, false);
				y += font.lineHeight;
			}
		});
	}
}
