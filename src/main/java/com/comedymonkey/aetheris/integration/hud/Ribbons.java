package com.comedymonkey.aetheris.integration.hud;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.mixin.AdvancementToastAccessor;
import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

import net.minecraft.Util;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.AdvancementToast;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.neoforged.neoforge.client.event.ToastAddEvent;

/**
 * Advancements earned shown as a ribbon across the screen (the owner's choice, "Advancement messages 3 · Ribbon"), one at
 * a time, under the boss bars, in place of the game's advancement toast: taken as the game adds it (NeoForge's
 * ToastAddEvent). Its strength follows the kind, as the Journal's shapes do: a challenge is a full band with amber rules,
 * the Journal's node and its title at twice the size; a goal the same band with its title at the game's size; a task a
 * thin, quiet band of one line. Each says the kind earned and the tab, as the Journal does ("Challenge earned · Nether").
 * <p>
 * The game's sounds are kept: the toast's in and out, and the challenge's fanfare. Its time is the game's toast's, cut
 * short when many wait ({@link RibbonClock}). While the HUD is hidden nothing moves on. Lengths are GUI pixels.
 */
public final class Ribbons {
	static final int PAD = 7, NODE_HALF = 11, NODE_BOX = 29, NODE_GAP = 9, LOUD_TOP = 20, UNDER_BARS = 6, TASK_PAD = 3, TASK_INSET = 60;
	private static final int BAND = 0xDB0D0E11;
	private static final Deque<AdvancementHolder> WAITING = new ArrayDeque<>();
	private static AdvancementHolder showing;
	private static long elapsed, duration, lastMillis;

	private Ribbons() {}

	/** An advancement's toast as the game adds it: taken for a ribbon while the ribbons are Aetheris's. */
	public static void onToastAdd(ToastAddEvent event) {
		// (the toast exists, so its class is loaded and its accessor applied if it ever will be)
		if (!(event.getToast() instanceof AdvancementToast toast) || toast.getClass() != AdvancementToast.class || !Hud.on(Hud.Part.RIBBONS)
			|| !AetherisMixinPlugin.applied("AdvancementToastAccessor"))
			return;
		try {
			AdvancementHolder holder = ((AdvancementToastAccessor) toast).aetheris$advancement();
			if (holder.value().display().isEmpty())
				return;
			WAITING.add(holder);
			event.setCanceled(true);
		} catch (RuntimeException | LinkageError e) {
			Hud.fail(Hud.Part.RIBBONS, e);
		}
	}

