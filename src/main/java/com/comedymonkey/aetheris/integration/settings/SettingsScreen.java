package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.AetherisConfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * Aetheris's video settings, opened in place of the game's own Video Settings screen, which it replaces entirely (work
 * list O7): sections down the left, their rows on the right, each row a dropdown, a checkbox or a slider with one line
 * saying what it does, greyed with the reason while what it needs is off. The first section holds Rendering mode, the
 * quality slider and the checklist of features under it.
 * <p>
 * What the rows are, and what each needs, is {@link SettingsModel}; the slider's positions are {@link QualityPresets}.
 * This class only draws them and takes the mouse and keyboard. Changes take effect as they are made (the engine reads
 * the config every frame), and are saved as the screen closes.
 */
public final class SettingsScreen extends Screen {
	// the look: a dark panel over the blurred world, one amber accent
	private static final int PANEL = 0xF0121317, PANEL_EDGE = 0xFF2B2E36, SIDEBAR = 0xFF0D0E11, SELECTED = 0xFF22252D, HOVER = 0x18FFFFFF;
	private static final int ACCENT = 0xFFE3A33A, TEXT = 0xFFF2F2F2, SUBTLE = 0xFF8B909A, DIM = 0xFF5D616A, REASON = 0xFFB98E4E;
	private static final int CONTROL = 0xFF1C1E25, CONTROL_EDGE = 0xFF3A3E48, CONTROL_HOVER = 0xFF5D626E;
	private static final int ROW = 30, HEADING = 18, FEATURE_ROW = 16, POPUP_ITEM = 14, POPUP_MOST = 12;

	private final Screen parent;
	private final SettingsModel model = new SettingsModel();
	private final QualityPresets presets = new QualityPresets(model);
	private final SettingStore store;
	private final int oldMipmaps;

	private Section section = Section.RENDERING;
	private double scroll;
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
	/** Suggest for my card, shown in the Rendering section. */
	private Button suggest;

	/**
	 * Swaps the game's video settings screen for this one as it opens, wherever it is opened from (the options screen,
	 * or another mod's button).
	 */
	public static void onOpening(ScreenEvent.Opening event) {
		Screen opening = event.getNewScreen();
		if (opening == null || opening.getClass() != VideoSettingsScreen.class || !AetherisConfig.SPEC.isLoaded())
			return;
		event.setNewScreen(new SettingsScreen(event.getCurrentScreen()));
	}

	public SettingsScreen(Screen parent) {
		super(Component.translatable("aetheris.settings.title"));
		this.parent = parent;
		Minecraft minecraft = Minecraft.getInstance();
		this.store = new ConfigStore(minecraft, this);
		this.oldMipmaps = minecraft.options.mipmapLevels().get();
	}

	// ---- layout

