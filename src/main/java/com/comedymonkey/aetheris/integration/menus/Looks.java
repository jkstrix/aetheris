package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.mixin.AbstractWidgetAccessor;
import com.comedymonkey.aetheris.mixin.AlertScreenAccessor;
import com.comedymonkey.aetheris.mixin.ConfirmLinkScreenAccessor;
import com.comedymonkey.aetheris.mixin.ConfirmScreenAccessor;
import com.comedymonkey.aetheris.mixin.DeathScreenAccessor;
import com.comedymonkey.aetheris.mixin.ErrorScreenAccessor;
import com.comedymonkey.aetheris.mixin.GenericWaitingScreenAccessor;
import com.comedymonkey.aetheris.mixin.LevelLoadingScreenAccessor;
import com.comedymonkey.aetheris.mixin.NoticeWithLinkScreenAccessor;
import com.comedymonkey.aetheris.mixin.ProgressScreenAccessor;
import com.comedymonkey.aetheris.mixin.ReceivingLevelScreenAccessor;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.DatapackLoadFailureScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.ErrorScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.GenericWaitingScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.NoticeWithLinkScreen;
import net.minecraft.client.gui.screens.OutOfMemoryScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.StoringChunkProgressListener;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

/**
 * Aetheris's looks for the game's dialogs and loading screens (the modern menus' first batch). Two layouts serve them all:
 * <ul>
 * <li>a dialog: a box in the middle of the screen with the accent down its side, the title, the message, and the screen's
 * own buttons along the foot (one row when they fit, else one under another);</li>
 * <li>a card: a smaller box with what is happening, a line of detail and a bar, full as the work goes or sliding while
 * its length is not known; the world's loading screen keeps the game's map of the chunks being made.</li>
 * </ul>
 * Each screen keeps its own buttons and everything they do: a look only moves them and draws them in the kit's style.
 * Widgets another mod adds to one of these screens are drawn as that mod draws them. The game's text widgets, whose words
 * the look draws itself, are left out.
 */
final class Looks {
	/** The mixins every look needs: buttons drawn by the look are told when the pointer is over them. */
	private static final String HOVER = "AbstractWidgetAccessor";
	private static long lastNarration;

	private Looks() {}

	static void register() {
		Menus.look(ConfirmScreen.class.getName(), dialog(Screen::getTitle, screen -> List.of(((ConfirmScreenAccessor) screen).aetheris$message()), screen -> null),
			HOVER, "ConfirmScreenAccessor");
		Menus.look(ConfirmLinkScreen.class.getName(),
			dialog(Screen::getTitle, screen -> List.of(((ConfirmScreenAccessor) screen).aetheris$message()),
				screen -> ((ConfirmLinkScreenAccessor) screen).aetheris$showWarning() ? Component.translatable("chat.link.warning") : null),
			HOVER, "ConfirmScreenAccessor", "ConfirmLinkScreenAccessor");
		Menus.look(AlertScreen.class.getName(), dialog(Screen::getTitle, screen -> List.of(((AlertScreenAccessor) screen).aetheris$message()), screen -> null),
			HOVER, "AlertScreenAccessor");
		Menus.look(NoticeWithLinkScreen.class.getName(),
			dialog(Screen::getTitle, screen -> List.of(((NoticeWithLinkScreenAccessor) screen).aetheris$message()), screen -> null), HOVER,
			"NoticeWithLinkScreenAccessor");
		Menus.look(ErrorScreen.class.getName(), dialog(Screen::getTitle, screen -> List.of(((ErrorScreenAccessor) screen).aetheris$message()), screen -> null),
			HOVER, "ErrorScreenAccessor");
		Menus.look(OutOfMemoryScreen.class.getName(), dialog(Screen::getTitle, screen -> List.of(Component.translatable("outOfMemory.message")), screen -> null),
			HOVER);
		// (this screen's title is its whole message, a sentence long)
		Menus.look(DatapackLoadFailureScreen.class.getName(), dialog(screen -> null, screen -> List.of(screen.getTitle()), screen -> null), HOVER);
		Menus.look(ConfirmExperimentalFeaturesScreen.class.getName(),
			dialog(Screen::getTitle, screen -> List.of(Component.translatable("selectWorld.experimental.message")), screen -> null), HOVER);
		Menus.look(GenericWaitingScreen.class.getName(), dialog(Screen::getTitle, screen -> {
			Component message = ((GenericWaitingScreenAccessor) screen).aetheris$message();
			return List.of(message != null ? message : Component.literal(LoadingDotsText.get(Util.getMillis())));
		}, screen -> null), HOVER, "GenericWaitingScreenAccessor");

		// the death screen: its title, how the player died and the score, over the game's own red; Respawn (or Spectate)
		// and Title screen are its own buttons, still held back for a second as the game holds them
		Menus.look(DeathScreen.class.getName(), dialog(Screen::getTitle, screen -> {
			DeathScreenAccessor death = (DeathScreenAccessor) screen;
			return java.util.Arrays.asList(death.aetheris$cause(), death.aetheris$score());
		}, screen -> null), HOVER, "DeathScreenAccessor");
		Menus.look(DeathScreen.TitleConfirmScreen.class.getName(),
			dialog(Screen::getTitle, screen -> List.of(((ConfirmScreenAccessor) screen).aetheris$message()), screen -> null), HOVER, "ConfirmScreenAccessor");

		Menus.look(GenericMessageScreen.class.getName(), (screen, graphics, mouseX, mouseY, partialTick) -> {
			card(screen, graphics, mouseX, mouseY, partialTick, screen.getTitle(), null, -1, null);
			return true;
		});
		Menus.look(ProgressScreen.class.getName(), Looks::progress, "ProgressScreenAccessor");
		Menus.look(LevelLoadingScreen.class.getName(), Looks::levelLoading, "LevelLoadingScreenAccessor");
		Menus.look(ReceivingLevelScreen.class.getName(), (screen, graphics, mouseX, mouseY, partialTick) -> {
			// between dimensions through a portal, the loading screen is the portal crossing's (mixin.ReceivingLevelScreenMixin): left to the game
			if (((ReceivingLevelScreenAccessor) screen).aetheris$reason() != ReceivingLevelScreen.Reason.OTHER)
				return false;
			card(screen, graphics, mouseX, mouseY, partialTick, Component.translatable("multiplayer.downloadingTerrain"), null, -1, null);
			return true;
		}, "ReceivingLevelScreenAccessor");
	}

