package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuLink;
import com.mojang.authlib.minecraft.BanDetails;
import com.mojang.realmsclient.RealmsMainScreen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.LogoRenderer;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.SplashRenderer;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.CreditsAndAttributionScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.SafetyScreen;
import net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.renderer.PanoramaRenderer;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.ModListScreen;
import net.neoforged.neoforge.internal.BrandingControl;

/**
 * The title screen of the modern menus (batch 2), in place of the game's: one panel down the left over the panorama,
 * with the game's logo and splash; Continue first (the world or server played last, {@link LastPlayed}); then Play, which
 * opens to Worlds, Servers and Realms; Settings, Mods and Quit game; the buttons other mods add, in their own slot; and
 * Language and Accessibility as small links. The panorama is Aetheris's own when the mod ships one ({@link MenuPanorama}).
 * <p>
 * It extends the game's TitleScreen, so a mod that asks whether the screen is the title screen is told it is, and each
 * mod's listener for the title screen adds its buttons here ({@link ModSlot}). The demo's title screen is left as the
 * game's (Menus does not swap it).
 */
public final class AetherisTitleScreen extends TitleScreen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The game's own words on its title screen: a button labelled with one of these, found out of sight, is not a mod's. */
	static final Set<String> GAMES_KEYS = Set.of("menu.singleplayer", "menu.multiplayer", "menu.online", "fml.menu.mods", "menu.options", "menu.quit",
		"options.language", "options.accessibility", "accessibility.onboarding.accessibility.button", "title.credits", "menu.playdemo", "menu.resetdemo");
	private static final int INNER = LogoRenderer.LOGO_WIDTH, PAD = 12, STEP = 24;

	private final ModSlot slot = new ModSlot();
	private final LogoRenderer logo = new LogoRenderer(false);
	private SplashRenderer splash;
	private boolean playOpen;
	private MenuButton play;
	private LastPlayed continueTo;
	private CompletableFuture<LastPlayed> finding;
	// worked out in init and arrange
	private int left, top, right, bottom, logoY, slotLabelY;
	private boolean compact;
	private MenuLink language, accessibility, creditsLink;

	public AetherisTitleScreen() {
		super(false);
	}

	@Override
	protected void init() {
		slot.clear();
		if (splash == null)
			splash = minecraft.getSplashManager().getSplash();
		if (finding == null)
			finding = LastPlayed.find(minecraft).whenComplete((found, error) -> minecraft.execute(() -> {
				if (found != null && continueTo == null && minecraft.screen == this) {
					continueTo = found;
					rebuildWidgets();
				}
			}));
		if (!slot.builtOutOfSight()) {
			// the buttons mods add to the game's title screen through a mixin, found by building that screen out of sight
			try {
				slot.setOutOfSight(ModButtons.of(new TitleScreen(false), GAMES_KEYS));
			} catch (RuntimeException | LinkageError e) {
				slot.setOutOfSight(List.of());
				LOGGER.warn("Could not look for other mods' buttons on the game's title screen", e);
			}
		}

		compact = height < 330;
		// in the middle of the screen (the owner, 2026-12-04); up and down too, once its height is known (arrangeModButtons)
		left = Math.max(PAD, (width - INNER - 2 * PAD) / 2);
		right = left + INNER + 2 * PAD;
		top = compact ? 8 : 20;
		int x = left + PAD, y = top + PAD;
		if (!compact) {
			logoY = y;
			y += LogoRenderer.LOGO_HEIGHT + 22;
		} else
			y += 14;
		if (continueTo != null) {
			LastPlayed to = continueTo;
			slot.own(addRenderableWidget(new ContinueButton(x, y, INNER, 30, to, button -> continueTo(to))));
			y += 30 + 6;
		}
		play = slot.own(addRenderableWidget(new MenuButton(x, y, INNER, 20, Component.translatable(playOpen ? "aetheris.menus.play.open" : "aetheris.menus.play"),
			button -> {
				playOpen = !playOpen;
				rebuildWidgets();
				// the keyboard stays on Play, now a new button
				setFocused(play);
			})));
		y += STEP;
		if (playOpen) {
			Component disabled = multiplayerDisabledReason();
			slot.own(addRenderableWidget(new MenuButton(x + 12, y, INNER - 12, 20, Component.translatable("aetheris.menus.worlds"),
				button -> minecraft.setScreen(new SelectWorldScreen(this)))));
			y += STEP;
			MenuButton servers = slot.own(addRenderableWidget(new MenuButton(x + 12, y, INNER - 12, 20, Component.translatable("aetheris.menus.servers"),
				button -> minecraft.setScreen(minecraft.options.skipMultiplayerWarning ? new JoinMultiplayerScreen(this) : new SafetyScreen(this)))));
			y += STEP;
			MenuButton realms = slot.own(addRenderableWidget(new MenuButton(x + 12, y, INNER - 12, 20, Component.translatable("menu.online"),
				button -> minecraft.setScreen(new RealmsMainScreen(this)))));
			y += STEP;
			servers.active = realms.active = disabled == null;
			if (disabled != null) {
				servers.setTooltip(Tooltip.create(disabled));
				realms.setTooltip(Tooltip.create(disabled));
			}
		}
		slot.own(addRenderableWidget(new MenuButton(x, y, INNER, 20, Component.translatable("aetheris.menus.settings"),
			button -> minecraft.setScreen(new OptionsScreen(this, minecraft.options)))));
		y += STEP;
		slot.own(addRenderableWidget(new MenuButton(x, y, INNER, 20, Component.translatable("fml.menu.mods"), button -> minecraft.setScreen(new ModListScreen(this)))));
		y += STEP;
		slot.own(addRenderableWidget(new MenuButton(x, y, INNER, 20, Component.translatable("aetheris.menus.quit"), button -> minecraft.stop())));
		y += STEP;
		slotLabelY = y + 4;
		language = slot.own(addRenderableWidget(new MenuLink(x, 0, Component.translatable("aetheris.menus.language"),
			button -> minecraft.setScreen(new LanguageSelectScreen(this, minecraft.options, minecraft.getLanguageManager())))));
		accessibility = slot.own(addRenderableWidget(new MenuLink(x, 0, Component.translatable("aetheris.menus.accessibility"),
			button -> minecraft.setScreen(new AccessibilityOptionsScreen(this, minecraft.options)))));
		Component credits = Component.translatable("title.credits");
		creditsLink = slot.own(addRenderableWidget(new MenuLink(width - font.width(credits) - 2, height - 10, credits,
			button -> minecraft.setScreen(new CreditsAndAttributionScreen(this)))));
		arrangeModButtons();
	}

	/** How many widgets the screen had when the mods' buttons were last placed: a mod adding one later is noticed. */
	private int arrangedFor = -1;

	/** Lays out the mods' buttons in their slot, and the links and the panel's foot under them; then puts the panel in the middle. */
	void arrangeModButtons() {
		int x = left + PAD, y = slotLabelY;
		List<AbstractWidget> theirs = slot.theirs(this);
		if (!theirs.isEmpty())
			y += 12;
		y = slot.place(this, theirs, x, y, INNER, STEP, this::addRenderableWidget, this::removeWidget);
		y += 4;
		language.setPosition(x, y);
		accessibility.setPosition(x + language.getWidth() + font.width("  ·  "), y);
		bottom = y + 10 + PAD;
		// the panel in the middle of the screen up and down: everything in it moved together (laid out again, it is moved
		// only as far as its height changed)
		int wanted = Math.max(compact ? 8 : 4, (height - (bottom - top)) / 2), dy = wanted - top;
		if (dy != 0) {
			for (var child : children())
				if (child instanceof AbstractWidget widget && widget != creditsLink && widget.getX() >= left && widget.getX() < right)
					widget.setY(widget.getY() + dy);
			top += dy;
			bottom += dy;
			logoY += dy;
			slotLabelY += dy;
		}
		arrangedFor = children().size();
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// (some mods add their button after every listener has had its turn: given its place here)
		if (children().size() != arrangedFor)
			arrangeModButtons();
		renderPanorama(graphics, partialTick);
		MenuDraw.panel(graphics, left, top, right, bottom);
		int centre = (left + right) / 2;
		if (!compact) {
			logo.renderLogo(graphics, centre * 2, 1.0F, logoY);
			graphics.drawCenteredString(font, Component.translatable("aetheris.menus.withAetheris"), centre, logoY + LogoRenderer.LOGO_HEIGHT + 8, ACCENT);
			if (splash != null && !minecraft.options.hideSplashTexts().get())
				{
					// (the game draws its splash for a logo 30 from the top: moved with ours)
					graphics.pose().pushPose();
					graphics.pose().translate(0, logoY - 30, 0);
					splash.render(graphics, centre * 2, font, 0xFF000000);
					graphics.pose().popPose();
				}
		} else
			graphics.drawString(font, Component.translatable("aetheris.menus.withAetheris"), left + PAD, top + PAD, ACCENT, false);
		if (slot.theirs(this).size() > 0)
			graphics.drawString(font, Component.translatable("aetheris.menus.fromOtherMods"), left + PAD, slotLabelY, SUBTLE, false);
		graphics.drawString(font, "·", language.getX() + language.getWidth() + font.width("  "), language.getY() + 1, DIM, false);
		for (Renderable renderable : renderables)
			renderable.render(graphics, mouseX, mouseY, partialTick);
		// NeoForge's lines (the game's version, NeoForge's, how many mods), bottom left as on the game's own title screen
		BrandingControl.forEachLine(true, true,
			(line, text) -> graphics.drawString(font, text, 2, height - (10 + line * (font.lineHeight + 1)), 0xFFFFFFFF));
		// Aetheris's version, beside the credits link
		String version = version();
		if (!version.isEmpty()) {
			String line = "Aetheris " + version + "  ·  ";
			graphics.drawString(font, line, width - font.width(Component.translatable("title.credits")) - 2 - font.width(line), height - 9, SUBTLE, false);
		}
		BrandingControl.forEachAboveCopyrightLine((line, text) -> graphics.drawString(font, text, width - font.width(text),
			height - (10 + (line + 1) * (font.lineHeight + 1)), 0xFFFFFFFF));
	}

	@Override
	protected void renderPanorama(GuiGraphics graphics, float partialTick) {
		PanoramaRenderer ours = MenuPanorama.get();
		(ours != null ? ours : PANORAMA).render(graphics, width, height, 1.0F, partialTick);
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		// as Screen's own: TitleScreen's adds Realms' notifications, which this screen does not show
		for (var child : children())
			if (child.mouseClicked(mouseX, mouseY, button)) {
				setFocused(child);
				if (button == 0)
					setDragging(true);
				return true;
			}
		return false;
	}

	@Override
	public void tick() {}

	@Override
	public void added() {}

	@Override
	public void removed() {}

	private void continueTo(LastPlayed to) {
		if (to.world())
			minecraft.createWorldOpenFlows().openWorld(to.id(), () -> minecraft.setScreen(this));
		else {
			ServerData data = new ServerData(to.shown(), to.id(), ServerData.Type.OTHER);
			ConnectScreen.startConnecting(this, minecraft, ServerAddress.parseString(to.id()), data, false, null);
		}
	}

	/** As the game's own title screen says why multiplayer is not allowed, or null when it is. */
	private Component multiplayerDisabledReason() {
		if (minecraft.allowsMultiplayer())
			return null;
		if (minecraft.isNameBanned())
			return Component.translatable("title.multiplayer.disabled.banned.name");
		BanDetails ban = minecraft.multiplayerBan();
		if (ban != null)
			return ban.expires() != null ? Component.translatable("title.multiplayer.disabled.banned.temporary")
				: Component.translatable("title.multiplayer.disabled.banned.permanent");
		return Component.translatable("title.multiplayer.disabled");
	}

	/** Aetheris's version, for the foot of the screen (empty if it cannot be read). */
	static String version() {
		return ModList.get().getModContainerById("aetheris").map(container -> container.getModInfo().getVersion().toString()).orElse("");
	}

	/** Continue: a taller button in the accent, with what it continues under its name. */
	private static final class ContinueButton extends Button {
		private final LastPlayed to;

		ContinueButton(int x, int y, int width, int height, LastPlayed to, OnPress onPress) {
			super(x, y, width, height, Component.translatable("aetheris.menus.continue"), onPress,
				supplier -> Component.translatable("aetheris.menus.continue.narration", to.shown()));
			this.to = to;
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			Font font = Minecraft.getInstance().font;
			MenuDraw.primaryFace(graphics, getX(), getY(), getWidth(), getHeight(), active, isHovered(), isFocused());
			graphics.drawString(font, getMessage(), getX() + 10, getY() + 5, TEXT, false);
			Component what = Component.translatable(to.world() ? "aetheris.menus.continue.world" : "aetheris.menus.continue.server", to.shown());
			graphics.drawString(font, MenuDraw.ellipsis(font, what, getWidth() - 20), getX() + 10, getY() + 17, SUBTLE, false);
		}
	}
}
