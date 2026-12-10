package com.comedymonkey.aetheris.integration;

import java.util.List;

import java.util.Locale;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.core.EngineReport;
import com.comedymonkey.aetheris.diag.FrameTimeGraph;
import com.comedymonkey.aetheris.diag.WholeFrame;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;

/**
 * The engine's overlay, in the top-left corner: the frame time graph, or the full report of state, timings and memory as
 * text. Hidden while the game's own debug screen (F3) is open, which uses the same corner.
 * <p>
 * The frame time graph (the owner, 2026-12-04: "has to look good but add practically 0 overhead"): the time between the
 * last {@link FrameTimeGraph#SAMPLES} frames that reached the screen, a bar each, coloured from green (the 200 frames a
 * second the engine is built for, or faster) through yellow to red (slower than 60), with a line at each of those, and
 * over it the frame rate, the median and 99th percentile frame time, and how many of the frames were generated. With
 * frame generation in effect every frame shown counts, generated ones too. The bars are drawn in
 * the screen's own pixels, crisp at any GUI scale, all in one batch with the panel; the one line of text is made four times
 * a second. Text is what is expensive to draw in this game: the full report, a couple of thousand characters, costs about
 * a millisecond every frame, which at high frame rates is more than the engine's rendering, so frame rates are to be
 * read from the graph, not from the full report.
 */
public final class DebugOverlay implements LayeredDraw.Layer {
	/** The text is rebuilt this often; the numbers are smoothed, and building text every frame would be waste. */
	private static final long REFRESH_NANOS = 250_000_000L;
	private static final int BACKGROUND = 0x90000000, TEXT = 0xFFE0E0E0;
	// The graph: its panel and the area behind the bars, the lines at 200 and 60 frames a second, its quieter text, and
	// the frame time at its top (a slower frame's bar is drawn to the top)
	private static final int PANEL = 0xB80C0D12, PLOT = 0x50000000, LINE_200 = 0x60FFFFFF, LINE_60 = 0x80F87171, QUIET = 0xFF9AA0AA;
	private static final double TOP_MS = 20, FAST_MS = 5, SLOW_MS = 1000 / 60.0;
	/** Its height, and its width at the least (as wide as its line of text otherwise), in the GUI's units. */
	private static final int PLOT_HEIGHT = 40, PLOT_WIDTH = 160;

	private final EngineController controller;
	private List<String> lines = List.of();
	private int[] widths = new int[0];
	private long refreshed;
	// the graph's frames and its scratch, kept from frame to frame; its line of text, the frame rate's part in its colour
	private final int[] frames = new int[FrameTimeGraph.SAMPLES], sorted = new int[FrameTimeGraph.SAMPLES];
	private String rate = "", rest = "";
	private int rateColour = TEXT, rateWidth, restWidth, labelWidth;
	/** Whether to show everything, or only the summary. Not remembered between runs: the summary is what to play with. */
	private static boolean full;

	/**
	 * Steps the overlay through its three states: hidden, the frame time graph, the full report.
	 *
	 * @return a word for the state it is now in
	 */
	static String cycle() {
		if (!AetherisConfig.SHOW_OVERLAY.get()) {
			AetherisConfig.SHOW_OVERLAY.set(true);
			full = false;
			return "frame time graph";
		}
		if (!full) {
			full = true;
			return "full report";
		}
		full = false;
		AetherisConfig.SHOW_OVERLAY.set(false);
		return "hidden";
	}

