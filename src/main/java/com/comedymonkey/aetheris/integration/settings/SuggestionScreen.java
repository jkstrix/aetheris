package com.comedymonkey.aetheris.integration.settings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * The settings suggested for the player's graphics card (CardSuggestions), offered in a small window over the title
 * screen the first time the game starts with Aetheris, and again whenever the card is a different one; and from the
 * settings screen's Suggest for my card. Nothing changes until the player chooses: Use these, Keep my settings, or Open
 * video settings. Whichever they choose, the card is remembered (AetherisConfig.SUGGESTED_FOR) and not asked about again.
 */
public final class SuggestionScreen extends Screen {
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	private static boolean askedThisSession;
	private static CardSuggestions table;

	private final Screen parent;
	private final Card card;
	private final CardSuggestions.Suggestion suggestion;
	private int boxLeft, boxTop, boxWidth, boxHeight;
	private List<FormattedCharSequence> lines = List.of();

	/** Over the title screen, once a session, when the card has not been asked about. */
	public static void onTitleInit(ScreenEvent.Init.Post event) {
		if (askedThisSession || !(event.getScreen() instanceof TitleScreen title) || !AetherisConfig.SPEC.isLoaded()
			|| Boolean.getBoolean("aetheris.noSuggestion"))
			return;
		askedThisSession = true;
		Minecraft minecraft = Minecraft.getInstance();
		ConfigStore store = new ConfigStore(minecraft, title);
		Card card = store.card();
		if (card.name().isEmpty() || CardSuggestions.key(card).equals(AetherisConfig.SUGGESTED_FOR.get()))
			return;
		SuggestionScreen window = create(title, card);
		if (window != null)
			minecraft.tell(() -> minecraft.setScreen(window));
	}

	/** The window for this card over {@code parent}, or null when the table cannot be read. */
	public static SuggestionScreen create(Screen parent, Card card) {
		CardSuggestions suggestions = table();
		return suggestions == null ? null : new SuggestionScreen(parent, card, suggestions.suggest(card, screenHeight()));
	}

	private static CardSuggestions table() {
		if (table == null)
			try (InputStream in = SuggestionScreen.class.getResourceAsStream("/assets/aetheris/card_suggestions.json")) {
				if (in == null)
					throw new IOException("not in the mod's jar");
				table = CardSuggestions.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
			} catch (IOException | RuntimeException e) {
				LOGGER.warn("The card suggestions could not be read, so none is offered: {}", e.toString());
			}
		return table;
	}

	/**
	 * The screen's height in pixels: the monitor's current mode, or the window's. A Mac gives a mode's size in points, two
	 * pixels each on its own screens, so the height is scaled by how many pixels the window has for each of its points.
	 */
	private static int screenHeight() {
		Minecraft minecraft = Minecraft.getInstance();
		Window window = minecraft.getWindow();
		Monitor monitor = window.findBestMonitor();
		return monitor != null ? pixels(monitor.getCurrentMode().getHeight(), window.getHeight(), window.getScreenHeight()) : window.getHeight();
	}

	/** A height the system gives in its own units, in pixels: a window this many units high is drawn this many pixels high. */
	static int pixels(int height, int windowPixels, int windowUnits) {
		return windowPixels > 0 && windowUnits > 0 ? Math.round(height * (float) windowPixels / windowUnits) : height;
	}

	private SuggestionScreen(Screen parent, Card card, CardSuggestions.Suggestion suggestion) {
		super(Component.translatable("aetheris.suggestion.title"));
		this.parent = parent;
		this.card = card;
		this.suggestion = suggestion;
	}

