package com.comedymonkey.aetheris.integration.hud;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.List;
import java.util.Set;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;
import com.comedymonkey.aetheris.mixin.RecipeToastAccessor;
import com.comedymonkey.aetheris.mixin.SystemToastAccessor;
import com.comedymonkey.aetheris.mixin.TutorialToastAccessor;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.RecipeToast;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.client.gui.components.toasts.TutorialToast;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * The toasts as cards (the owner's choice, "Alerts 5 · Tagged card"): a panel with a chip naming the kind first, as the
 * Journal names an advancement's kind, then the title. A tip shows its keys as key caps and its progress; new recipes show
 * the items they make; a notice or a warning its words. Lengths are GUI pixels.
 * <p>
 * The game's own three toasts (tutorial, recipe, system; their exact classes, not a mod's that extends one) are drawn
 * here from what they hold, while each still runs its own render out of sight, so its timing, its updates and what it
 * returns are the game's. Any other toast, a mod's, keeps its own drawing over the card's panel ({@link ModToasts}).
 */
final class Cards {
	static final int LEAST_WIDTH = 190, MOST_WIDTH = 300, PAD_X = 7, PAD_TOP = 5, PAD_BOTTOM = 6, ROW = 11, ROW_GAP = 4, LINE = 10;
	static final int CAP_HEIGHT = 11, LEAST_BAR = 30, ITEM = 16, ITEMS = 4;
	private static final int WARNING_CHIP = 0xFF6A2A22, TASK_CHIP = 0xFF2F343D, GOAL_CHIP = 0xFF2F5A3B, CHIP_TEXT = 0xFFE8E8E8;
	/** The game's system toasts that warn of something wrong; the rest are notices. */
	private static final Set<SystemToast.SystemToastId> WARNINGS = Set.of(SystemToast.SystemToastId.PACK_LOAD_FAILURE, SystemToast.SystemToastId.WORLD_ACCESS_FAILURE,
		SystemToast.SystemToastId.PACK_COPY_FAILURE, SystemToast.SystemToastId.FILE_DROP_FAILURE, SystemToast.SystemToastId.LOW_DISK_SPACE,
		SystemToast.SystemToastId.CHUNK_LOAD_FAILURE, SystemToast.SystemToastId.CHUNK_SAVE_FAILURE, SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);

	enum Kind {
		TIP, RECIPES, SYSTEM, OTHER
	}

	private Cards() {}

	/**
	 * The kind of card a toast gets, by its exact class. A game toast whose accessor was not applied keeps its own drawing,
	 * as another mod's does. (Asked of a toast that exists, so its class is loaded and its mixins have been applied if they
	 * ever will be: the game loads a toast's class only when the first one is made.)
	 */
	static Kind kind(Toast toast) {
		Class<?> type = toast.getClass();
		if (type == TutorialToast.class && AetherisMixinPlugin.applied("TutorialToastAccessor"))
			return Kind.TIP;
		if (type == RecipeToast.class && AetherisMixinPlugin.applied("RecipeToastAccessor"))
			return Kind.RECIPES;
		if (type == SystemToast.class && AetherisMixinPlugin.applied("SystemToastAccessor"))
			return Kind.SYSTEM;
		return Kind.OTHER;
	}

	static boolean warning(SystemToast.SystemToastId id) {
		return WARNINGS.contains(id);
	}

