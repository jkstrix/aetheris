package com.comedymonkey.aetheris.integration.hud;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.CustomizeGuiOverlayEvent;

/**
 * The boss bars as one inline row each at the top of the screen (the owner's choice, "Boss bars 3 · Inline"), in place of
 * the game's drawing (mixin.BossHealthOverlayMixin): a stripe in the boss's colour, the name in a dark tag, the bar beside
 * it with its notches and a faint trail of health just lost, and the share at the end. See {@link BossRow}.
 * <p>
 * Other mods keep their say: for each bar NeoForge's CustomizeGuiOverlayEvent.BossEventProgress is posted as the game
 * posts it, its x where the game's bar would start and its y where the game's bar would be drawn in this row, so a mod
 * that cancels it to draw its own bar draws there, and its increment moves the next row down. The rows stop a third of
 * the way down the screen, as the game's do.
 */
public final class BossBars {
	private static final Map<UUID, BossRow.Trail> TRAILS = new HashMap<>();
	/** Where the last row drawn ended, for the ribbons to go under, and the frame it was drawn in. */
	private static int bottom;
	private static long bottomFrame = -10;
	private static long frame;

	private BossBars() {}

	/** Draws the bars; false when the game should draw them after all (this part has failed). */
	public static boolean render(GuiGraphics graphics, Map<UUID, LerpingBossEvent> events) {
		if (!Hud.on(Hud.Part.BOSS_BARS))
			return false;
		frame++;
		try {
			draw(graphics, events);
			return true;
		} catch (RuntimeException | LinkageError e) {
			Hud.fail(Hud.Part.BOSS_BARS, e);
			return false;
		}
	}

	private static void draw(GuiGraphics graphics, Map<UUID, LerpingBossEvent> events) {
		TRAILS.keySet().retainAll(events.keySet());
		if (events.isEmpty())
			return;
		Minecraft minecraft = Minecraft.getInstance();
		Font font = minecraft.font;
		int width = graphics.guiWidth();
		int percentWidth = font.width("100%");
		int widest = 0;
		for (LerpingBossEvent event : events.values())
			widest = Math.max(widest, font.width(event.getName()));
		int tag = BossRow.tagWidth(widest, width, percentWidth);
		int rowWidth = BossRow.fixedWidth(percentWidth) + tag;
		int left = (width - rowWidth) / 2;
		long now = Util.getMillis();
		int y = BossRow.TOP;
		for (LerpingBossEvent event : events.values()) {
			// (the game's bar would start 91 left of the middle, and be drawn 9 below its name)
			CustomizeGuiOverlayEvent.BossEventProgress said = ClientHooks.onCustomizeBossEventProgress(graphics, minecraft.getWindow(), event, width / 2 - 91,
				y + 9, BossRow.HEIGHT + BossRow.GAP);
			if (!said.isCanceled())
				row(graphics, font, event, left, y, tag, percentWidth, now);
			y += said.getIncrement();
			if (y >= graphics.guiHeight() / 3)
				break;
		}
		bottom = y - BossRow.GAP;
		bottomFrame = frame;
	}

	private static void row(GuiGraphics graphics, Font font, LerpingBossEvent event, int left, int top, int tag, int percentWidth, long now) {
		int colour = BossRow.colour(event.getColor());
		int right = left + BossRow.fixedWidth(percentWidth) + tag;
		int bottomEdge = top + BossRow.HEIGHT;
		MenuDraw.panel(graphics, left + 1, top + 1, right - 1, bottomEdge - 1);
		int x = left + 1;
		graphics.fill(x, top + 1, x + BossRow.STRIPE, bottomEdge - 1, colour);
		x += BossRow.STRIPE;
		graphics.fill(x, top + 1, x + tag, bottomEdge - 1, SIDEBAR);
		Component name = MenuDraw.ellipsis(font, event.getName(), tag - 8);
		graphics.drawString(font, name, x + 4, top + 3, TEXT, false);
		x += tag + BossRow.PAD;
		float share = event.getProgress();
		float trail = TRAILS.computeIfAbsent(event.getId(), id -> new BossRow.Trail()).update(share, now);
		int barTop = top + (BossRow.HEIGHT - BossRow.BAR_HEIGHT) / 2;
		int filled = BossRow.filled(share, BossRow.BAR), trailEnd = BossRow.filled(trail, BossRow.BAR);
		graphics.fill(x, barTop, x + BossRow.BAR, barTop + BossRow.BAR_HEIGHT, CONTROL_EDGE);
		if (trailEnd > filled)
			graphics.fill(x + filled, barTop, x + trailEnd, barTop + BossRow.BAR_HEIGHT, colour & 0xFFFFFF | 0x66000000);
		graphics.fill(x, barTop, x + filled, barTop + BossRow.BAR_HEIGHT, colour);
		for (int notch : BossRow.notchPlaces(BossRow.notches(event.getOverlay()), BossRow.BAR))
			graphics.fill(x + notch, barTop, x + notch + 1, barTop + BossRow.BAR_HEIGHT, 0xFF121317);
		x += BossRow.BAR + BossRow.PAD;
		String percent = BossRow.percent(share);
		graphics.drawString(font, percent, x + percentWidth - font.width(percent), top + 3, SUBTLE, false);
	}

	/** Where the boss bars end, or 0 when none were drawn in the last frames: the ribbons go under them. */
	static int bottom() {
		return frame - bottomFrame <= 2 ? bottom : 0;
	}
}