	/** 0: hidden, 1: the frame time graph, 2: the full report. */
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
		if (!full) {
			graph(graphics, mc, now);
			return;
		}
		if (now - refreshed > REFRESH_NANOS) {
			refreshed = now;
			boolean enabled = AetherisConfig.settings().enabled();
			{
				lines = new java.util.ArrayList<>(EngineReport.lines(controller, enabled));
				lines.add(AetherisClient.segments().line());
				// (only when presenting through Vulkan is switched on: otherwise the report is as it always was)
				if (AetherisConfig.vulkan() && AetherisConfig.PRESENT_THROUGH_VULKAN.get())
					lines.add(VulkanPresenting.describe());
				// (likewise only when frame generation is switched on)
				if (AetherisConfig.vulkan() && AetherisConfig.FRAME_GENERATION.get())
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

	/** The frame time graph (see the class comment). */
	@SuppressWarnings("deprecation")
	private void graph(GuiGraphics graphics, Minecraft mc, long now) {
		FrameTimeGraph.SHOWN.frame(now);
		int held = FrameTimeGraph.SHOWN.copy(frames);
		Font font = mc.font;
		if (now - refreshed > REFRESH_NANOS) {
			refreshed = now;
			double[] summary = FrameTimeGraph.summary(frames, held, sorted);
			rate = String.format(Locale.ROOT, "%.0f fps", summary[0]);
			rest = String.format(Locale.ROOT, "   %.2f ms   99%%  %.2f ms", summary[2], summary[3])
				+ (summary[1] >= 1 ? String.format(Locale.ROOT, "   %.0f generated", summary[1]) : "");
			rateColour = 0xFF000000 | colour(summary[2]);
			rateWidth = font.width(rate);
			restWidth = font.width(rest);
			labelWidth = font.width("200");
		}
		// laid out in the GUI's units, the graph as wide as the line of text over it; the bars in the screen's pixels
		double scale = mc.getWindow().getGuiScale();
		int left = 2, top = 2, pad = 5, textY = top + pad, plotTop = textY + font.lineHeight + 4;
		int plotWidth = Math.max(PLOT_WIDTH, rateWidth + restWidth - labelWidth - 4);
		int plotPixels = (int) Math.round(plotWidth * scale), heightPixels = (int) Math.round(PLOT_HEIGHT * scale);
		int width = Math.max(rateWidth + restWidth, plotWidth + 4 + labelWidth) + 2 * pad;
		int height = plotTop - top + PLOT_HEIGHT + pad;
		int plotLeft = left + pad;
		graphics.drawManaged(() -> {
			graphics.fill(left, top, left + width, top + height, PANEL);
			graphics.fill(plotLeft, plotTop, plotLeft + plotWidth, plotTop + PLOT_HEIGHT, PLOT);
			// the bars, and the lines over them, in the screen's pixels
			var pose = graphics.pose();
			pose.pushPose();
			pose.scale((float) (1 / scale), (float) (1 / scale), 1);
			int x0 = (int) Math.round(plotLeft * scale), bottom = (int) Math.round((plotTop + PLOT_HEIGHT) * scale);
			// (spread evenly over the graph's width, the newest at the right; each bar from where it starts to where the next does)
			int first = FrameTimeGraph.SAMPLES - held;
			for (int i = 0; i < held; i++) {
				double ms = Math.abs(frames[i]) / 1000.0;
				int bar = Math.max(1, (int) Math.round(Math.min(ms / TOP_MS, 1) * heightPixels));
				int x = x0 + (first + i) * plotPixels / FrameTimeGraph.SAMPLES, next = x0 + (first + i + 1) * plotPixels / FrameTimeGraph.SAMPLES;
				graphics.fill(x, bottom - bar, Math.max(next, x + 1), bottom, 0xE8000000 | colour(ms));
			}
			int at200 = bottom - (int) Math.round(FAST_MS / TOP_MS * heightPixels), at60 = bottom - (int) Math.round(SLOW_MS / TOP_MS * heightPixels);
			int line = Math.max(1, (int) Math.round(scale / 2));
			graphics.fill(x0, at200, x0 + plotPixels, at200 + line, LINE_200);
			graphics.fill(x0, at60, x0 + plotPixels, at60 + line, LINE_60);
			pose.popPose();
			// the lines' names, and the line of text
			int labelX = plotLeft + plotWidth + 4;
			graphics.drawString(font, "200", labelX, (int) Math.round(at200 / scale) - font.lineHeight / 2, QUIET, false);
			graphics.drawString(font, "60", labelX, (int) Math.round(at60 / scale) - font.lineHeight / 2, QUIET, false);
			graphics.drawString(font, rate, left + pad, textY, rateColour, false);
			graphics.drawString(font, rest, left + pad + rateWidth, textY, QUIET, false);
		});
	}

	/** A frame time's colour (no alpha): green at 5 ms or less, through yellow at 10 and orange to red at 16.7 or more. */
	static int colour(double ms) {
		if (ms <= FAST_MS)
			return 0x4ADE80;
		if (ms <= 10)
			return mix(0x4ADE80, 0xFACC15, (ms - FAST_MS) / (10 - FAST_MS));
		if (ms <= SLOW_MS)
			return mix(0xFACC15, 0xFB923C, (ms - 10) / (SLOW_MS - 10));
		return 0xF87171;
	}

	private static int mix(int a, int b, double t) {
		int r = (int) Math.round((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t);
		int g = (int) Math.round((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t);
		int bl = (int) Math.round((a & 255) + ((b & 255) - (a & 255)) * t);
		return r << 16 | g << 8 | bl;
	}
}