	/** A card's width and height, {w, h}, at most {@code room} wide. */
	static int[] size(Toast toast, Font font, int room) {
		int most = Math.max(LEAST_WIDTH, Math.min(MOST_WIDTH, room));
		return switch (kind(toast)) {
			case TIP -> {
				TutorialToastAccessor tip = (TutorialToastAccessor) toast;
				int width = 2 * PAD_X + chipWidth(font, Component.translatable("aetheris.hud.tip")) + 5 + segmentsWidth(font, KeyCaps.segments(tip.aetheris$title()));
				int height = PAD_TOP + ROW + PAD_BOTTOM;
				if (tip.aetheris$message() != null || tip.aetheris$progressable()) {
					int words = tip.aetheris$message() == null ? 0 : segmentsWidth(font, KeyCaps.segments(tip.aetheris$message()));
					width = Math.max(width, 2 * PAD_X + words + (tip.aetheris$progressable() ? 5 + LEAST_BAR : 0));
					height += ROW_GAP + ROW;
				}
				width = Math.max(LEAST_WIDTH, Math.min(most, width));
				if (tip.aetheris$message() != null && tip.aetheris$progressable() && barRoom(font, tip, width) < LEAST_BAR)
					height += 3 + 3;
				yield new int[] { width, height };
			}
			case RECIPES -> new int[] { LEAST_WIDTH, PAD_TOP + ROW + ROW_GAP + ITEM + PAD_BOTTOM };
			case SYSTEM -> {
				SystemToastAccessor system = (SystemToastAccessor) toast;
				int width = 2 * PAD_X + chipWidth(font, systemChip((SystemToast) toast)) + 5 + font.width(system.aetheris$title());
				for (FormattedCharSequence line : system.aetheris$messageLines())
					width = Math.max(width, 2 * PAD_X + font.width(line));
				int lines = system.aetheris$messageLines().size();
				yield new int[] { Math.max(LEAST_WIDTH, Math.min(most, width)), PAD_TOP + ROW + (lines > 0 ? 3 + lines * LINE - 1 : 0) + PAD_BOTTOM };
			}
			case OTHER -> new int[] { toast.width(), toast.height() };
		};
	}

	/**
	 * Draws a toast as its card at 0, 0 (the pose is placed at left, top on the screen), {@code time} after it showed; what
	 * the toast says of itself.
	 */
	static Toast.Visibility render(GuiGraphics graphics, ToastComponent component, Toast toast, long time, int width, int height, int left, int top) {
		Kind kind = kind(toast);
		MenuDraw.panel(graphics, 1, 1, width - 1, height - 1);
		if (kind == Kind.OTHER) {
			ModToasts.begin(width, height);
			try {
				return toast.render(graphics, component, time);
			} finally {
				ModToasts.end();
			}
		}
		// the game's toast runs as ever, out of sight: its timing, its updates, its answer
		Toast.Visibility said;
		graphics.enableScissor(0, 0, 0, 0);
		try {
			said = toast.render(graphics, component, time);
		} finally {
			graphics.disableScissor();
		}
		Font font = Minecraft.getInstance().font;
		switch (kind) {
			case TIP -> tip(graphics, font, (TutorialToastAccessor) toast, width);
			case RECIPES -> recipes(graphics, font, ((RecipeToastAccessor) toast).aetheris$recipes(), width);
			case SYSTEM -> system(graphics, font, (SystemToast) toast, width, left, top);
			default -> {}
		}
		return said;
	}

	private static void tip(GuiGraphics graphics, Font font, TutorialToastAccessor tip, int width) {
		int x = PAD_X, y = PAD_TOP;
		x += chip(graphics, font, Component.translatable("aetheris.hud.tip"), TASK_CHIP, x, y) + 5;
		segments(graphics, font, KeyCaps.segments(tip.aetheris$title()), x, y, width - PAD_X, TEXT);
		if (tip.aetheris$message() == null && !tip.aetheris$progressable())
			return;
		y += ROW + ROW_GAP;
		int after = PAD_X;
		if (tip.aetheris$message() != null)
			after = segments(graphics, font, KeyCaps.segments(tip.aetheris$message()), PAD_X, y, width - PAD_X, SUBTLE) + 5;
		if (!tip.aetheris$progressable())
			return;
		float progress = Math.max(0, Math.min(1, tip.aetheris$lastProgress()));
		if (width - PAD_X - after >= LEAST_BAR)
			MenuDraw.progressBar(graphics, after, y + (ROW - 3) / 2, width - PAD_X - after, progress);
		else
			MenuDraw.progressBar(graphics, PAD_X, y + ROW + 3, width - 2 * PAD_X, progress);
	}

	private static int barRoom(Font font, TutorialToastAccessor tip, int width) {
		return width - PAD_X - (PAD_X + segmentsWidth(font, KeyCaps.segments(tip.aetheris$message())) + 5);
	}