	/** Draws the ribbon showing, if any; where its band ends (0 for none), for the toasts to go under. */
	static int render(GuiGraphics graphics) {
		Minecraft minecraft = Minecraft.getInstance();
		long now = Util.getMillis();
		long step = lastMillis == 0 ? 0 : Math.max(0, Math.min(100, now - lastMillis));
		lastMillis = now;
		double multiplier = minecraft.options.notificationDisplayTime().get();
		if (showing == null) {
			if (WAITING.isEmpty())
				return 0;
			showing = WAITING.poll();
			elapsed = 0;
			duration = RibbonClock.duration(multiplier, WAITING.size());
			play(SoundEvents.UI_TOAST_IN);
			if (type(showing) == AdvancementType.CHALLENGE)
				play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE);
		} else {
			elapsed += step;
			duration = RibbonClock.shortened(duration, elapsed, WAITING.size(), multiplier);
		}
		if (elapsed >= duration) {
			play(SoundEvents.UI_TOAST_OUT);
			showing = null;
			return 0;
		}
		float alpha = RibbonClock.alpha(elapsed, duration);
		Optional<DisplayInfo> display = showing.value().display();
		if (display.isEmpty()) {
			showing = null;
			return 0;
		}
		int top = BossBars.bottom() > 0 ? BossBars.bottom() + UNDER_BARS : LOUD_TOP;
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 800);
		int bottom = display.get().getType() == AdvancementType.TASK ? task(graphics, minecraft.font, display.get(), top, alpha)
			: loud(graphics, minecraft.font, display.get(), top, alpha);
		graphics.pose().popPose();
		return bottom;
	}

	private static int loud(GuiGraphics graphics, Font font, DisplayInfo display, int top, float alpha) {
		int width = graphics.guiWidth();
		boolean challenge = display.getType() == AdvancementType.CHALLENGE;
		Component kind = Component.translatable(challenge ? "aetheris.hud.earned.challenge" : "aetheris.hud.earned.goal");
		Component tab = tabName(showing);
		Component heading = tab == null ? kind : Component.empty().append(kind).append(" · ").append(tab);
		int textRoom = width - 40 - NODE_BOX - NODE_GAP;
		boolean big = challenge && font.width(display.getTitle()) * 2 <= textRoom;
		int titleWidth = font.width(display.getTitle()) * (big ? 2 : 1);
		int inner = big ? 39 : 29;
		int height = 1 + PAD + inner + PAD + 1;
		int textWidth = Math.min(textRoom, Math.max(Math.max(font.width(heading), titleWidth), font.width(display.getDescription())));
		int left = (width - NODE_BOX - NODE_GAP - textWidth) / 2;
		graphics.fill(0, top, width, top + height, fade(BAND, alpha));
		graphics.fill(0, top, width, top + 1, fade(ACCENT, alpha));
		graphics.fill(0, top + height - 1, width, top + height, fade(ACCENT, alpha));
		int centreX = left + NODE_BOX / 2, centreY = top + height / 2;
		node(graphics, display, centreX, centreY, alpha);
		int x = left + NODE_BOX + NODE_GAP, y = top + 1 + PAD;
		text(graphics, font, MenuDraw.ellipsis(font, heading, textRoom), x, y, ACCENT, alpha);
		if (big) {
			graphics.pose().pushPose();
			graphics.pose().translate(x, y + 10, 0);
			graphics.pose().scale(2, 2, 1);
			text(graphics, font, display.getTitle(), 0, 0, TEXT, alpha);
			graphics.pose().popPose();
			text(graphics, font, MenuDraw.ellipsis(font, display.getDescription(), textRoom), x, y + 30, SUBTLE, alpha);
		} else {
			text(graphics, font, MenuDraw.ellipsis(font, display.getTitle(), textRoom), x, y + 10, TEXT, alpha);
			text(graphics, font, MenuDraw.ellipsis(font, display.getDescription(), textRoom), x, y + 20, SUBTLE, alpha);
		}
		more(graphics, font, width - 10, centreY - 4, alpha);
		return top + height;
	}

	private static int task(GuiGraphics graphics, Font font, DisplayInfo display, int top, float alpha) {
		int width = graphics.guiWidth(), inset = Math.min(TASK_INSET, width / 8);
		int height = 1 + TASK_PAD + 16 + TASK_PAD + 1;
		graphics.fill(inset, top, width - inset, top + height, fade(BAND, alpha));
		graphics.fill(inset, top, width - inset, top + 1, fade(PANEL_EDGE, alpha));
		graphics.fill(inset, top + height - 1, width - inset, top + height, fade(PANEL_EDGE, alpha));
		Component kind = Component.translatable("aetheris.hud.earned.task");
		int room = width - 2 * inset - 2 * PAD - 16 - 12 - font.width(kind);
		Component title = MenuDraw.ellipsis(font, display.getTitle(), Math.max(20, room));
		int group = 16 + 6 + font.width(kind) + 6 + font.width(title);
		int x = (width - group) / 2, textY = top + (height - 8) / 2;
		if (alpha >= 0.5f)
			graphics.renderFakeItem(display.getIcon(), x, top + 1 + TASK_PAD);
		x += 16 + 6;
		text(graphics, font, kind, x, textY, SUBTLE, alpha);
		x += font.width(kind) + 6;
		text(graphics, font, title, x, textY, TEXT, alpha);
		more(graphics, font, width - inset - PAD, textY, alpha);
		return top + height;
	}

	/** The Journal's node for an earned advancement: its kind by its shape, the item in the middle. */
	private static void node(GuiGraphics graphics, DisplayInfo display, int x, int y, float alpha) {
		int edge = fade(ACCENT, alpha), fill = fade(0xFF2A2416, alpha);
		if (display.getType() == AdvancementType.GOAL)
			MenuDraw.octagon(graphics, x, y, NODE_HALF, NODE_HALF / 2, edge, fill);
		else if (display.getType() == AdvancementType.CHALLENGE) {
			MenuDraw.outline(graphics, x - NODE_HALF - 3, y - NODE_HALF - 3, x + NODE_HALF + 4, y + NODE_HALF + 4, edge);
			MenuDraw.box(graphics, x, y, NODE_HALF - 1, edge, fill);
		} else
			MenuDraw.box(graphics, x, y, NODE_HALF, edge, fill);
		if (alpha >= 0.5f)
			graphics.renderFakeItem(display.getIcon(), x - 8, y - 8);
	}

	/** How many wait behind the ribbon showing, at its right end. */
	private static void more(GuiGraphics graphics, Font font, int right, int y, float alpha) {
		if (WAITING.isEmpty())
			return;
		Component more = Component.translatable("aetheris.hud.ribbonMore", WAITING.size());
		text(graphics, font, more, right - font.width(more), y, DIM, alpha);
	}

	private static void text(GuiGraphics graphics, Font font, Component text, int x, int y, int colour, float alpha) {
		int a = Math.round((colour >>> 24) * alpha);
		// (the font takes an alpha under four as fully opaque)
		if (a >= 8)
			graphics.drawString(font, text, x, y, colour & 0xFFFFFF | a << 24, false);
	}

	static int fade(int argb, float alpha) {
		return argb & 0xFFFFFF | Math.round((argb >>> 24) * alpha) << 24;
	}

	private static AdvancementType type(AdvancementHolder holder) {
		return holder.value().display().map(DisplayInfo::getType).orElse(AdvancementType.TASK);
	}

	/** The name of the tab an advancement is in (its root's title), or null when the client does not know it. */
	private static Component tabName(AdvancementHolder holder) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null)
			return null;
		AdvancementNode node = minecraft.player.connection.getAdvancements().getTree().get(holder);
		if (node == null)
			return null;
		return node.root().holder().value().display().map(DisplayInfo::getTitle).orElse(null);
	}

	private static void play(SoundEvent sound) {
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, 1, 1));
	}

	/** As the game clears its toasts: no ribbon showing or waiting. */
	static void clear() {
		WAITING.clear();
		showing = null;
	}

	/** The ribbons showing and waiting back to the game as its own toasts, for when the ribbons are switched off. */
	static void giveBack(Deque<Toast> queued) {
		if (showing != null)
			queued.add(new AdvancementToast(showing));
		for (AdvancementHolder holder : WAITING)
			queued.add(new AdvancementToast(holder));
		clear();
	}
}