	@Override
	protected void init() {
		int panelWidth = Math.min(width - 16, 600);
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
		addRenderableWidget(Button.builder(Component.translatable("aetheris.settings.resetSection"), pressed -> resetSection())
			.bounds(contentRight - buttonWidth * 2 - 8, bottom - 24, buttonWidth, 20).build());
		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, pressed -> onClose()).bounds(contentRight - buttonWidth, bottom - 24, buttonWidth, 20).build());
		suggest = addRenderableWidget(Button.builder(Component.translatable("aetheris.settings.suggest"), pressed -> {
			SuggestionScreen window = SuggestionScreen.create(this, store.card());
			if (window != null)
				minecraft.setScreen(window);
		}).bounds(contentLeft, bottom - 24, Math.max(60, Math.min(buttonWidth, contentRight - buttonWidth * 2 - 16 - contentLeft)), 20).build());
		clampScroll();
	}

	/** One thing drawn in the right pane: a group's heading (setting null) or a row. */
	private record Placed(Setting setting, String heading, int y, int height) {}

	/** The current section's rows as they are now (rows come and go with the mods installed), where each lies before scrolling. */
	private List<Placed> placed() {
		List<Placed> list = new ArrayList<>();
		int y = 0;
		String group = null;
		for (Setting setting : model.in(section)) {
			if (!setting.shown(store))
				continue;
			if (setting.group() != null && !setting.group().equals(group)) {
				list.add(new Placed(null, setting.group(), y, HEADING));
				y += HEADING;
			}
			group = setting.group();
			int height = switch (setting.kind) {
				case QUALITY -> 50;
				case FEATURES -> HEADING + featureRows() * FEATURE_ROW + 6;
				default -> ROW;
			};
			list.add(new Placed(setting, null, y, height));
			y += height;
		}
		return list;
	}

	private int featureColumns() {
		return contentRight - contentLeft >= 300 ? 2 : 1;
	}

	private int featureRows() {
		return (QualityPresets.FEATURES.size() + featureColumns() - 1) / featureColumns();
	}

	private int contentHeight() {
		List<Placed> list = placed();
		return list.isEmpty() ? 0 : list.get(list.size() - 1).y() + list.get(list.size() - 1).height();
	}

	private void clampScroll() {
		scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight() - (contentBottom - contentTop))));
	}

	private int rowTop(Placed placed) {
		return contentTop + placed.y() - (int) scroll;
	}

	// ---- drawing

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		graphics.fill(left - 1, top - 1, right + 1, bottom + 1, PANEL_EDGE);
		graphics.fill(left, top, right, bottom, PANEL);
		graphics.fill(left, top, sidebarRight, bottom, SIDEBAR);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		suggest.visible = section == Section.RENDERING && !store.card().name().isEmpty();
		super.render(graphics, mouseX, mouseY, partialTick);
		boolean popupHovered = open != null && popupIndexAt(mouseX, mouseY) != Integer.MIN_VALUE;
		int pointerX = popupHovered ? -1 : mouseX, pointerY = popupHovered ? -1 : mouseY;
		drawHeader(graphics);
		drawSections(graphics, pointerX, pointerY);
		graphics.enableScissor(contentLeft - 4, contentTop, contentRight + 4, contentBottom);
		for (Placed placed : placed()) {
			int y = rowTop(placed);
			if (y + placed.height() < contentTop || y > contentBottom)
				continue;
			if (placed.setting() == null)
				drawHeading(graphics, Component.translatable("aetheris.settings.group." + placed.heading()), y);
			else
				drawRow(graphics, placed.setting(), y, placed.height(), pointerX, pointerY);
		}
		graphics.disableScissor();
		drawScrollBar(graphics);
		if (open != null)
			drawPopup(graphics, mouseX, mouseY);
	}

	private void drawHeader(GuiGraphics graphics) {
		graphics.drawString(font, title, contentLeft, top + 9, TEXT, false);
		Component summary = summary();
		graphics.drawString(font, summary, contentRight - font.width(summary), top + 9, SUBTLE, false);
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
				: Component.translatable("aetheris.settings.choice." + SettingsModel.scaleName((store.get(AetherisConfig.DLSS) ? SettingsModel.DLSS_SCALES : SettingsModel.AETHERIS_SCALES)[step])));
		return Component.translatable("aetheris.settings.summary.upscaled", quality, upscaling);
	}

	private void drawSections(GuiGraphics graphics, int mouseX, int mouseY) {
		graphics.drawString(font, Component.literal("AETHERIS"), left + 10, top + 9, ACCENT, false);
		boolean vanilla = !store.get(AetherisConfig.ENABLED);
		int y = contentTop;
		for (Section each : Section.values()) {
			boolean hovered = mouseX >= left && mouseX < sidebarRight && mouseY >= y && mouseY < y + 20;
			if (each == section) {
				graphics.fill(left, y, sidebarRight, y + 20, SELECTED);
				graphics.fill(left, y, left + 2, y + 20, ACCENT);
			} else if (hovered)
				graphics.fill(left, y, sidebarRight, y + 20, HOVER);
			int colour = each.engine && vanilla ? DIM : each == section ? TEXT : 0xFFC4C7CE;
			graphics.drawString(font, ellipsis(Component.translatable("aetheris.settings.section." + each.key), sidebarRight - left - 18), left + 10, y + 6,
				colour, false);
			y += 20;
		}
	}

	private void drawHeading(GuiGraphics graphics, Component text, int y) {
		graphics.drawString(font, text, contentLeft, y + 6, ACCENT, false);
		int after = contentLeft + font.width(text) + 6;
		graphics.fill(after, y + 10, contentRight, y + 11, PANEL_EDGE);
	}

	private void drawRow(GuiGraphics graphics, Setting setting, int y, int height, int mouseX, int mouseY) {
		Text gate = setting.gate(store);
		boolean hovered = mouseX >= contentLeft - 4 && mouseX < contentRight + 4 && mouseY >= y && mouseY < y + height && mouseY >= contentTop
			&& mouseY < contentBottom;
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
					drawLock(graphics, contentLeft, y + 17);
					graphics.drawString(font, ellipsis(component(gate), textWidth - 10), contentLeft + 10, y + 17, REASON, false);
				}
				int x = contentRight - controlWidth, controlY = y + (ROW - 18) / 2;
				boolean overControl = hovered && mouseX >= x && mouseX < contentRight && mouseY >= controlY && mouseY < controlY + 18;
				switch (setting.kind) {
					case CHOICE -> drawDropdown(graphics, setting, x, controlY, gate != null, overControl);
					case TOGGLE -> drawCheckbox(graphics, contentRight - 14, y + (ROW - 12) / 2, setting.value(store) != 0, gate != null, overControl);
					default -> drawSlider(graphics, setting, x, controlY, gate != null, overControl);
				}
				if (hovered && !overControl)
					setTooltipForNextRenderPass(font.split(gate == null ? Component.translatable(setting.descriptionKey())
						: Component.translatable(setting.descriptionKey()).copy().append("\n\n").append(component(gate)), 260));
			}
		}
	}

	private void drawDropdown(GuiGraphics graphics, Setting setting, int x, int y, boolean greyed, boolean hovered) {
		graphics.fill(x, y, x + controlWidth, y + 18, hovered && !greyed || open == setting ? CONTROL_HOVER : CONTROL_EDGE);
		graphics.fill(x + 1, y + 1, x + controlWidth - 1, y + 17, CONTROL);
		int chosen = setting.value(store);
		List<Text> choices = setting.choices(store);
		Component label = chosen >= 0 && chosen < choices.size() ? component(choices.get(chosen)) : component(setting.customText(store));
		graphics.drawString(font, ellipsis(label, controlWidth - 22), x + 6, y + 5, greyed ? DIM : TEXT, false);
		drawChevron(graphics, x + controlWidth - 12, y + 7, greyed ? DIM : SUBTLE);
	}

	private static void drawChevron(GuiGraphics graphics, int x, int y, int colour) {
		for (int i = 0; i < 4; i++)
			graphics.fill(x + i, y + i, x + 7 - i, y + i + 1, colour);
	}

	private static void drawLock(GuiGraphics graphics, int x, int y) {
		graphics.fill(x + 1, y, x + 6, y + 1, REASON);
		graphics.fill(x + 1, y, x + 2, y + 3, REASON);
		graphics.fill(x + 5, y, x + 6, y + 3, REASON);
		graphics.fill(x, y + 3, x + 7, y + 8, REASON);
	}

	private void drawCheckbox(GuiGraphics graphics, int x, int y, boolean on, boolean greyed, boolean hovered) {
		graphics.fill(x, y, x + 12, y + 12, hovered && !greyed ? CONTROL_HOVER : CONTROL_EDGE);
		graphics.fill(x + 1, y + 1, x + 11, y + 11, on && !greyed ? ACCENT : CONTROL);
		if (on) {
			int mark = greyed ? DIM : 0xFF16171B;
			// a tick, from fills
			graphics.fill(x + 3, y + 6, x + 4, y + 8, mark);
			graphics.fill(x + 4, y + 7, x + 5, y + 9, mark);
			for (int i = 0; i < 4; i++)
				graphics.fill(x + 5 + i, y + 7 - i, x + 6 + i, y + 9 - i, mark);
		}
	}

	private void drawSlider(GuiGraphics graphics, Setting setting, int x, int y, boolean greyed, boolean hovered) {
		int value = dragging == setting ? dragValue : setting.value(store);
		Component shown = component(setting.valueText(value));
		int textWidth = 44, trackLeft = x, trackRight = x + controlWidth - textWidth - 4;
		double share = (value - setting.min()) / (double) Math.max(1, setting.max() - setting.min());
		int knob = trackLeft + (int) Math.round(share * (trackRight - trackLeft));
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
			int colour = greyed ? DIM : position == current ? ACCENT : 0xFFC4C7CE;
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
			drawCheckbox(graphics, x, rowY + 2, presets.on(store, feature), reason != null, hovered);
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

	private void drawScrollBar(GuiGraphics graphics) {
		int total = contentHeight(), shown = contentBottom - contentTop;
		if (total <= shown)
			return;
		int barHeight = Math.max(16, shown * shown / total), barTop = contentTop + (int) ((shown - barHeight) * scroll / (total - shown));
		graphics.fill(right - 5, contentTop, right - 3, contentBottom, 0x30FFFFFF);
		graphics.fill(right - 5, barTop, right - 3, barTop + barHeight, 0xA0FFFFFF);
	}

	private void drawPopup(GuiGraphics graphics, int mouseX, int mouseY) {
		List<Text> choices = open.choices(store);
		int shown = Math.min(POPUP_MOST, choices.size()), height = shown * POPUP_ITEM + 4;
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 300);
		graphics.fill(openX - 1, openY - 1, openX + openWidth + 1, openY + height + 1, CONTROL_HOVER);
		graphics.fill(openX, openY, openX + openWidth, openY + height, 0xFF17181D);
		int chosen = open.value(store), hovered = popupIndexAt(mouseX, mouseY);
		for (int row = 0; row < shown; row++) {
			int index = openFirst + row, y = openY + 2 + row * POPUP_ITEM;
			Text reason = open.choiceGate(store, index);
			if (index == hovered && reason == null)
				graphics.fill(openX + 1, y, openX + openWidth - 1, y + POPUP_ITEM, 0xFF2C2F38);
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

	// ---- the mouse and keyboard

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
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
		if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT)
			return false;
		// a section
		if (mouseX >= left && mouseX < sidebarRight && mouseY >= contentTop) {
			int index = (int) (mouseY - contentTop) / 20;
			if (index < Section.values().length) {
				section = Section.values()[index];
				scroll = 0;
				return true;
			}
		}
		if (mouseY < contentTop || mouseY >= contentBottom)
			return false;
		for (Placed placed : placed()) {
			int y = rowTop(placed);
			if (placed.setting() == null || mouseY < y || mouseY >= y + placed.height())
				continue;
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
				case SLIDER -> {
					if (mouseX >= contentRight - controlWidth - 2) {
						dragging = setting;
						dragTo(mouseX);
					}
				}
			}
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
		if (mouseX >= contentLeft - 4 && mouseX < right) {
			scroll -= scrollY * 16;
			clampScroll();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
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
		if (open == null && (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_PAGE_DOWN)) {
			int index = section.ordinal() + (keyCode == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1);
			if (index >= 0 && index < Section.values().length) {
				section = Section.values()[index];
				scroll = 0;
			}
			return true;
		}
		return super.keyPressed(keyCode, scanCode, modifiers);
	}

	// ---- the rest

	/** Shows a section, as clicking it does (for the development pictures, integration.DevScreenshots). */
	public void showSection(Section shown) {
		open = null;
		section = shown;
		scroll = 0;
	}

	/** Puts every row of the section back to its default. */
	private void resetSection() {
		open = null;
		for (Setting setting : model.in(section))
			if (setting.kind != Setting.Kind.QUALITY && setting.kind != Setting.Kind.FEATURES && setting.shown(store))
				setting.reset(store);
		if (section == Section.RENDERING)
			store.set(AetherisConfig.QUALITY_PRESET, AetherisConfig.QUALITY_PRESET.getDefault());
		clampScroll();
	}

	@Override
	public void onClose() {
		// as the game's own screen does: a changed fullscreen resolution is applied as it closes
		minecraft.getWindow().changeFullscreenVideoMode();
		minecraft.setScreen(parent);
	}

	@Override
	public void removed() {
		// as the game's own screen does when the mipmap setting has changed
		if (minecraft.options.mipmapLevels().get() != oldMipmaps) {
			minecraft.updateMaxMipLevel(minecraft.options.mipmapLevels().get());
			minecraft.delayTextureReload();
		}
		minecraft.options.save();
		AetherisConfig.SPEC.save();
		super.removed();
	}

	private Component ellipsis(Component text, int width) {
		if (font.width(text) <= width)
			return text;
		String plain = font.plainSubstrByWidth(text.getString(), Math.max(0, width - font.width("...")));
		return Component.literal(plain + "...").withStyle(text.getStyle());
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