	private static void recipes(GuiGraphics graphics, Font font, List<RecipeHolder<?>> recipes, int width) {
		int x = PAD_X, y = PAD_TOP;
		x += chip(graphics, font, Component.translatable("aetheris.hud.recipes"), GOAL_CHIP, x, y) + 5;
		Component title = Component.translatable(recipes.size() == 1 ? "aetheris.hud.recipeUnlocked" : "aetheris.hud.recipesUnlocked");
		graphics.drawString(font, MenuDraw.ellipsis(font, title, width - PAD_X - x), x, y + 2, TEXT, false);
		y += ROW + ROW_GAP;
		x = PAD_X;
		Minecraft minecraft = Minecraft.getInstance();
		int shown = Math.min(ITEMS, recipes.size());
		// the newest first
		for (int i = 0; i < shown && minecraft.level != null; i++) {
			ItemStack made = recipes.get(recipes.size() - 1 - i).value().getResultItem(minecraft.level.registryAccess());
			graphics.renderFakeItem(made, x, y);
			x += ITEM + 3;
		}
		int textY = y + (ITEM - 8) / 2;
		if (recipes.size() > ITEMS) {
			String more = Component.translatable("aetheris.hud.more", recipes.size() - ITEMS).getString();
			graphics.drawString(font, more, x + 1, textY, SUBTLE, false);
			x += font.width(more) + 6;
		} else
			x += 2;
		Component where = Component.translatable("aetheris.hud.inRecipeBook");
		if (x + font.width(where) <= width - PAD_X)
			graphics.drawString(font, where, x, textY, SUBTLE, false);
	}

	private static Component systemChip(SystemToast toast) {
		return Component.translatable(warning(toast.getToken()) ? "aetheris.hud.warning" : "aetheris.hud.notice");
	}

	private static void system(GuiGraphics graphics, Font font, SystemToast toast, int width, int left, int top) {
		SystemToastAccessor system = (SystemToastAccessor) toast;
		int x = PAD_X, y = PAD_TOP;
		x += chip(graphics, font, systemChip(toast), warning(toast.getToken()) ? WARNING_CHIP : TASK_CHIP, x, y) + 5;
		graphics.drawString(font, MenuDraw.ellipsis(font, system.aetheris$title(), width - PAD_X - x), x, y + 2, TEXT, false);
		y += ROW + 3;
		// (the game has already cut the words into lines; one too long for the card is cut at its edge: the scissor is the screen's)
		graphics.enableScissor(left + PAD_X, top + y, left + width - PAD_X, top + y + system.aetheris$messageLines().size() * LINE);
		try {
			for (FormattedCharSequence line : system.aetheris$messageLines()) {
				graphics.drawString(font, line, PAD_X, y, TEXT_SOFT, false);
				y += LINE;
			}
		} finally {
			graphics.disableScissor();
		}
	}

	static int chipWidth(Font font, Component label) {
		return font.width(label) + 6;
	}

	/** A kind's chip at x, y, as the Journal's; its width. */
	private static int chip(GuiGraphics graphics, Font font, Component label, int colour, int x, int y) {
		int width = chipWidth(font, label);
		graphics.fill(x, y, x + width, y + ROW, colour);
		graphics.drawString(font, label, x + 3, y + 2, CHIP_TEXT, false);
		return width;
	}

	static int capWidth(Font font, String key) {
		return font.width(key) + 6;
	}

	static int segmentsWidth(Font font, List<KeyCaps.Segment> segments) {
		int width = 0;
		for (KeyCaps.Segment segment : segments)
			width += segment.key() ? capWidth(font, segment.text()) + 2 : font.width(segment.text());
		return width;
	}

	/** Words and key caps from x along a row at y, cut at {@code right}; where they end. */
	private static int segments(GuiGraphics graphics, Font font, List<KeyCaps.Segment> segments, int x, int y, int right, int colour) {
		for (KeyCaps.Segment segment : segments) {
			if (x >= right)
				break;
			if (segment.key()) {
				int cap = capWidth(font, segment.text());
				x += 1;
				graphics.fill(x, y, x + cap, y + CAP_HEIGHT, CONTROL_EDGE);
				graphics.fill(x + 1, y + 1, x + cap - 1, y + CAP_HEIGHT - 2, CONTROL);
				graphics.drawString(font, segment.text(), x + 3, y + 2, TEXT, false);
				x += cap + 1;
			} else {
				String words = segment.text();
				if (x + font.width(words) > right)
					words = MenuDraw.ellipsis(font, Component.literal(words), right - x).getString();
				graphics.drawString(font, words, x, y + 2, colour, false);
				x += font.width(words);
			}
		}
		return x;
	}
}
