package com.comedymonkey.aetheris.integration.hud;

import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.util.Mth;

/**
 * The toasts at the top right as a stack of cards ({@link Cards}), in place of the game's slots
 * (mixin.ToastComponentMixin). The game keeps its queue, and toasts are taken from it as there is room; each slides in and
 * out as the game's do, with the game's sounds, and the cards under one that leaves glide up into its place. While a
 * ribbon shows ({@link Ribbons}) the stack moves down under it.
 * <p>
 * The game finds a toast showing by its kind and token to update it (new recipes added to the card showing, a system
 * message replaced): those showing here are found too ({@link #find}). Switched off, or should this part fail, the
 * toasts showing go back to the front of the game's queue and the game shows them.
 */
public final class Toasts {
	static final int MARGIN = 8, GAP = 4;
	/** As the game's: a toast takes this long to slide in or out. */
	static final long SLIDE_MILLIS = 600;
	private static final List<Shown> SHOWN = new ArrayList<>();
	private static long lastMillis;

	/** A toast showing, as the game's ToastInstance keeps one, and where its card is. */
	private static final class Shown {
		final Toast toast;
		long animationTime = -1, visibleTime = -1;
		Toast.Visibility visibility = Toast.Visibility.SHOW;
		float y = -1;

		Shown(Toast toast) {
			this.toast = toast;
		}

		float visible(long millis) {
			float share = Mth.clamp((float) (millis - animationTime) / SLIDE_MILLIS, 0, 1);
			share *= share;
			return visibility == Toast.Visibility.HIDE ? 1 - share : share;
		}
	}

	private Toasts() {}

	/**
	 * Draws the ribbons and the stack in place of the game's toasts; false when the game should draw its toasts (the stack
	 * is switched off or has failed).
	 */
	public static boolean render(ToastComponent component, GuiGraphics graphics, Deque<Toast> queued) {
		boolean stack = Hud.on(Hud.Part.TOASTS), ribbons = Hud.on(Hud.Part.RIBBONS);
		if (!stack)
			giveBack(queued);
		if (!ribbons)
			Ribbons.giveBack(queued);
		if (!stack && !ribbons)
			return false;
		// (as the game: nothing while the HUD is hidden, and nothing moves on)
		if (Minecraft.getInstance().options.hideGui)
			return stack;
		int ribbonBottom = 0;
		if (ribbons)
			try {
				ribbonBottom = Ribbons.render(graphics);
			} catch (RuntimeException | LinkageError e) {
				Hud.fail(Hud.Part.RIBBONS, e);
				Ribbons.giveBack(queued);
			}
		if (!stack)
			return false;
		try {
			stack(component, graphics, queued, ribbonBottom);
			return true;
		} catch (RuntimeException | LinkageError e) {
			Hud.fail(Hud.Part.TOASTS, e);
			giveBack(queued);
			return false;
		}
	}

	private static void stack(ToastComponent component, GuiGraphics graphics, Deque<Toast> queued, int ribbonBottom) {
		Minecraft minecraft = Minecraft.getInstance();
		Font font = minecraft.font;
		long now = Util.getMillis();
		long step = lastMillis == 0 ? 0 : Math.min(100, now - lastMillis);
		lastMillis = now;
		int width = graphics.guiWidth(), room = width - 2 * MARGIN;
		int top = ribbonBottom > 0 ? Math.max(MARGIN, ribbonBottom + GAP) : MARGIN;
		// toasts from the game's queue while there is room: down to three fifths of the screen, and always one
		int limit = Math.max(top + 64, graphics.guiHeight() * 3 / 5), used = top;
		for (Shown shown : SHOWN)
			used += Cards.size(shown.toast, font, room)[1] + GAP;
		while (!queued.isEmpty()) {
			int height = Cards.size(queued.peekFirst(), font, room)[1];
			if (!SHOWN.isEmpty() && used + height > limit)
				break;
			SHOWN.add(new Shown(queued.pollFirst()));
			used += height + GAP;
		}
		int y = top;
		for (Iterator<Shown> each = SHOWN.iterator(); each.hasNext();) {
			Shown shown = each.next();
			int[] size = Cards.size(shown.toast, font, room);
			// a card glides to its place, as those above it come and go
			shown.y = shown.y < 0 ? y : shown.y + (y - shown.y) * Math.min(1, step / 90f);
			if (shown.animationTime == -1) {
				shown.animationTime = now;
				shown.visibility.playSound(minecraft.getSoundManager());
			}
			if (shown.visibility == Toast.Visibility.SHOW && now - shown.animationTime <= SLIDE_MILLIS)
				shown.visibleTime = now;
			float left = width - (size[0] + MARGIN) * shown.visible(now);
			int cardTop = Math.round(shown.y);
			graphics.pose().pushPose();
			graphics.pose().translate(left, cardTop, 800);
			Toast.Visibility said = Cards.render(graphics, component, shown.toast, now - shown.visibleTime, size[0], size[1], Math.round(left), cardTop);
			graphics.pose().popPose();
			if (said != shown.visibility) {
				shown.animationTime = now - (long) ((1 - shown.visible(now)) * SLIDE_MILLIS);
				shown.visibility = said;
				shown.visibility.playSound(minecraft.getSoundManager());
			}
			if (shown.visibility == Toast.Visibility.HIDE && now - shown.animationTime > SLIDE_MILLIS)
				each.remove();
			else
				y += size[1] + GAP;
		}
	}

	/** A toast showing here of that kind with that token, as the game's getToast finds one; null when none. */
	@SuppressWarnings("unchecked")
	public static <T extends Toast> T find(Class<? extends T> type, Object token) {
		for (Shown shown : SHOWN)
			if (type.isAssignableFrom(shown.toast.getClass()) && shown.toast.getToken().equals(token))
				return (T) shown.toast;
		return null;
	}

	/** As the game clears its toasts (on leaving a world): those here and the ribbons too. */
	public static void clear() {
		SHOWN.clear();
		Ribbons.clear();
	}

	/** The toasts showing back to the front of the game's queue, in their order, for the game to show. */
	static void giveBack(Deque<Toast> queued) {
		for (int i = SHOWN.size() - 1; i >= 0; i--)
			queued.addFirst(SHOWN.get(i).toast);
		SHOWN.clear();
	}
}
