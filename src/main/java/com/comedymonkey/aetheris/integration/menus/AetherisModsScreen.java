package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuFrame;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.LogoRenderer;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.StringUtil;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.VersionChecker;
import net.neoforged.fml.i18n.FMLTranslations;
import net.neoforged.fml.i18n.MavenVersionTranslator;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.gui.ModListScreen;
import net.neoforged.neoforge.resource.ResourcePackLoader;
import net.neoforged.neoforgespi.language.IModInfo;

/**
 * Mods in the modern menus (batch 5), in place of NeoForge's mod list: the mods as cards (name, version, the first line
 * of what it says about itself, and Config on the card of a mod with a settings screen), a search box, All, With
 * settings and Updates in the sidebar, and the chosen mod's logo, name and version with its buttons straight under
 * them, then the rest of what it says (authors, credits, licence, update, description) in the pane, which scrolls.
 * <p>
 * It extends NeoForge's {@code ModListScreen}, so a mod looking for that screen still finds it. What it shows is what
 * NeoForge's screen shows, read the same way (the mod's file, NeoForge's words, the version checker); Config opens the
 * mod's own settings screen, as NeoForge's Config button does.
 */
public final class AetherisModsScreen extends ModListScreen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	private enum Section {
		ALL, SETTINGS, UPDATES
	}

	private static final int CARD = 30, STEP = 33, HEADER_LOGO = 50;

	/** A mod's logo, once loaded, and its size; a mod without one has a logo of null. */
	private record Logo(ResourceLocation texture, int width, int height) {}

	private final Screen parent;
	private final MenuFrame frame = new MenuFrame();
	private final List<ModContainer> all;
	private final Map<String, Logo> logos = new HashMap<>();
	/** The mods with a settings screen, and those the version checker found newer versions of (read once, as the screen opens). */
	private final java.util.Set<String> withSettings = new java.util.HashSet<>(), outdatedIds = new java.util.HashSet<>();
	private Section section = Section.ALL;
	private EditBox search;
	private String query = "";
	private double scroll, paneScroll;
	private String chosen;
	private int paneLeft, listRight, detailsTop;
	private MenuButton configButton;

	public AetherisModsScreen(Screen parent) {
		super(parent);
		this.parent = parent;
		List<ModContainer> mods = new ArrayList<>(ModList.get().getSortedMods());
		mods.sort(Comparator.comparing(mod -> StringUtil.stripColor(mod.getModInfo().getDisplayName()).toLowerCase(Locale.ROOT)));
		all = mods;
		chosen = mods.isEmpty() ? null : mods.get(0).getModId();
		for (ModContainer mod : mods) {
			if (IConfigScreenFactory.getForMod(mod.getModInfo()).isPresent())
				withSettings.add(mod.getModId());
			VersionChecker.Status status = VersionChecker.getResult(mod.getModInfo()).status();
			if (status == VersionChecker.Status.OUTDATED || status == VersionChecker.Status.BETA_OUTDATED)
				outdatedIds.add(mod.getModId());
		}
	}

	// ---- the mods

	private boolean hasSettings(ModContainer mod) {
		return withSettings.contains(mod.getModId());
	}

	private boolean outdated(ModContainer mod) {
		return outdatedIds.contains(mod.getModId());
	}

	/** Whether a mod is found by a search: by its name or its id, in any case. */
	static boolean matches(String query, String name, String id) {
		String lower = query.toLowerCase(Locale.ROOT);
		return StringUtil.stripColor(name).toLowerCase(Locale.ROOT).contains(lower) || id.toLowerCase(Locale.ROOT).contains(lower);
	}

	private List<ModContainer> shown() {
		return all.stream().filter(mod -> switch (section) {
			case ALL -> true;
			case SETTINGS -> hasSettings(mod);
			case UPDATES -> outdated(mod);
		}).filter(mod -> matches(query, mod.getModInfo().getDisplayName(), mod.getModId())).toList();
	}

	private ModContainer chosenMod() {
		for (ModContainer mod : all)
			if (mod.getModId().equals(chosen))
				return mod;
		return null;
	}

	private static String version(IModInfo info) {
		return MavenVersionTranslator.artifactVersionToString(info.getVersion());
	}

	private static String description(IModInfo info) {
		return FMLTranslations.getPattern("fml.menu.mods.info.description." + info.getModId(), info::getDescription);
	}

	/** A mod's logo, loaded from its file the first time (as NeoForge's screen loads it); the game's own for Minecraft. */
	private Logo logo(IModInfo info) {
		return logos.computeIfAbsent(info.getModId(), id -> {
			if (id.equals(ResourceLocation.DEFAULT_NAMESPACE))
				return new Logo(LogoRenderer.MINECRAFT_LOGO, LogoRenderer.LOGO_TEXTURE_WIDTH, LogoRenderer.LOGO_TEXTURE_HEIGHT);
			Optional<String> file = info.getLogoFile();
			if (file.isEmpty())
				return new Logo(null, 0, 0);
			var pack = ResourcePackLoader.getPackFor(id).or(() -> ResourcePackLoader.getPackFor("neoforge"));
			if (pack.isEmpty())
				return new Logo(null, 0, 0);
			try (PackResources resources = pack.get().openPrimary(new PackLocationInfo("mod/" + id, Component.empty(), PackSource.BUILT_IN, Optional.empty()))) {
				IoSupplier<InputStream> resource = resources.getRootResource(file.get().split("[/\\\\]"));
				if (resource == null)
					return new Logo(null, 0, 0);
				NativeImage image;
				try (InputStream in = resource.get()) {
					image = NativeImage.read(in);
				}
				boolean blur = info.getLogoBlur();
				ResourceLocation texture = minecraft.getTextureManager().register("aetheris_modlogo", new DynamicTexture(image) {
					@Override
					public void upload() {
						bind();
						getPixels().upload(0, 0, 0, 0, 0, getPixels().getWidth(), getPixels().getHeight(), blur, false, false, false);
					}
				});
				return new Logo(texture, image.getWidth(), image.getHeight());
			} catch (Exception e) {
				LOGGER.debug("Mods screen: no logo for {}", id, e);
				return new Logo(null, 0, 0);
			}
		});
	}

	/** What the pane says of a mod under its name and buttons, as NeoForge's screen words it, a line each. */
	private List<Component> details(IModInfo info) {
		List<Component> lines = new ArrayList<>();
		lines.add(Component.translatable("aetheris.mods.id", info.getModId()));
		info.getConfig().getConfigElement("authors").ifPresent(authors -> lines.add(Component.literal(
			FMLTranslations.parseMessage("fml.menu.mods.info.authors", authors).replace("\r\n", "\n"))));
		info.getConfig().getConfigElement("credits").ifPresent(credits -> lines.add(Component.literal(
			FMLTranslations.parseMessage("fml.menu.mods.info.credits", credits).replace("\r\n", "\n"))));
		if (info.getOwningFile() != null) {
			if (info.getOwningFile().getMods().size() > 1)
				lines.add(Component.literal(FMLTranslations.parseMessage("fml.menu.mods.info.childmods",
					info.getOwningFile().getMods().stream().map(IModInfo::getDisplayName).collect(Collectors.joining(", ")))));
			lines.add(Component.literal(FMLTranslations.parseMessage("fml.menu.mods.info.license", info.getOwningFile().getLicense()).replace("\r\n", "\n")));
		}
		return lines;
	}

	// ---- layout

	@Override
	public void init() {
		frame.layout(width, height, 760);
		int paneWidth = Math.max(150, Math.min(240, (frame.contentRight - frame.contentLeft) * 2 / 5));
		paneLeft = frame.contentRight - paneWidth;
		listRight = paneLeft - 12;
		int searchWidth = Math.max(80, Math.min(160, (listRight - frame.contentLeft) / 2));
		search = addRenderableWidget(new EditBox(font, listRight - searchWidth, frame.top + 5, searchWidth, 16, Component.translatable("fml.menu.mods.search")));
		search.setHint(Component.translatable("aetheris.mods.search").withColor(DIM));
		search.setMaxLength(64);
		search.setValue(query);
		search.setResponder(text -> {
			query = text.trim();
			scroll = 0;
		});
		addRenderableWidget(new MenuButton(frame.contentRight - 90, frame.bottom - 24, 90, 20, CommonComponents.GUI_DONE, pressed -> onClose()));
		addRenderableWidget(new MenuButton(frame.contentLeft, frame.bottom - 24, Math.min(140, listRight - frame.contentLeft), 20,
			Component.translatable("fml.menu.mods.openmodsfolder"), pressed -> Util.getPlatform().openFile(FMLPaths.MODSDIR.get().toFile())));
		addPaneButtons();
	}

	/** The chosen mod's buttons, straight under its logo, name and version: Config, and its website when it gives one. */
	private void addPaneButtons() {
		configButton = null;
		ModContainer mod = chosenMod();
		if (mod == null) {
			detailsTop = frame.contentTop;
			return;
		}
		IModInfo info = mod.getModInfo();
		int x = paneLeft, width = frame.contentRight - paneLeft, y = frame.contentTop + headerHeight(info) + 6;
		configButton = addRenderableWidget(new MenuButton(x, y, width, 20, Component.translatable("fml.menu.mods.config"), pressed -> openSettings(mod)));
		configButton.active = hasSettings(mod);
		y += 24;
		Optional<String> site = info.getConfig().getConfigElement("displayURL").map(Object::toString).filter(url -> !url.isBlank());
		if (site.isPresent()) {
			addRenderableWidget(new MenuButton(x, y, width, 20, Component.translatable("aetheris.mods.website"), ConfirmLinkScreen.confirmLink(this, site.get())));
			y += 24;
		}
		if (outdated(mod)) {
			String url = VersionChecker.getResult(info).url();
			MenuButton update = addRenderableWidget(new MenuButton(x, y, width, 20, Component.translatable("aetheris.mods.update"),
				url == null ? pressed -> {} : ConfirmLinkScreen.confirmLink(this, url)));
			update.active = url != null;
			y += 24;
		}
		detailsTop = y + 4;
	}

	/** The height of the pane's head: the logo (when the mod has one), its name and its version. */
	private int headerHeight(IModInfo info) {
		int width = frame.contentRight - paneLeft;
		int height = logo(info).texture() != null ? HEADER_LOGO + 6 : 0;
		height += 10 * Math.min(2, font.split(Component.literal(info.getDisplayName()), width).size());
		return height + 12;
	}

	private void openSettings(ModContainer mod) {
		try {
			IConfigScreenFactory.getForMod(mod.getModInfo()).map(factory -> factory.createScreen(mod, this)).ifPresent(minecraft::setScreen);
		} catch (Exception e) {
			LOGGER.error("Mods screen: the settings screen of {} could not be made", mod.getModId(), e);
		}
	}

	@Override
	public void tick() {
		// (NeoForge's list is not made here)
	}

	@Override
	public void resize(Minecraft minecraft, int width, int height) {
		this.width = width;
		this.height = height;
		rebuildWidgets();
	}

	@Override
	protected void setInitialFocus() {
		// (the keyboard goes to the cards: the arrow keys choose a mod, Enter opens its settings)
	}

	private List<MenuFrame.Item> sides() {
		boolean anyOutdated = !outdatedIds.isEmpty();
		return List.of(MenuFrame.Item.of(Component.translatable("aetheris.mods.all"), Section.ALL),
			MenuFrame.Item.of(Component.translatable("aetheris.mods.settings"), Section.SETTINGS),
			new MenuFrame.Item(Component.translatable("aetheris.mods.updates"), Section.UPDATES, anyOutdated ? null : Component.translatable("aetheris.mods.updates.none")));
	}

	private void choose(Section chosenSection) {
		if (chosenSection == section)
			return;
		section = chosenSection;
		scroll = 0;
		List<ModContainer> shown = shown();
		if (shown.stream().noneMatch(mod -> mod.getModId().equals(chosen)) && !shown.isEmpty())
			chooseMod(shown.get(0));
		else
			rebuildWidgets();
	}

	private void chooseMod(ModContainer mod) {
		if (!mod.getModId().equals(chosen)) {
			chosen = mod.getModId();
			paneScroll = 0;
			rebuildWidgets();
		}
		minecraft.getNarrator().sayNow(Component.literal(StringUtil.stripColor(mod.getModInfo().getDisplayName()) + ", " + version(mod.getModInfo())));
	}

	// ---- drawing (NeoForge's screen draws its own list in render; none of it is made here, so this does what the game's base Screen does)

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		frame.background(graphics);
		graphics.fill(paneLeft - 7, frame.contentTop, paneLeft - 6, frame.contentBottom, PANEL_EDGE);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		renderBackground(graphics, mouseX, mouseY, partialTick);
		for (Renderable renderable : renderables)
			renderable.render(graphics, mouseX, mouseY, partialTick);
		Component header = Component.translatable("aetheris.mods.count", all.size());
		frame.titles(graphics, font, getTitle(), header, search.getX());
		Component reason = frame.sidebar(graphics, font, sides(), section, mouseX, mouseY);
		if (reason != null)
			setTooltipForNextRenderPass(font.split(reason, 200));
		List<ModContainer> shown = shown();
		int left = frame.contentLeft, top = frame.contentTop, bottom = frame.contentBottom;
		graphics.enableScissor(left, top, listRight, bottom);
		for (int i = 0; i < shown.size(); i++) {
			int y = top + i * STEP - (int) scroll;
			if (y + CARD < top || y > bottom)
				continue;
			drawCard(graphics, shown.get(i), left, y, listRight, mouseX, mouseY);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, listRight + 3, top, bottom, shown.size() * STEP, scroll);
		if (shown.isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.mods.none"), left + 4, top + 6, SUBTLE, false);
		ModContainer mod = chosenMod();
		if (mod != null)
			drawPane(graphics, mod, mouseX, mouseY);
	}

	/** Where the Config chip of a card sits: its left edge (it ends 6 short of the card's right). */
	private int chipLeft(int right) {
		return right - 6 - font.width(Component.translatable("fml.menu.mods.config")) - 8;
	}

	private void drawCard(GuiGraphics graphics, ModContainer mod, int left, int y, int right, int mouseX, int mouseY) {
		IModInfo info = mod.getModInfo();
		boolean isChosen = mod.getModId().equals(chosen);
		boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + CARD && mouseY >= frame.contentTop && mouseY < frame.contentBottom;
		PlayDraw.card(graphics, left, y, right, y + CARD, isChosen, hovered);
		int textRight = right - 6;
		if (hasSettings(mod)) {
			// Config, on the card itself
			int chipLeft = chipLeft(right);
			boolean overChip = hovered && mouseX >= chipLeft && mouseX < right - 6 && mouseY >= y + 5 && mouseY < y + CARD - 5;
			MenuDraw.buttonFace(graphics, chipLeft, y + 5, right - 6 - chipLeft, CARD - 10, true, overChip, false);
			Component config = Component.translatable("fml.menu.mods.config");
			graphics.drawString(font, config, chipLeft + 4, y + (CARD - 8) / 2, TEXT, false);
			textRight = chipLeft - 6;
		}
		String version = version(info);
		int versionWidth = font.width(version);
		graphics.drawString(font, version, textRight - versionWidth, y + 5, SUBTLE, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(info.getDisplayName()), textRight - versionWidth - 8 - (left + 8)), left + 8, y + 5, TEXT, false);
		String firstLine = description(info).strip().lines().findFirst().orElse("");
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(firstLine), textRight - left - 8), left + 8, y + 17, SUBTLE, false);
		if (outdated(mod))
			PlayDraw.warning(graphics, textRight - versionWidth - 14, y + 5, ACCENT);
	}

	private void drawPane(GuiGraphics graphics, ModContainer mod, int mouseX, int mouseY) {
		IModInfo info = mod.getModInfo();
		int x = paneLeft, width = frame.contentRight - paneLeft, y = frame.contentTop + 2;
		Logo logo = logo(info);
		if (logo.texture() != null) {
			RenderSystem.enableBlend();
			graphics.blitInscribed(logo.texture(), x, y, width, HEADER_LOGO, logo.width(), logo.height(), false, true);
			RenderSystem.disableBlend();
			y += HEADER_LOGO + 6;
		}
		y = PlayDraw.lines(graphics, font, Component.literal(info.getDisplayName()), x, y, width, TEXT, 2);
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(FMLTranslations.parseMessage("fml.menu.mods.info.version", version(info))), width), x, y + 1, SUBTLE, false);
		// under the buttons, the rest of what it says, which scrolls
		List<FormattedCharSequence> lines = paneLines(info, width);
		int top = detailsTop, bottom = frame.contentBottom;
		graphics.enableScissor(x, top, frame.contentRight, bottom);
		int lineY = top - (int) paneScroll;
		for (FormattedCharSequence line : lines) {
			if (line != null && lineY + 10 > top && lineY < bottom)
				graphics.drawString(font, line, x, lineY, TEXT_SOFT, false);
			lineY += line == null ? 6 : 10;
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, frame.contentRight + 3, top, bottom, paneHeight(lines), paneScroll);
	}

	/** The pane's text under the buttons, wrapped to its width; null for a gap. */
	private List<FormattedCharSequence> paneLines(IModInfo info, int width) {
		List<FormattedCharSequence> lines = new ArrayList<>();
		for (Component line : details(info))
			lines.addAll(font.split(line, width));
		lines.add(null);
		lines.addAll(font.split(Component.literal(description(info).replace("\r\n", "\n")), width));
		return lines;
	}

	private static int paneHeight(List<FormattedCharSequence> lines) {
		int height = 0;
		for (FormattedCharSequence line : lines)
			height += line == null ? 6 : 10;
		return height;
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (super.mouseClicked(mouseX, mouseY, button))
			return true;
		if (button != 0)
			return false;
		Object side = frame.clicked(sides(), mouseX, mouseY);
		if (side instanceof Section clicked) {
			playClick();
			choose(clicked);
			return true;
		}
		if (mouseX >= frame.contentLeft && mouseX < listRight && mouseY >= frame.contentTop && mouseY < frame.contentBottom) {
			double at = mouseY - frame.contentTop + scroll;
			int index = (int) (at / STEP);
			List<ModContainer> shown = shown();
			if (index >= 0 && index < shown.size() && at - index * STEP < CARD) {
				ModContainer mod = shown.get(index);
				setFocused(null);
				double inCard = at - index * STEP;
				if (hasSettings(mod) && mouseX >= chipLeft(listRight) && mouseX < listRight - 6 && inCard >= 5 && inCard < CARD - 5) {
					playClick();
					openSettings(mod);
					return true;
				}
				chooseMod(mod);
				return true;
			}
		}
		return false;
	}

	private void playClick() {
		minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= frame.contentLeft && mouseX < listRight && mouseY >= frame.contentTop && mouseY < frame.contentBottom) {
			int most = Math.max(0, shown().size() * STEP - (frame.contentBottom - frame.contentTop));
			scroll = Math.max(0, Math.min(most, scroll - scrollY * STEP));
			return true;
		}
		ModContainer mod = chosenMod();
		if (mod != null && mouseX >= paneLeft && mouseX < frame.contentRight && mouseY >= detailsTop && mouseY < frame.contentBottom) {
			int most = Math.max(0, paneHeight(paneLines(mod.getModInfo(), frame.contentRight - paneLeft)) - (frame.contentBottom - detailsTop));
			paneScroll = Math.max(0, Math.min(most, paneScroll - scrollY * 30));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		boolean typing = getFocused() instanceof EditBox;
		if (key == GLFW.GLFW_KEY_F && hasControlDown()) {
			setFocused(search);
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && !query.isEmpty()) {
			search.setValue("");
			return true;
		}
		if (!typing && (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP)) {
			List<ModContainer> shown = shown();
			if (!shown.isEmpty()) {
				int at = 0;
				for (int i = 0; i < shown.size(); i++)
					if (shown.get(i).getModId().equals(chosen))
						at = i + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1);
				at = Math.max(0, Math.min(shown.size() - 1, at));
				chooseMod(shown.get(at));
				int y = at * STEP, shownHeight = frame.contentBottom - frame.contentTop;
				if (y < scroll)
					scroll = y;
				else if (y + CARD > scroll + shownHeight)
					scroll = y + CARD - shownHeight;
				return true;
			}
		}
		if (!typing && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
			ModContainer mod = chosenMod();
			if (mod != null && hasSettings(mod)) {
				openSettings(mod);
				return true;
			}
		}
		return super.keyPressed(key, scanCode, modifiers);
	}

	@Override
	public void onClose() {
		// the logos loaded, let go
		for (Logo logo : logos.values())
			if (logo.texture() != null && !logo.texture().equals(LogoRenderer.MINECRAFT_LOGO))
				minecraft.getTextureManager().release(logo.texture());
		logos.clear();
		minecraft.setScreen(parent);
	}
}