	// ---- the dialog

	private static ScreenLook dialog(Function<Screen, Component> title, Function<Screen, List<Component>> message, Function<Screen, Component> warning) {
		return (screen, graphics, mouseX, mouseY, partialTick) -> {
			dialog(screen, graphics, mouseX, mouseY, partialTick, title.apply(screen), message.apply(screen), warning.apply(screen));
			return true;
		};
	}

	/** The screen's own buttons, in the order it made them. */
	private static List<Button> buttons(Screen screen) {
		List<Button> buttons = new ArrayList<>();
		for (GuiEventListener child : screen.children())
			if (child instanceof Button button && button.visible)
				buttons.add(button);
		return buttons;
	}

	static void dialog(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick, Component title, List<Component> message,
		Component warning) {
		Font font = Minecraft.getInstance().font;
		screen.renderBackground(graphics, mouseX, mouseY, partialTick);
		int boxWidth = Math.min(screen.width - 20, 360), inner = boxWidth - 24;
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (Component part : message)
			if (part != null && !part.getString().isEmpty()) {
				if (!lines.isEmpty())
					lines.add(FormattedCharSequence.EMPTY);
				lines.addAll(font.split(part, inner));
			}
		List<FormattedCharSequence> warned = warning == null ? List.of() : font.split(warning, inner);
		List<Button> buttons = buttons(screen);
		int count = buttons.size(), each = count == 0 ? 0 : (inner - 4 * (count - 1)) / count, widest = 0;
		for (Button button : buttons)
			widest = Math.max(widest, font.width(button.getMessage()) + 12);
		boolean oneRow = count > 0 && each >= Math.max(50, widest);
		int rows = count == 0 ? 0 : oneRow ? 1 : count;
		boolean titled = title != null && !title.getString().isEmpty();
		int textTop = titled ? 30 : 14;
		int boxHeight = textTop + lines.size() * 11 + (warned.isEmpty() ? 0 : 6 + warned.size() * 11) + (rows == 0 ? 0 : 10 + rows * 24 - 4) + 12;
		int left = (screen.width - boxWidth) / 2, top = Math.max(6, (screen.height - boxHeight) / 2);
		int buttonsTop = top + boxHeight - 12 - (rows * 24 - 4);
		for (int i = 0; i < count; i++) {
			Button button = buttons.get(i);
			button.setX(oneRow ? left + 12 + i * (each + 4) : left + 12);
			button.setY(oneRow ? buttonsTop : buttonsTop + i * 24);
			button.setWidth(oneRow ? each : inner);
			button.setHeight(MenuDraw.BUTTON_HEIGHT);
		}

		MenuDraw.dialogBox(graphics, left, top, left + boxWidth, top + boxHeight);
		if (titled)
			graphics.drawString(font, MenuDraw.ellipsis(font, title, inner), left + 12, top + 12, TEXT, false);
		int y = top + textTop;
		for (FormattedCharSequence line : lines) {
			graphics.drawString(font, line, left + 12, y, TEXT_SOFT, false);
			y += 11;
		}
		if (!warned.isEmpty())
			y += 6;
		for (FormattedCharSequence line : warned) {
			graphics.drawString(font, line, left + 12, y, REASON, false);
			y += 11;
		}
		drawWidgets(screen, graphics, mouseX, mouseY, partialTick, buttons);
	}