	@Override
	protected void init() {
		boxWidth = Math.min(width - 20, 340);
		List<FormattedCharSequence> all = new ArrayList<>();
		for (Component line : text())
			all.addAll(line.getString().isEmpty() ? List.of(FormattedCharSequence.EMPTY) : font.split(line, boxWidth - 24));
		lines = all;
		boxHeight = 34 + lines.size() * 11 + 34;
		boxLeft = (width - boxWidth) / 2;
		boxTop = Math.max(6, (height - boxHeight) / 2);
		int buttonWidth = (boxWidth - 24 - 8) / 3, y = boxTop + boxHeight - 28;
		addRenderableWidget(new MenuButton(boxLeft + 12, y, buttonWidth, 20, Component.translatable("aetheris.suggestion.use"), pressed -> choose(true, false)));
		addRenderableWidget(new MenuButton(boxLeft + 12 + buttonWidth + 4, y, buttonWidth, 20, Component.translatable("aetheris.suggestion.keep"),
			pressed -> choose(false, false)));
		addRenderableWidget(new MenuButton(boxLeft + 12 + (buttonWidth + 4) * 2, y, buttonWidth, 20, Component.translatable("aetheris.suggestion.open"),
			pressed -> choose(false, true)));
	}

	/** What the window says: the card, the suggestion in a line, and that it is a guess. */
	private List<Component> text() {
		List<Component> text = new ArrayList<>();
		text.add(card.memoryMb() > 0 && !card.integrated()
			? Component.translatable("aetheris.suggestion.card", card.name(), CardSuggestions.gigabytes(card))
			: Component.translatable("aetheris.suggestion.cardShared", card.name()));
		text.add(Component.empty());
		Component preset = Component.translatable("aetheris.settings.quality." + QualityPresets.NAMES.get(suggestion.preset()));
		Component upscaling = suggestion.upscaler() == CardSuggestions.OFF ? Component.translatable("aetheris.suggestion.noUpscaler")
			: Component.translatable("aetheris.settings.summary.upscaler",
				Component.translatable(suggestion.upscaler() == CardSuggestions.DLSS ? "aetheris.settings.choice.dlss" : "aetheris.settings.choice.aetherisTaa"),
				Component.translatable("aetheris.settings.choice." + SettingsModel.scaleName(suggestion.scale())));
		Component line = suggestion.vanilla() ? Component.translatable("aetheris.suggestion.vanilla")
			: Component.translatable("aetheris.suggestion.line", preset, upscaling);
		if (!suggestion.vanilla() && suggestion.farTerrain() >= 0)
			line = line.copy().append(suggestion.farTerrain() == 0 ? Component.translatable("aetheris.suggestion.noFar")
				: Component.translatable("aetheris.suggestion.far", suggestion.farTerrain()));
		text.add(line.copy().withStyle(style -> style.withColor(ACCENT & 0xFFFFFF)));
		if (suggestion.tryRayTraced())
			text.add(Component.translatable("aetheris.suggestion.tryRayTraced"));
		if (card.frameGeneration())
			text.add(Component.translatable("aetheris.suggestion.frameGeneration"));
		text.add(Component.empty());
		text.add(Component.translatable(suggestion.listed() ? "aetheris.suggestion.guess" : "aetheris.suggestion.rules").withStyle(style -> style.withColor(SUBTLE & 0xFFFFFF)));
		return text;
	}

	private void choose(boolean use, boolean openSettings) {
		AetherisConfig.SUGGESTED_FOR.set(CardSuggestions.key(card));
		AetherisConfig.SPEC.save();
		// (opened from the settings screen, Open video settings goes back to it)
		Screen back = openSettings && !(parent instanceof SettingsScreen) ? new SettingsScreen(parent) : parent;
		minecraft.setScreen(back);
		if (use) {
			// (after the window has gone, so that DLSS's download screen, if its file is missing, opens over what follows)
			SettingsModel model = new SettingsModel();
			CardSuggestions.apply(new ConfigStore(minecraft, back), model, new QualityPresets(model), suggestion);
			AetherisConfig.SPEC.save();
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		graphics.drawString(font, title, boxLeft + 12, boxTop + 12, TEXT, false);
		int y = boxTop + 30;
		for (FormattedCharSequence line : lines) {
			graphics.drawString(font, line, boxLeft + 12, y, TEXT_SOFT, false);
			y += 11;
		}
	}

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		MenuDraw.dialogBox(graphics, boxLeft, boxTop, boxLeft + boxWidth, boxTop + boxHeight);
	}

	@Override
	public void onClose() {
		// Esc keeps the player's settings, and is remembered as such
		choose(false, false);
	}
}
