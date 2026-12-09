package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.menus.Menus;
import com.comedymonkey.aetheris.integration.menus.ModButtons;
import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Aetheris's one Settings screen: the video settings (work list O7) and the game's Options screen with its sub-screens,
 * folded in as groups of sections down the left (modern menus, batch 3). Each row is a dropdown, a checkbox, a slider or a
 * button, with one line saying what it does, greyed with the reason while what it needs is off. A search box finds any row
 * by its name or description. The key binds show a key bound twice as a warning in words on the row; the resource packs
 * are two lists.
 * <p>
 * It is opened in place of the game's Options screen and each of its sub-screens (by integration.menus.Menus), each at its
 * own section, and in place of the game's Video Settings screen whichever menus are chosen; with the game's own menus it
 * shows only the video settings and the Menus switch. It extends the game's Options screen, so that other mods' buttons for
 * that screen reach it: they are shown in a section of their own.
 * <p>
 * What the rows are, and what each needs, is {@link SettingsModel}; the quality slider's positions are
 * {@link QualityPresets}. This class only draws them and takes the mouse and keyboard. Changes take effect as they are
 * made, and are saved as the screen closes; a new language and resource packs are put into effect as it closes, as on the
 * game's own screens.
 */
public final class SettingsScreen extends OptionsScreen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	// (the look, a dark panel over the blurred world with one amber accent, is the menus' kit's: MenuTheme, MenuDraw)
	private static final int ROW = 30, SHORT_ROW = 20, HEADING = 18, NOTE = 14, FEATURE_ROW = 16, POPUP_ITEM = 14, POPUP_MOST = 12;
	private static final int SIDE_ITEM = 16, SIDE_HEAD = 15, MOD_STEP = 24;
	/** The labels of the game's own Options screen (its keys in the game's language file): any other widget on it is a mod's. */
	private static final Set<String> GAMES_KEYS = Set.of("options.title", "options.generic_value", "options.online", "options.skinCustomisation",
		"options.sounds", "options.video", "options.controls", "options.language", "options.chat", "options.resourcepack", "options.accessibility",
		"options.telemetry", "options.credits_and_attribution", "gui.done", "narrator.button.difficulty_lock");

	private final Screen parent;
	private final SettingsModel model = new SettingsModel();
	private final QualityPresets presets = new QualityPresets(model);
	private final ConfigStore store;
	private final int oldMipmaps;
	private final KeyBindRows keys;
	private final PackLists packs;

	private Section section;
	private double scroll, sideScroll;
	/** What the search box holds, lower case and trimmed; empty while not searching. */
	private String query = "";
	// the panel, worked out in init
	private int left, top, right, bottom, sidebarRight, contentLeft, contentRight, contentTop, contentBottom, controlWidth;

	/** The dropdown that is open, where it opens, and the first of its choices shown. */
	private Setting open;
	private int openX, openY, openWidth, openFirst;
	/** The slider being dragged, and its value while it changes nothing until let go. */
	private Setting dragging;
	private int dragValue;
	/** The quality slider's position while it is dragged, -1 when it is not. */
	private int qualityDrag = -1;
	private MenuButton suggest, reset, packFolder;
	private EditBox search;

	/** The screen's own widgets: any other is a mod's. */
	private final Set<AbstractWidget> own = Collections.newSetFromMap(new IdentityHashMap<>());
	/** Buttons other mods add to the game's Options screen, found on the game's screen built out of sight (once). */
	private List<AbstractWidget> outOfSight;
	/** The mods' widgets shown in their section, each with where it lies in the section before scrolling. */
	private final List<AbstractWidget> modWidgets = new ArrayList<>();
	private final Map<AbstractWidget, Integer> modY = new IdentityHashMap<>();
	private final Map<AbstractWidget, int[]> modSize = new IdentityHashMap<>();
	private int modsHeight;

	public SettingsScreen(Screen parent) {
		this(parent, Section.RENDERING);
	}

	public SettingsScreen(Screen parent, Section start) {
		super(parent, Minecraft.getInstance().options);
		this.parent = parent;
		Minecraft minecraft = Minecraft.getInstance();
		this.store = new ConfigStore(minecraft, this);
		this.oldMipmaps = minecraft.options.mipmapLevels().get();
		this.keys = new KeyBindRows(minecraft);
		this.packs = new PackLists(minecraft, this);
		this.section = start;
	}

	@Override
	public Component getTitle() {
		return Component.translatable("aetheris.settings.title");
	}

	// ---- layout

	@Override
	protected void init() {
		own.clear();
		if (!shown(section))
			section = Section.RENDERING;
		int panelWidth = Math.min(width - 16, 620);
		left = (width - panelWidth) / 2;
		right = left + panelWidth;
		top = 8;
		bottom = height - 8;
		sidebarRight = left + Math.max(96, Math.min(140, panelWidth / 4));
		contentLeft = sidebarRight + 10;
		contentRight = right - 10;
		contentTop = top + 26;
		contentBottom = bottom - 30;
		controlWidth = Math.max(96, Math.min(150, (contentRight - contentLeft) * 36 / 100));
		int buttonWidth = Math.min(120, (contentRight - contentLeft - 8) / 2);
		reset = own(addRenderableWidget(new MenuButton(contentRight - buttonWidth * 2 - 8, bottom - 24, buttonWidth, 20,
			Component.translatable("aetheris.settings.resetSection"), pressed -> resetSection())));
		own(addRenderableWidget(new MenuButton(contentRight - buttonWidth, bottom - 24, buttonWidth, 20, CommonComponents.GUI_DONE, pressed -> onClose())));
		int leftButton = Math.max(60, Math.min(buttonWidth, contentRight - buttonWidth * 2 - 16 - contentLeft));
		suggest = own(addRenderableWidget(new MenuButton(contentLeft, bottom - 24, leftButton, 20, Component.translatable("aetheris.settings.suggest"), pressed -> {
			SuggestionScreen window = SuggestionScreen.create(this, store.card());
			if (window != null)
				minecraft.setScreen(window);
		})));
		packFolder = own(addRenderableWidget(new MenuButton(contentLeft, bottom - 24, leftButton, 20, Component.translatable("pack.openFolder"),
			pressed -> packs.openFolder())));
		int searchWidth = Math.max(80, Math.min(150, (contentRight - contentLeft) / 3));
		String before = search == null ? "" : search.getValue();
		search = own(addRenderableWidget(new EditBox(font, contentRight - searchWidth, top + 5, searchWidth, 16, Component.translatable("aetheris.settings.search"))));
		search.setHint(Component.translatable("aetheris.settings.search").withColor(DIM));
		search.setMaxLength(64);
		search.setValue(before);
		search.setResponder(text -> {
			String now = text.trim().toLowerCase(Locale.ROOT);
			if (!now.equals(query)) {
				query = now;
				open = null;
				scroll = 0;
			}
		});
		if (section == Section.RESOURCE_PACKS)
			packs.refresh();
		clampScroll();
	}

	@Override
	protected void repositionElements() {
		// (the game's Options screen only moves its layout; this screen lays itself out again, as at first)
		rebuildWidgets();
	}

	private <W extends AbstractWidget> W own(W widget) {
		own.add(widget);
		return widget;
	}

	/** Whether a section is in the sidebar now. */
	private boolean shown(Section each) {
		if (!Menus.on() && !each.shownWithTheGamesMenus())
			return false;
		if (each == Section.MOD_BUTTONS)
			return !modWidgets.isEmpty();
		// (a section none of whose rows is shown now is not in the sidebar: Ray Tracing, in Aetheris - OpenGL)
		for (Setting setting : model.in(each))
			if (setting.shown(store))
				return true;
		return false;
	}

	private boolean searching() {
		return !query.isEmpty();
	}

	/**
	 * One thing drawn in the right pane: a heading (a group's, a key category's, or in a search a section's, which
	 * {@code jump} goes to), a line of note, or a row ({@code item} the key or the language for those rows).
	 */
	private record Placed(Setting setting, Component heading, Section jump, Component note, Object item, int y, int height) {}

	/** What the pane shows now, where each thing lies before scrolling. */
	private List<Placed> placed() {
		List<Placed> list = new ArrayList<>();
		int[] y = {0};
		if (!searching()) {
			addSection(list, y, section, false);
			return list;
		}
		// a search: the rows that match, under the name of the section each is in
		for (Section each : Section.values()) {
			if (!shown(each) || each == Section.RESOURCE_PACKS || each == Section.MOD_BUTTONS)
				continue;
			List<Placed> rows = new ArrayList<>();
			int[] at = {y[0] + HEADING};
			addSection(rows, at, each, true);
			if (rows.isEmpty())
				continue;
			list.add(new Placed(null, Component.translatable("aetheris.settings.sectionGroup." + each.group.key).append(" · ")
				.append(Component.translatable("aetheris.settings.section." + each.key)), each, null, null, y[0], HEADING));
			list.addAll(rows);
			y[0] = at[0];
		}
		return list;
	}

	/** Adds a section's things, all of them, or in a search only the rows that match (without the section's own headings). */
	private void addSection(List<Placed> list, int[] y, Section each, boolean matching) {
		if (!matching) {
			String intro = switch (each) {
				case KEY_BINDS -> "aetheris.settings.keys.intro";
				case LANGUAGE -> "options.languageWarning";
				case MOD_BUTTONS -> "aetheris.settings.modButtons.intro";
				default -> null;
			};
			if (intro != null) {
				list.add(new Placed(null, null, null, Component.translatable(intro), null, y[0], NOTE));
				y[0] += NOTE;
			}
		}
		String group = null;
		for (Setting setting : model.in(each)) {
			if (!setting.shown(store) || setting.kind == Setting.Kind.PACKS || setting.kind == Setting.Kind.MOD_BUTTONS)
				continue;
			// (a row shown in two sections, as Accessibility gathers some, is found once, in its own)
			if (matching && setting.section != each)
				continue;
			switch (setting.kind) {
				case KEYS -> {
					for (KeyBindRows.Entry entry : keys.entries()) {
						if (entry.key() == null) {
							if (!matching) {
								list.add(new Placed(null, entry.heading(), null, null, null, y[0], HEADING));
								y[0] += HEADING;
							}
							continue;
						}
						if (matching && !matches(Component.translatable(entry.key().getName()).getString(), entry.key().getTranslatedKeyMessage().getString()))
							continue;
						int height = keyHeight(entry.key());
						list.add(new Placed(setting, null, null, null, entry.key(), y[0], height));
						y[0] += height;
					}
				}
				case LANGUAGES -> {
					for (SettingStore.Language language : store.languages()) {
						if (matching && !matches(language.name(), language.region(), language.code()))
							continue;
						list.add(new Placed(setting, null, null, null, language, y[0], SHORT_ROW));
						y[0] += SHORT_ROW;
					}
				}
				default -> {
					if (matching && !matches(setting))
						continue;
					if (!matching && setting.group() != null && !setting.group().equals(group)) {
						list.add(new Placed(null, Component.translatable("aetheris.settings.group." + setting.group()), null, null, null, y[0], HEADING));
						y[0] += HEADING;
					}
					group = setting.group();
					int height = switch (setting.kind) {
						case QUALITY -> 50;
						case FEATURES -> HEADING + featureRows() * FEATURE_ROW + 6;
						default -> ROW;
					};
					list.add(new Placed(setting, null, null, null, null, y[0], height));
					y[0] += height;
				}
			}
		}
	}

	/** Whether a row matches the search: every word of it is in the row's name or description. */
	private boolean matches(Setting setting) {
		if (setting.kind == Setting.Kind.FEATURES) {
			List<String> names = new ArrayList<>();
			names.add(Component.translatable("aetheris.settings.features").getString());
			for (QualityPresets.Feature feature : QualityPresets.FEATURES)
				names.add(Component.translatable("aetheris.settings." + feature.row()).getString());
			return matches(names.toArray(String[]::new));
		}
		return matches(Component.translatable(setting.nameKey()).getString(), Component.translatable(setting.descriptionKey()).getString());
	}

	private boolean matches(String... texts) {
		return SettingsSearch.matches(query, texts);
	}

	private int keyHeight(KeyMapping key) {
		return !keys.clashes(key).isEmpty() || !key.isDefault() ? ROW : SHORT_ROW;
	}

	private int featureColumns() {
		return contentRight - contentLeft >= 300 ? 2 : 1;
	}

	private int featureRows() {
		return (QualityPresets.FEATURES.size() + featureColumns() - 1) / featureColumns();
	}

	private int contentHeight() {
		if (!searching() && section == Section.MOD_BUTTONS)
			return modsHeight + NOTE;
		List<Placed> list = placed();
		return list.isEmpty() ? 0 : list.get(list.size() - 1).y() + list.get(list.size() - 1).height();
	}

	private void clampScroll() {
		scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight() - (contentBottom - contentTop))));
	}

	private int rowTop(Placed placed) {
		return contentTop + placed.y() - (int) scroll;
	}

	// ---- the sidebar

	/** One line of the sidebar: a group's heading (section null) or a section. */
	private record Side(SectionGroup group, Section section, int y, int height) {}

	private List<Side> sides() {
		List<Side> list = new ArrayList<>();
		int y = 0;
		SectionGroup group = null;
		for (Section each : Section.values()) {
			if (!shown(each))
				continue;
			if (each.group != group) {
				group = each.group;
				list.add(new Side(group, null, y, SIDE_HEAD));
				y += SIDE_HEAD;
			}
			list.add(new Side(group, each, y, SIDE_ITEM));
			y += SIDE_ITEM;
		}
		return list;
	}

	private int sideHeight() {
		List<Side> list = sides();
		return list.isEmpty() ? 0 : list.get(list.size() - 1).y() + list.get(list.size() - 1).height();
	}

	private void clampSideScroll() {
		sideScroll = Math.max(0, Math.min(sideScroll, Math.max(0, sideHeight() - (bottom - 6 - contentTop))));
	}

	/** Scrolls the sidebar so the section chosen is in sight. */
	private void showInSidebar(Section shown) {
		for (Side side : sides())
			if (side.section() == shown) {
				int visible = bottom - 6 - contentTop;
				if (side.y() < sideScroll)
					sideScroll = Math.max(0, side.y() - SIDE_HEAD);
				else if (side.y() + side.height() > sideScroll + visible)
					sideScroll = side.y() + side.height() - visible;
			}
		clampSideScroll();
	}

	// ---- drawing

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		MenuDraw.panel(graphics, left, top, right, bottom);
		graphics.fill(left, top, sidebarRight, bottom, SIDEBAR);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		suggest.visible = !searching() && section == Section.RENDERING && !store.card().name().isEmpty();
		packFolder.visible = !searching() && section == Section.RESOURCE_PACKS;
		reset.visible = !searching() && resettable(section);
		placeModWidgets();
		super.render(graphics, mouseX, mouseY, partialTick);
		boolean popupHovered = open != null && popupIndexAt(mouseX, mouseY) != Integer.MIN_VALUE;
		int pointerX = popupHovered ? -1 : mouseX, pointerY = popupHovered ? -1 : mouseY;
		drawHeader(graphics);
		drawSections(graphics, pointerX, pointerY);
		if (!searching() && section == Section.RESOURCE_PACKS)
			packs.draw(graphics, font, contentLeft, contentTop, contentRight, contentBottom, pointerX, pointerY);
		else {
			graphics.enableScissor(contentLeft - 4, contentTop, contentRight + 4, contentBottom);
			List<Placed> list = placed();
			for (Placed placed : list) {
				int y = rowTop(placed);
				if (y + placed.height() < contentTop || y > contentBottom)
					continue;
				if (placed.note() != null)
					graphics.drawString(font, MenuDraw.ellipsis(font, placed.note(), contentRight - contentLeft), contentLeft, y + 3, SUBTLE, false);
				else if (placed.setting() == null)
					drawHeading(graphics, placed.heading(), y);
				else if (placed.item() instanceof KeyMapping key)
					drawKey(graphics, key, y, placed.height(), pointerX, pointerY);
				else if (placed.item() instanceof SettingStore.Language language)
					drawLanguage(graphics, language, y, pointerX, pointerY);
				else
					drawRow(graphics, placed.setting(), y, placed.height(), pointerX, pointerY);
			}
			if (searching() && list.isEmpty())
				graphics.drawString(font, Component.translatable("aetheris.settings.search.none"), contentLeft, contentTop + 6, SUBTLE, false);
			graphics.disableScissor();
			MenuDraw.scrollBar(graphics, right - 5, contentTop, contentBottom, contentHeight(), scroll);
		}
		if (open != null)
			drawPopup(graphics, mouseX, mouseY);
	}

	/** Whether Reset section has anything to put back in the section. */
	private boolean resettable(Section each) {
		for (Setting setting : model.in(each))
			if (setting.shown(store) && (setting.kind == Setting.Kind.CHOICE || setting.kind == Setting.Kind.TOGGLE || setting.kind == Setting.Kind.SLIDER
				|| setting.kind == Setting.Kind.KEYS))
				return true;
		return false;
	}

	private void drawHeader(GuiGraphics graphics) {
		Component title = getTitle();
		graphics.drawString(font, title, contentLeft, top + 9, TEXT, false);
		int summaryLeft = contentLeft + font.width(title) + 10, summaryRight = search.getX() - 8;
		if (summaryRight - summaryLeft > 30)
			graphics.drawString(font, MenuDraw.ellipsis(font, summary(), summaryRight - summaryLeft), summaryLeft, top + 9, SUBTLE, false);
		graphics.fill(contentLeft, contentTop - 5, contentRight, contentTop - 4, PANEL_EDGE);
	}

	/** The header's summary of the main settings, such as "Aetheris · High · DLSS Quality". */
	private Component summary() {
		if (!store.get(AetherisConfig.ENABLED))
			return Component.translatable("aetheris.settings.choice.vanilla");
		Component quality = component(presets.badge(store));
		Setting upscaler = model.byId("upscaler");
		int chosen = upscaler.value(store);
		if (chosen == 0)
			return Component.translatable("aetheris.settings.summary", quality);
		Setting scale = model.byId("upscalerQuality");
		int step = scale.value(store);
		Component upscaling = Component.translatable("aetheris.settings.summary.upscaler", component(upscaler.choices(store).get(chosen)),
			step < 0 ? Component.translatable("aetheris.settings.custom")
				: Component.translatable("aetheris.settings.choice." + SettingsModel.scaleName((store.get(AetherisConfig.DLSS) ? SettingsModel.DLSS_SCALES : SettingsModel.AETHERIS_SCALES)[step], store.get(AetherisConfig.DLSS))));
		return Component.translatable("aetheris.settings.summary.upscaled", quality, upscaling);
	}

	private void drawSections(GuiGraphics graphics, int mouseX, int mouseY) {
		// the screen's own title, as a window's (the owner, 2026-12-04)
		graphics.drawString(font, MenuDraw.ellipsis(font, getTitle(), sidebarRight - left - 14), left + 10, top + 9, ACCENT, false);
		boolean vanilla = !store.get(AetherisConfig.ENABLED);
		graphics.enableScissor(left, contentTop, sidebarRight, bottom - 6);
		for (Side side : sides()) {
			int y = contentTop + side.y() - (int) sideScroll;
			if (y + side.height() < contentTop || y > bottom)
				continue;
			if (side.section() == null) {
				graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.settings.sectionGroup." + side.group().key), sidebarRight - left - 14),
					left + 8, y + 5, SUBTLE, false);
				continue;
			}
			Section each = side.section();
			boolean chosen = each == section && !searching();
			boolean hovered = mouseX >= left && mouseX < sidebarRight && mouseY >= y && mouseY < y + SIDE_ITEM && mouseY >= contentTop && mouseY < bottom - 6;
			if (chosen) {
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, SELECTED);
				graphics.fill(left, y, left + 2, y + SIDE_ITEM, ACCENT);
			} else if (hovered)
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, HOVER);
			int colour = each.engine && vanilla ? DIM : chosen ? TEXT : TEXT_SIDE;
			graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.settings.section." + each.key), sidebarRight - left - 22),
				left + 14, y + 4, colour, false);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, sidebarRight - 3, contentTop, bottom - 6, sideHeight(), sideScroll);
	}

	private void drawHeading(GuiGraphics graphics, Component text, int y) {
		MenuDraw.heading(graphics, font, text, contentLeft, y, contentRight);
	}

	private boolean over(int mouseX, int mouseY, int y, int height) {
		return mouseX >= contentLeft - 4 && mouseX < contentRight + 4 && mouseY >= y && mouseY < y + height && mouseY >= contentTop && mouseY < contentBottom;
	}

	private void drawRow(GuiGraphics graphics, Setting setting, int y, int height, int mouseX, int mouseY) {
		Text gate = setting.gate(store);
		boolean hovered = over(mouseX, mouseY, y, height);
		if (hovered && setting.kind != Setting.Kind.FEATURES)
			graphics.fill(contentLeft - 4, y, contentRight + 4, y + height, HOVER);
		switch (setting.kind) {
			case QUALITY -> drawQuality(graphics, setting, gate, y, mouseX, mouseY);
			case FEATURES -> drawFeatures(graphics, gate, y, mouseX, mouseY);
			default -> {
				int textWidth = contentRight - contentLeft - controlWidth - 10;
				graphics.drawString(font, ellipsis(Component.translatable(setting.nameKey()), textWidth), contentLeft, y + 5, gate == null ? TEXT : DIM, false);
				if (gate == null)
					graphics.drawString(font, ellipsis(Component.translatable(setting.descriptionKey()), textWidth), contentLeft, y + 17, SUBTLE, false);
				else {
					MenuDraw.lock(graphics, contentLeft, y + 17, REASON);
					graphics.drawString(font, ellipsis(component(gate), textWidth - 10), contentLeft + 10, y + 17, REASON, false);
				}
				int x = contentRight - controlWidth, controlY = y + (ROW - 18) / 2;
				boolean overControl = hovered && mouseX >= x && mouseX < contentRight && mouseY >= controlY && mouseY < controlY + 18;
				switch (setting.kind) {
					case CHOICE -> drawDropdown(graphics, setting, x, controlY, gate != null, overControl);
					case TOGGLE -> MenuDraw.checkbox(graphics, contentRight - 14, y + (ROW - 12) / 2, setting.value(store) != 0, gate != null, overControl);
					case ACTION -> MenuDraw.button(graphics, font, x, controlY, controlWidth, 18, Component.translatable("aetheris.settings.open"), gate == null, overControl,
						false);
					default -> drawSlider(graphics, setting, x, controlY, gate != null, overControl);
				}
				if (hovered && !overControl)
					setTooltipForNextRenderPass(font.split(gate == null ? Component.translatable(setting.descriptionKey())
						: Component.translatable(setting.descriptionKey()).copy().append("\n\n").append(component(gate)), 260));
			}
		}
	}

	private void drawKey(GuiGraphics graphics, KeyMapping key, int y, int height, int mouseX, int mouseY) {
		boolean hovered = over(mouseX, mouseY, y, height);
		if (hovered)
			graphics.fill(contentLeft - 4, y, contentRight + 4, y + height, HOVER);
		int textWidth = contentRight - contentLeft - controlWidth - 10;
		graphics.drawString(font, ellipsis(Component.translatable(key.getName()), textWidth), contentLeft, y + 6, TEXT, false);
		Text clash = KeyClash.words(keys.clashes(key));
		if (clash != null) {
			warning(graphics, contentLeft, y + 17);
			graphics.drawString(font, ellipsis(component(clash), textWidth - 10), contentLeft + 10, y + 17, REASON, false);
		} else if (!key.isDefault())
			graphics.drawString(font, ellipsis(Component.translatable("aetheris.settings.keys.default", defaultKey(key)), textWidth), contentLeft, y + 17, SUBTLE, false);
		int x = contentRight - controlWidth, controlY = y + (SHORT_ROW - 18) / 2 + (height > SHORT_ROW ? 4 : 0);
		boolean overControl = hovered && mouseX >= x && mouseY >= controlY && mouseY < controlY + 18;
		boolean capturing = keys.capturing == key;
		int edge = capturing ? ACCENT : clash != null ? REASON : overControl ? CONTROL_HOVER : CONTROL_EDGE;
		graphics.fill(x, controlY, x + controlWidth, controlY + 18, edge);
		graphics.fill(x + 1, controlY + 1, x + controlWidth - 1, controlY + 17, CONTROL);
		Component shown = ellipsis(keys.shown(key), controlWidth - 8);
		graphics.drawString(font, shown, x + (controlWidth - font.width(shown)) / 2, controlY + 5, capturing ? ACCENT : TEXT, false);
		if (overControl && !capturing)
			setTooltipForNextRenderPass(font.split(Component.translatable("aetheris.settings.keys.tip", defaultKey(key)), 240));
	}

	private static Component defaultKey(KeyMapping key) {
		return key.getDefaultKey().getDisplayName();
	}

	/** A small warning triangle, its top at y. */
	private static void warning(GuiGraphics graphics, int x, int y) {
		for (int row = 0; row < 7; row++) {
			int half = row / 2;
			graphics.fill(x + 3 - half, y + row, x + 4 + half, y + row + 1, REASON);
		}
	}

	private void drawLanguage(GuiGraphics graphics, SettingStore.Language language, int y, int mouseX, int mouseY) {
		boolean hovered = over(mouseX, mouseY, y, SHORT_ROW), chosen = language.code().equals(store.language());
		if (chosen)
			graphics.fill(contentLeft - 4, y, contentRight + 4, y + SHORT_ROW, SELECTED);
		else if (hovered)
			graphics.fill(contentLeft - 4, y, contentRight + 4, y + SHORT_ROW, HOVER);
		Component name = Component.literal(language.name());
		graphics.drawString(font, name, contentLeft, y + 6, chosen ? ACCENT : TEXT, false);
		graphics.drawString(font, ellipsis(Component.literal(language.region()), contentRight - contentLeft - font.width(name) - 90), contentLeft + font.width(name) + 8, y + 6,
			SUBTLE, false);
		if (chosen) {
			Component inUse = Component.translatable("aetheris.settings.language.chosen");
			graphics.drawString(font, inUse, contentRight - font.width(inUse), y + 6, ACCENT, false);
		}
	}

	private void drawDropdown(GuiGraphics graphics, Setting setting, int x, int y, boolean greyed, boolean hovered) {
		graphics.fill(x, y, x + controlWidth, y + 18, hovered && !greyed || open == setting ? CONTROL_HOVER : CONTROL_EDGE);
		graphics.fill(x + 1, y + 1, x + controlWidth - 1, y + 17, CONTROL);
		int chosen = setting.value(store);
		List<Text> choices = setting.choices(store);
		Component label = chosen >= 0 && chosen < choices.size() ? component(choices.get(chosen)) : component(setting.customText(store));
		graphics.drawString(font, ellipsis(label, controlWidth - 22), x + 6, y + 5, greyed ? DIM : TEXT, false);
		MenuDraw.chevron(graphics, x + controlWidth - 12, y + 7, greyed ? DIM : SUBTLE);
	}

	private void drawSlider(GuiGraphics graphics, Setting setting, int x, int y, boolean greyed, boolean hovered) {
		int value = dragging == setting ? dragValue : setting.value(store);
		Component shown = component(setting.valueText(value));
		int textWidth = 44, trackLeft = x, trackRight = x + controlWidth - textWidth - 4;
		double share = (value - setting.min()) / (double) Math.max(1, setting.max() - setting.min());
		int knob = trackLeft + (int) Math.round(Math.max(0, Math.min(1, share)) * (trackRight - trackLeft));
		graphics.fill(trackLeft, y + 8, trackRight, y + 10, CONTROL_EDGE);
		graphics.fill(trackLeft, y + 8, knob, y + 10, greyed ? DIM : ACCENT);
		graphics.fill(knob - 2, y + 3, knob + 3, y + 15, greyed ? DIM : hovered || dragging == setting ? 0xFFFFFFFF : 0xFFD8D8D8);
		graphics.drawString(font, shown, contentRight - font.width(shown), y + 5, greyed ? DIM : TEXT, false);
	}

	private void drawQuality(GuiGraphics graphics, Setting setting, Text gate, int y, int mouseX, int mouseY) {
		graphics.drawString(font, Component.translatable(setting.nameKey()), contentLeft, y + 5, gate == null ? TEXT : DIM, false);
		Component badge = component(presets.badge(store));
		graphics.drawString(font, badge, contentRight - font.width(badge), y + 5, gate == null ? ACCENT : DIM, false);
		int count = QualityPresets.NAMES.size(), current = qualityDrag >= 0 ? qualityDrag : presets.current(store);
		int trackLeft = contentLeft + 12, trackRight = contentRight - 12, trackY = y + 22;
		graphics.fill(trackLeft, trackY, trackRight, trackY + 2, CONTROL_EDGE);
		if (current >= 0)
			graphics.fill(trackLeft, trackY, qualityX(current), trackY + 2, gate == null ? ACCENT : DIM);
		for (int position = 0; position < count; position++) {
			int x = qualityX(position);
			boolean greyed = gate != null || presets.gate(store, position) != null;
			int colour = greyed ? DIM : position == current ? ACCENT : TEXT_SIDE;
			graphics.fill(x - 2, trackY - 3, x + 2, trackY + 5, position == current && !greyed ? ACCENT : greyed ? DIM : CONTROL_HOVER);
			Component name = Component.translatable("aetheris.settings.quality.short." + QualityPresets.NAMES.get(position));
			// (centred under its notch, but kept inside the pane at the two ends)
			int nameX = Math.max(contentLeft, Math.min(contentRight - font.width(name), x - font.width(name) / 2));
			graphics.drawString(font, name, nameX, trackY + 10, colour, false);
			if (Math.abs(mouseX - x) < 12 && mouseY >= trackY - 6 && mouseY < trackY + 20) {
				Text reason = gate != null ? gate : presets.gate(store, position);
				Component tip = Component.translatable("aetheris.settings.quality." + QualityPresets.NAMES.get(position) + ".desc");
				setTooltipForNextRenderPass(font.split(reason == null ? tip : tip.copy().append("\n\n").append(component(reason)), 240));
			}
		}
		if (current >= 0 && gate == null) {
			int x = qualityX(current);
			graphics.fill(x - 3, trackY - 5, x + 4, trackY + 7, 0xFFFFFFFF);
		}
	}

	private int qualityX(int position) {
		int trackLeft = contentLeft + 12, trackRight = contentRight - 12;
		return trackLeft + (trackRight - trackLeft) * position / (QualityPresets.NAMES.size() - 1);
	}

	private void drawFeatures(GuiGraphics graphics, Text gate, int y, int mouseX, int mouseY) {
		drawHeading(graphics, Component.translatable("aetheris.settings.features"), y);
		int columns = featureColumns(), columnWidth = (contentRight - contentLeft) / columns;
		for (int i = 0; i < QualityPresets.FEATURES.size(); i++) {
			QualityPresets.Feature feature = QualityPresets.FEATURES.get(i);
			int x = contentLeft + i % columns * columnWidth, rowY = y + HEADING + i / columns * FEATURE_ROW;
			Text reason = gate != null ? gate : presets.gate(store, feature);
			boolean hovered = mouseX >= x && mouseX < x + columnWidth - 6 && mouseY >= rowY && mouseY < rowY + FEATURE_ROW && mouseY >= contentTop
				&& mouseY < contentBottom;
			if (hovered)
				graphics.fill(x - 2, rowY, x + columnWidth - 6, rowY + FEATURE_ROW, HOVER);
			MenuDraw.checkbox(graphics, x, rowY + 2, presets.on(store, feature), reason != null, hovered);
			Component cost = Component.translatable("aetheris.settings.cost." + feature.cost());
			int costWidth = font.width(cost) + 6, costX = x + columnWidth - 8 - costWidth;
			graphics.drawString(font, ellipsis(Component.translatable("aetheris.settings." + feature.row()), costX - x - 22), x + 18, rowY + 4,
				reason == null ? TEXT : DIM, false);
			int chip = switch (feature.cost()) {
				case "low" -> 0xFF2F5A3B;
				case "medium" -> 0xFF6A5222;
				default -> 0xFF6E2F2A;
			};
			graphics.fill(costX, rowY + 2, costX + costWidth, rowY + 14, reason == null ? chip : 0xFF2A2C32);
			graphics.drawString(font, cost, costX + 3, rowY + 4, reason == null ? 0xFFE8E8E8 : DIM, false);
			if (hovered) {
				Component tip = Component.translatable("aetheris.settings." + feature.row() + ".desc");
				setTooltipForNextRenderPass(font.split(reason == null ? tip : tip.copy().append("\n\n").append(component(reason)), 240));
			}
		}
	}

	private void drawPopup(GuiGraphics graphics, int mouseX, int mouseY) {
		List<Text> choices = open.choices(store);
		int shown = Math.min(POPUP_MOST, choices.size()), height = shown * POPUP_ITEM + 4;
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 300);
		graphics.fill(openX - 1, openY - 1, openX + openWidth + 1, openY + height + 1, CONTROL_HOVER);
		graphics.fill(openX, openY, openX + openWidth, openY + height, POPUP);
		int chosen = open.value(store), hovered = popupIndexAt(mouseX, mouseY);
		for (int row = 0; row < shown; row++) {
			int index = openFirst + row, y = openY + 2 + row * POPUP_ITEM;
			Text reason = open.choiceGate(store, index);
			if (index == hovered && reason == null)
				graphics.fill(openX + 1, y, openX + openWidth - 1, y + POPUP_ITEM, POPUP_HOVER);
			int colour = reason != null ? DIM : index == chosen ? ACCENT : TEXT;
			graphics.drawString(font, ellipsis(component(choices.get(index)), openWidth - 12), openX + 6, y + 3, colour, false);
			if (index == hovered && reason != null)
				setTooltipForNextRenderPass(font.split(component(reason), 220));
		}
		if (choices.size() > shown) {
			int barHeight = Math.max(8, height * shown / choices.size()), barTop = openY + (height - barHeight) * openFirst / (choices.size() - shown);
			graphics.fill(openX + openWidth - 3, barTop, openX + openWidth - 1, barTop + barHeight, 0x80FFFFFF);
		}
		graphics.pose().popPose();
	}

	/** The choice of the open dropdown under the pointer; -1 inside it but on none, MIN_VALUE outside it. */
	private int popupIndexAt(double mouseX, double mouseY) {
		List<Text> choices = open.choices(store);
		int shown = Math.min(POPUP_MOST, choices.size()), height = shown * POPUP_ITEM + 4;
		if (mouseX < openX || mouseX >= openX + openWidth || mouseY < openY || mouseY >= openY + height)
			return Integer.MIN_VALUE;
		int row = (int) (mouseY - openY - 2) / POPUP_ITEM;
		return row >= 0 && row < shown ? openFirst + row : -1;
	}

	// ---- other mods' buttons

	/**
	 * Once every mod has added its widgets to the screen as it is laid out (integration.menus.Menus.onInitPost): the
	 * widgets the mods' listeners added here, and those a mod adds to the game's Options screen some other way (found by
	 * building the game's screen out of sight, once), are given places in their section, each shown once.
	 */
	public void arrangeModButtons() {
		if (outOfSight == null)
			try {
				outOfSight = ModButtons.of(new OptionsScreen(null, minecraft.options), GAMES_KEYS);
			} catch (RuntimeException | LinkageError e) {
				outOfSight = List.of();
				LOGGER.warn("Could not look for other mods' buttons on the game's Options screen", e);
			}
		modWidgets.clear();
		modY.clear();
		Set<String> seen = new HashSet<>();
		Set<AbstractWidget> found = Collections.newSetFromMap(new IdentityHashMap<>());
		found.addAll(outOfSight);
		for (GuiEventListener child : List.copyOf(children()))
			if (child instanceof AbstractWidget widget && !own.contains(widget) && !found.contains(widget) && seen.add(key(widget)))
				modWidgets.add(widget);
		for (AbstractWidget widget : outOfSight)
			if (seen.add(key(widget))) {
				modWidgets.add(widget);
				if (!children().contains(widget))
					addRenderableWidget(widget);
			}
		int y = NOTE, across = 0, width = contentRight - contentLeft;
		for (AbstractWidget widget : modWidgets) {
			int[] size = modSize.computeIfAbsent(widget, w -> new int[] {w.getWidth(), w.getHeight()});
			if (widget instanceof StringWidget heading) {
				if (across > 0) {
					y += MOD_STEP;
					across = 0;
				}
				heading.alignLeft();
				heading.setColor(SUBTLE);
				heading.setWidth(width);
				heading.setHeight(9);
				modY.put(widget, y + 2);
				y += 14;
			} else if (size[0] <= 24) {
				// (an icon button, a mod's logo or a gear: kept at its size, side by side)
				if (across > 0 && across + size[0] > width) {
					y += MOD_STEP;
					across = 0;
				}
				widget.setWidth(size[0]);
				widget.setHeight(Math.min(size[1], 20));
				modY.put(widget, y);
				widget.setX(contentLeft + across);
				across += size[0] + 4;
			} else {
				if (across > 0) {
					y += MOD_STEP;
					across = 0;
				}
				widget.setWidth(Math.min(width, 240));
				widget.setHeight(20);
				modY.put(widget, y);
				y += MOD_STEP;
			}
		}
		modsHeight = y + (across > 0 ? MOD_STEP : 0) - NOTE;
		if (!shown(section))
			section = Section.RENDERING;
	}

	private static String key(AbstractWidget widget) {
		return widget.getClass().getName() + "|" + widget.getMessage().getString();
	}

	/** Puts the mods' widgets where their section shows them, scrolled, and out of sight while it is not shown. */
	private void placeModWidgets() {
		boolean here = !searching() && section == Section.MOD_BUTTONS;
		for (AbstractWidget widget : modWidgets) {
			Integer y = modY.get(widget);
			if (y == null)
				continue;
			int at = contentTop + y - (int) scroll;
			if (!(widget instanceof StringWidget) && modSize.get(widget)[0] > 24)
				widget.setX(contentLeft);
			else if (widget instanceof StringWidget)
				widget.setX(contentLeft);
			widget.setY(at);
			widget.visible = here && at >= contentTop && at + widget.getHeight() <= contentBottom;
		}
	}

	// ---- the mouse and keyboard

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (keys.capturing != null)
			return keys.mouseClicked(button);
		if (open != null) {
			int index = popupIndexAt(mouseX, mouseY);
			if (index >= 0 && open.choiceGate(store, index) == null) {
				Setting chosen = open;
				open = null;
				chosen.choose(store, index);
				clampScroll();
			} else if (index == Integer.MIN_VALUE)
				open = null;
			return true;
		}
		if (super.mouseClicked(mouseX, mouseY, button))
			return true;
		if (search.isFocused() && !search.isMouseOver(mouseX, mouseY))
			search.setFocused(false);
		// a section
		if (mouseX >= left && mouseX < sidebarRight && mouseY >= contentTop && mouseY < bottom - 6) {
			for (Side side : sides()) {
				int y = contentTop + side.y() - (int) sideScroll;
				if (side.section() != null && mouseY >= y && mouseY < y + side.height()) {
					showSection(side.section());
					return true;
				}
			}
			return true;
		}
		if (!searching() && section == Section.RESOURCE_PACKS)
			return packs.click(mouseX, mouseY);
		if (mouseY < contentTop || mouseY >= contentBottom)
			return false;
		for (Placed placed : placed()) {
			int y = rowTop(placed);
			if (mouseY < y || mouseY >= y + placed.height())
				continue;
			if (placed.jump() != null) {
				showSection(placed.jump());
				return true;
			}
			if (placed.setting() == null)
				return true;
			if (placed.item() instanceof KeyMapping key) {
				if (mouseX >= contentRight - controlWidth) {
					if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT)
						keys.reset(key);
					else if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT)
						keys.capture(key);
				}
				return true;
			}
			if (placed.item() instanceof SettingStore.Language language) {
				store.setLanguage(language.code());
				return true;
			}
			if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT)
				return false;
			Setting setting = placed.setting();
			if (setting.gate(store) != null)
				return true;
			switch (setting.kind) {
				case QUALITY -> {
					int position = qualityAt(mouseX);
					if (mouseY >= y + 12 && presets.gate(store, position) == null)
						qualityDrag = position;
				}
				case FEATURES -> clickFeature(mouseX, mouseY, y);
				case TOGGLE -> setting.choose(store, setting.value(store) == 0 ? 1 : 0);
				case CHOICE -> {
					if (mouseX >= contentRight - controlWidth)
						openDropdown(setting, y);
				}
				case ACTION -> {
					if (mouseX >= contentRight - controlWidth)
						setting.act(store);
				}
				case SLIDER -> {
					if (mouseX >= contentRight - controlWidth - 2) {
						dragging = setting;
						dragTo(mouseX);
					}
				}
				default -> {}
			}
			clampScroll();
			return true;
		}
		return false;
	}

	private void clickFeature(double mouseX, double mouseY, int y) {
		int columns = featureColumns(), columnWidth = (contentRight - contentLeft) / columns;
		int row = (int) (mouseY - y - HEADING) / FEATURE_ROW, column = (int) (mouseX - contentLeft) / columnWidth;
		if (mouseY < y + HEADING || column < 0 || column >= columns)
			return;
		int index = row * columns + column;
		if (index >= QualityPresets.FEATURES.size())
			return;
		QualityPresets.Feature feature = QualityPresets.FEATURES.get(index);
		if (presets.gate(store, feature) == null)
			presets.tick(store, feature, !presets.on(store, feature));
	}

	private int qualityAt(double mouseX) {
		int best = 0;
		for (int position = 1; position < QualityPresets.NAMES.size(); position++)
			if (Math.abs(mouseX - qualityX(position)) < Math.abs(mouseX - qualityX(best)))
				best = position;
		return best;
	}

	private void openDropdown(Setting setting, int rowY) {
		List<Text> choices = setting.choices(store);
		if (choices.isEmpty())
			return;
		open = setting;
		openWidth = controlWidth;
		for (Text choice : choices)
			openWidth = Math.max(openWidth, font.width(component(choice)) + 16);
		openWidth = Math.min(openWidth, contentRight - contentLeft);
		openX = contentRight - openWidth;
		int shown = Math.min(POPUP_MOST, choices.size()), height = shown * POPUP_ITEM + 4;
		int below = rowY + (ROW - 18) / 2 + 19;
		openY = below + height <= bottom ? below : Math.max(top, rowY + (ROW - 18) / 2 - height - 1);
		int chosen = Math.max(0, setting.value(store));
		openFirst = Math.max(0, Math.min(chosen - shown / 2, choices.size() - shown));
	}

	private void dragTo(double mouseX) {
		int trackLeft = contentRight - controlWidth, trackRight = contentRight - 48;
		double share = Math.max(0, Math.min(1, (mouseX - trackLeft) / Math.max(1, trackRight - trackLeft)));
		int value = dragging.min() + (int) Math.round(share * (dragging.max() - dragging.min()) / dragging.step()) * dragging.step();
		dragValue = Math.min(dragging.max(), value);
		if (!dragging.appliesOnRelease())
			dragging.choose(store, dragValue);
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		if (dragging != null) {
			dragTo(mouseX);
			return true;
		}
		if (qualityDrag >= 0) {
			int position = qualityAt(mouseX);
			if (presets.gate(store, position) == null)
				qualityDrag = position;
			return true;
		}
		return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (dragging != null) {
			// (a slider that changes nothing until let go: the render distance, which rebuilds the world)
			if (dragging.appliesOnRelease())
				dragging.choose(store, dragValue);
			dragging = null;
			return true;
		}
		if (qualityDrag >= 0) {
			presets.apply(store, qualityDrag);
			qualityDrag = -1;
			return true;
		}
		return super.mouseReleased(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (open != null) {
			int count = open.choices(store).size(), shown = Math.min(POPUP_MOST, count);
			openFirst = Math.max(0, Math.min(count - shown, openFirst - (int) Math.signum(scrollY)));
			return true;
		}
		if (mouseX >= left && mouseX < sidebarRight) {
			sideScroll -= scrollY * 16;
			clampSideScroll();
			return true;
		}
		if (!searching() && section == Section.RESOURCE_PACKS && packs.scroll(mouseX, mouseY, scrollY))
			return true;
		if (mouseX >= contentLeft - 4 && mouseX < right) {
			scroll -= scrollY * 16;
			clampScroll();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if (keys.keyPressed(keyCode, scanCode))
			return true;
		if (open != null) {
			if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
				open = null;
				return true;
			}
			int count = open.choices(store).size(), now = open.value(store);
			if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN) {
				int step = keyCode == GLFW.GLFW_KEY_UP ? -1 : 1;
				for (int next = now + step; next >= 0 && next < count; next += step)
					if (open.choiceGate(store, next) == null) {
						open.choose(store, next);
						int shown = Math.min(POPUP_MOST, count);
						openFirst = Math.max(0, Math.min(Math.max(openFirst, next - shown + 1), next));
						break;
					}
				return true;
			}
			if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
				open = null;
				return true;
			}
		}
		// Esc goes back one step: a search is cleared before the screen closes
		if (keyCode == GLFW.GLFW_KEY_ESCAPE && searching()) {
			search.setValue("");
			search.setFocused(false);
			return true;
		}
		if (keyCode == GLFW.GLFW_KEY_F && Screen.hasControlDown()) {
			setFocused(search);
			search.setFocused(true);
			return true;
		}
		if (open == null && (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_PAGE_DOWN)) {
			List<Section> order = new ArrayList<>();
			for (Section each : Section.values())
				if (shown(each))
					order.add(each);
			int index = order.indexOf(section) + (keyCode == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1);
			if (index >= 0 && index < order.size())
				showSection(order.get(index));
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	@Override
	public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
		if (keys.keyReleased(keyCode, scanCode))
			return true;
		return super.keyReleased(keyCode, scanCode, modifiers);
	}

	@Override
	public boolean shouldCloseOnEsc() {
		// (Esc while a key waits for its new key clears that key instead: KeyBindRows)
		return keys.capturing == null;
	}

	// ---- the rest

	/** Shows a section, as clicking it does (and for the development pictures, integration.DevScreenshots). */
	public void showSection(Section shown) {
		open = null;
		keys.capturing = null;
		if (searching())
			search.setValue("");
		section = shown;
		scroll = 0;
		if (shown == Section.RESOURCE_PACKS)
			packs.refresh();
		showInSidebar(shown);
	}

	/** Types into the search box, as a player would (for the development pictures). */
	public void searchFor(String words) {
		search.setValue(words);
	}

	/** Puts every row of the section back to its default. */
	private void resetSection() {
		open = null;
		for (Setting setting : model.in(section)) {
			if (!setting.shown(store))
				continue;
			if (setting.kind == Setting.Kind.KEYS)
				keys.resetAll();
			else if (setting.kind != Setting.Kind.QUALITY && setting.kind != Setting.Kind.FEATURES)
				setting.reset(store);
		}
		if (section == Section.RENDERING)
			store.set(AetherisConfig.QUALITY_PRESET, AetherisConfig.QUALITY_PRESET.getDefault());
		clampScroll();
	}

	@Override
	public void onClose() {
		// as the game's own screen does: a changed fullscreen resolution is applied as it closes
		minecraft.getWindow().changeFullscreenVideoMode();
		// and as the game's language and pack screens do when they are done: the game loads its resources again, once, for either
		boolean language = store.applyLanguage();
		boolean packsChanged = packs.commit();
		if (language && !packsChanged)
			minecraft.reloadResourcePacks();
		minecraft.setScreen(parent);
	}

	@Override
	public void removed() {
		keys.capturing = null;
		// as the game's own screen does when the mipmap setting has changed
		if (minecraft.options.mipmapLevels().get() != oldMipmaps) {
			minecraft.updateMaxMipLevel(minecraft.options.mipmapLevels().get());
			minecraft.delayTextureReload();
		}
		minecraft.options.save();
		AetherisConfig.SPEC.save();
	}

	private Component ellipsis(Component text, int width) {
		return MenuDraw.ellipsis(font, text, width);
	}

	/** The game's words for a Text. */
	public static Component component(Text text) {
		if (text.literal())
			return Component.literal(text.key());
		Object[] args = new Object[text.args().length];
		for (int i = 0; i < args.length; i++)
			args[i] = text.args()[i] instanceof Text inner ? component(inner) : text.args()[i];
		return Component.translatable(text.key(), args);
	}
}