	/** The screen's buttons in the kit's style, and any other widget (another mod's) as it draws itself. */
	private static void drawWidgets(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick, List<Button> buttons) {
		Font font = Minecraft.getInstance().font;
		for (Button button : buttons) {
			boolean over = mouseX >= button.getX() && mouseY >= button.getY() && mouseX < button.getX() + button.getWidth()
				&& mouseY < button.getY() + button.getHeight();
			((AbstractWidgetAccessor) button).aetheris$setHovered(over);
			MenuDraw.button(graphics, font, button.getX(), button.getY(), button.getWidth(), button.getHeight(), button.getMessage(), button.active, over,
				button.isFocused());
		}
		for (GuiEventListener child : screen.children())
			if (child instanceof AbstractWidget widget && !(child instanceof Button) && !(child instanceof AbstractStringWidget))
				widget.render(graphics, mouseX, mouseY, partialTick);
	}

	// ---- the card

	/**
	 * A card: what is happening, a line of detail under it (or none), and a bar filled to {@code share} (0 to 1), or
	 * sliding when the share is below 0; the chunks being made above them, when given.
	 */
	static void card(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick, Component title, Component detail, double share,
		StoringChunkProgressListener chunks) {
		Font font = Minecraft.getInstance().font;
		screen.renderBackground(graphics, mouseX, mouseY, partialTick);
		int cardWidth = Math.min(screen.width - 40, 300), inner = cardWidth - 24;
		int map = chunks == null ? 0 : chunks.getDiameter() * 2;
		List<FormattedCharSequence> titleLines = title == null ? List.of() : font.split(title, inner);
		int height = 14 + (map == 0 ? 0 : map + 12) + titleLines.size() * 11 + (detail == null ? 0 : 12) + 6 + 3 + 14;
		int left = (screen.width - cardWidth) / 2, top = Math.max(6, (screen.height - height) / 2);
		MenuDraw.dialogBox(graphics, left, top, left + cardWidth, top + height);
		int y = top + 14;
		if (chunks != null) {
			LevelLoadingScreen.renderChunks(graphics, chunks, screen.width / 2, y + map / 2, 2, 0);
			y += map + 12;
		}
		for (FormattedCharSequence line : titleLines) {
			graphics.drawString(font, line, left + 12, y, TEXT, false);
			y += 11;
		}
		if (detail != null) {
			graphics.drawString(font, MenuDraw.ellipsis(font, detail, inner), left + 12, y + 1, SUBTLE, false);
			y += 12;
		}
		y += 6;
		if (share < 0)
			MenuDraw.busyBar(graphics, left + 12, y, inner, Util.getMillis());
		else
			MenuDraw.progressBar(graphics, left + 12, y, inner, share);
		drawWidgets(screen, graphics, mouseX, mouseY, partialTick, buttons(screen));
	}

	private static boolean progress(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		ProgressScreenAccessor progress = (ProgressScreenAccessor) screen;
		if (progress.aetheris$stopped()) {
			// as the game's own screen does once the work is over
			if (progress.aetheris$clearsAfterStop())
				Minecraft.getInstance().setScreen(null);
			return true;
		}
		int percent = progress.aetheris$progress();
		Component stage = progress.aetheris$stage();
		Component detail = stage == null ? null : percent == 0 ? stage : Component.empty().append(stage).append(" " + percent + "%");
		Component header = progress.aetheris$header();
		card(screen, graphics, mouseX, mouseY, partialTick, header != null ? header : Component.translatable("menu.working"), detail,
			percent > 0 ? percent / 100.0 : -1, null);
		return true;
	}

	private static boolean levelLoading(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		StoringChunkProgressListener chunks = ((LevelLoadingScreenAccessor) screen).aetheris$chunks();
		int percent = Mth.clamp(chunks.getProgress(), 0, 100);
		// the narrator says how far along it is every two seconds, as over the game's own screen
		long now = Util.getMillis();
		if (now - lastNarration > 2000L) {
			lastNarration = now;
			screen.triggerImmediateNarration(true);
		}
		card(screen, graphics, mouseX, mouseY, partialTick, Component.translatable("aetheris.menus.loadingWorld"),
			Component.translatable("loading.progress", percent), percent / 100.0, chunks);
		return true;
	}
}
