package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuCheckbox;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDropdown;
import com.comedymonkey.aetheris.integration.settings.PackLists;
import com.comedymonkey.aetheris.mixin.CreateWorldScreenAccessor;
import com.google.common.collect.Lists;
import com.mojang.datafixers.util.Pair;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.WorldDataConfiguration;

/**
 * The Create world screen of the modern menus (batch 4), in place of the game's three tabs and its four extra screens:
 * one screen with the sections Game, World, Rules, Data packs and Experiments, in the settings screen's look. A row the
 * choices above it rule out stays in sight, greyed, with the reason ("Hardcore is always Hard").
 * <p>
 * The game's own CreateWorldScreen is kept underneath and does the work: this screen reads and sets its
 * WorldCreationUiState (as the game's tabs do), and Create, the world's data packs and the experiments go through its
 * own steps ({@link CreateWorldScreenAccessor}), with its confirmations. Every screen the game opens from it (the flat
 * world and single biome editors, the data pack checks) comes back to the game's screen, which is this one again
 * ({@link #forGame}). Buttons other mods add to the game's tabs are not shown here.
 */
public final class AetherisCreateWorldScreen extends net.minecraft.client.gui.screens.Screen {
	/** The screen shown for each of the game's Create world screens, so a return to the game's is a return to this one. */
	private static final Map<CreateWorldScreen, AetherisCreateWorldScreen> SHOWN = new WeakHashMap<>();
	private static final int ROW = 30, HEADING = 18, SIDE_ITEM = 16, SIDE_HEAD = 15;

	public enum Section {
		GAME("game"), WORLD("world"), RULES("rules"), DATA_PACKS("dataPacks"), EXPERIMENTS("experiments");

		final String key;

		Section(String key) {
			this.key = key;
		}
	}

	/** One line of a section: a heading (control null and name the heading), a note, or a row with its control. */
	private static final class Row {
		final Component name;
		final Supplier<Component> description;
		final Supplier<Component> gate;
		final AbstractWidget control;
		final boolean heading;
		final boolean note;
		int y, height;

		Row(Component name, Supplier<Component> description, Supplier<Component> gate, AbstractWidget control, boolean heading, boolean note) {
			this.name = name;
			this.description = description;
			this.gate = gate;
			this.control = control;
			this.heading = heading;
			this.note = note;
		}
	}

	private final CreateWorldScreen game;
	private final WorldCreationUiState state;
	private Section section = Section.GAME;
	private boolean gameReady;
	private final Map<Section, List<Row>> rows = new EnumMap<>(Section.class);
	private final Map<Section, Double> scrolls = new EnumMap<>(Section.class);
	private final Set<String> badRules = new HashSet<>();
	// the world's data packs, for the two pack sections: fetched from the game's screen as one of them is shown
	private PackRepository packRepository;
	private Path packFolder;
	private PackLists packLists;
	private final Map<Pack, Boolean> experiments = new LinkedHashMap<>();
	private boolean experimentsChanged;
	/** Create was pressed with new packs chosen: once they are in effect, the world is made. */
	private boolean createAfterPacks;
	private MenuButton create, packFolderButton;
	// worked out in init
	private int left, right, top, bottom, sidebarRight, contentLeft, contentRight, contentTop, contentBottom, controlWidth;

	private AetherisCreateWorldScreen(CreateWorldScreen game) {
		super(Component.translatable("aetheris.create.title"));
		this.game = game;
		this.state = game.getUiState();
	}

	/** The screen for one of the game's Create world screens: the same one each time it is opened again. */
	static AetherisCreateWorldScreen forGame(CreateWorldScreen game) {
		return SHOWN.computeIfAbsent(game, AetherisCreateWorldScreen::new);
	}

	private CreateWorldScreenAccessor steps() {
		return (CreateWorldScreenAccessor) game;
	}

	// ---- layout

	@Override
	protected void init() {
		if (!gameReady) {
			// the game's screen laid out once, out of sight, so its steps have the game and the font to hand
			game.init(minecraft, width, height);
			gameReady = true;
		}
		int panelWidth = Math.min(width - 16, 620);
		left = (width - panelWidth) / 2;
		right = left + panelWidth;
		top = 8;
		bottom = height - 8;
		sidebarRight = left + Math.max(96, Math.min(132, panelWidth / 4));
		contentLeft = sidebarRight + 10;
		contentRight = right - 10;
		contentTop = top + 26;
		contentBottom = bottom - 30;
		controlWidth = Math.max(96, Math.min(150, (contentRight - contentLeft) * 36 / 100));
		int buttonWidth = Math.min(110, (contentRight - contentLeft - 8) / 3);
		addRenderableWidget(new MenuButton(contentRight - buttonWidth, bottom - 24, buttonWidth, 20, CommonComponents.GUI_CANCEL, pressed -> onClose()));
		create = addRenderableWidget(new PlayWorlds.PrimaryButton(contentRight - buttonWidth * 2 - 6, bottom - 24, buttonWidth, 20,
			Component.translatable("aetheris.create.create"), pressed -> create()));
		packFolderButton = addRenderableWidget(new MenuButton(contentLeft, bottom - 24, buttonWidth, 20, Component.translatable("pack.openFolder"), pressed -> {
			if (packLists != null)
				packLists.openFolder();
		}));
		rows.clear();
		rows.put(Section.GAME, gameRows());
		rows.put(Section.WORLD, worldRows());
		rows.put(Section.RULES, ruleRows());
		if (section == Section.DATA_PACKS || section == Section.EXPERIMENTS)
			fetchPacks();
		rows.put(Section.EXPERIMENTS, experimentRows());
		rows.put(Section.DATA_PACKS, List.of());
		for (List<Row> list : rows.values()) {
			int y = 0;
			for (Row row : list) {
				row.y = y;
				y += row.height;
			}
		}
		clampScroll();
		if (createAfterPacks && !packsChanged()) {
			// back from putting the new packs into effect: now the world
			createAfterPacks = false;
			minecraft.tell(this::create);
		}
	}

	@Override
	protected void setInitialFocus() {}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	private <W extends AbstractWidget> W control(W widget) {
		return addRenderableWidget(widget);
	}

	private Row row(String name, Supplier<Component> description, Supplier<Component> gate, AbstractWidget control) {
		Row row = new Row(Component.translatable(name), description, gate, control, false, false);
		row.height = ROW;
		return row;
	}

	private static Row heading(Component name) {
		Row row = new Row(name, null, null, null, true, false);
		row.height = HEADING;
		return row;
	}

	private Row note(Component text) {
		Row row = new Row(text, null, null, null, false, true);
		row.height = font.split(text, contentRight - contentLeft).size() * 10 + 6;
		return row;
	}

	private int controlX() {
		return contentRight - controlWidth;
	}

	private List<Row> gameRows() {
		List<Row> list = new ArrayList<>();
		EditBox name = control(new EditBox(font, controlX(), 0, controlWidth, 18, Component.translatable("selectWorld.enterName")));
		name.setValue(state.getName());
		name.setResponder(state::setName);
		list.add(row("selectWorld.enterName", () -> Component.translatable("selectWorld.targetFolder", state.getTargetFolder()), () -> null, name));
		list.add(row("selectWorld.gameMode", () -> state.getGameMode().getInfo(), () -> state.isDebug() ? gate("debug") : null,
			control(new MenuDropdown<>(controlX(), 0, controlWidth, 18, Component.translatable("selectWorld.gameMode"),
				List.of(WorldCreationUiState.SelectedGameMode.SURVIVAL, WorldCreationUiState.SelectedGameMode.HARDCORE, WorldCreationUiState.SelectedGameMode.CREATIVE),
				mode -> mode.displayName, state.getGameMode(), mode -> {
					state.setGameMode(mode);
					rebuildWidgets();
				}))));
		list.add(row("options.difficulty", () -> state.getDifficulty().getInfo(), () -> state.isHardcore() ? gate("hardcoreHard") : null,
			control(new MenuDropdown<>(controlX(), 0, controlWidth, 18, Component.translatable("options.difficulty"), List.of(Difficulty.values()),
				Difficulty::getDisplayName, state.getDifficulty(), state::setDifficulty))));
		list.add(row("aetheris.create.allowCommands", () -> Component.translatable("selectWorld.allowCommands.info"),
			() -> state.isHardcore() ? gate("hardcoreCommands") : state.isDebug() ? gate("debug") : null,
			control(new MenuCheckbox(0, 0, Component.translatable("aetheris.create.allowCommands"), state.isAllowCommands(), state::setAllowCommands))));
		return list;
	}

	private List<Row> worldRows() {
		List<Row> list = new ArrayList<>();
		List<WorldCreationUiState.WorldTypeEntry> types = new ArrayList<>(state.getNormalPresetList());
		if (!types.contains(state.getWorldType()))
			types.add(state.getWorldType());
		list.add(row("selectWorld.mapType",
			() -> state.getWorldType().isAmplified() ? Component.translatable("generator.minecraft.amplified.info") : Component.translatable("aetheris.create.worldType.desc"),
			() -> state.getWorldType().preset() == null ? gate("customType") : null,
			control(new MenuDropdown<>(controlX(), 0, controlWidth, 18, Component.translatable("selectWorld.mapType"), types,
				WorldCreationUiState.WorldTypeEntry::describePreset, state.getWorldType(), type -> {
					state.setWorldType(type);
					rebuildWidgets();
				}))));
		list.add(row("aetheris.create.customise", () -> Component.translatable("aetheris.create.customise.desc"),
			() -> state.isDebug() || state.getPresetEditor() == null ? gate("noCustomise") : null,
			control(new MenuButton(controlX(), 0, controlWidth, 18, Component.translatable("aetheris.create.customise.button"), pressed -> {
				PresetEditor editor = state.getPresetEditor();
				if (editor != null)
					minecraft.setScreen(editor.createEditScreen(game, state.getSettings()));
			}))));
		EditBox seed = control(new EditBox(font, controlX(), 0, controlWidth, 18, Component.translatable("selectWorld.enterSeed")));
		seed.setHint(Component.translatable("aetheris.create.seed.hint").withColor(DIM));
		seed.setValue(state.getSeed());
		seed.setResponder(state::setSeed);
		list.add(row("selectWorld.enterSeed", () -> Component.translatable("aetheris.create.seed.desc"), () -> null, seed));
		list.add(row("selectWorld.mapFeatures", () -> Component.translatable("selectWorld.mapFeatures.info"), () -> state.isDebug() ? gate("debug") : null,
			control(new MenuCheckbox(0, 0, Component.translatable("selectWorld.mapFeatures"), state.isGenerateStructures(), state::setGenerateStructures))));
		list.add(row("selectWorld.bonusItems", () -> Component.translatable("aetheris.create.bonusChest.desc"),
			() -> state.isHardcore() ? gate("hardcoreBonus") : state.isDebug() ? gate("debug") : null,
			control(new MenuCheckbox(0, 0, Component.translatable("selectWorld.bonusItems"), state.isBonusChest(), state::setBonusChest))));
		return list;
	}

	/** The game rules, under their categories, as the game's Game Rules screen lists them; set on the new world's rules. */
	private List<Row> ruleRows() {
		GameRules rules = state.getGameRules();
		Map<GameRules.Category, List<Row>> byCategory = new EnumMap<>(GameRules.Category.class);
		List<GameRules.Key<?>> keys = new ArrayList<>();
		Map<GameRules.Key<?>, Boolean> booleans = new LinkedHashMap<>();
		GameRules.visitGameRuleTypes(new GameRules.GameRuleTypeVisitor() {
			@Override
			public void visitBoolean(GameRules.Key<GameRules.BooleanValue> key, GameRules.Type<GameRules.BooleanValue> type) {
				keys.add(key);
				booleans.put(key, true);
			}

			@Override
			public void visitInteger(GameRules.Key<GameRules.IntegerValue> key, GameRules.Type<GameRules.IntegerValue> type) {
				keys.add(key);
				booleans.put(key, false);
			}
		});
		keys.sort(Comparator.comparing(GameRules.Key::getId));
		for (GameRules.Key<?> key : keys) {
			String id = key.getDescriptionId();
			Component name = Component.translatable(id);
			Supplier<Component> description = I18n.exists(id + ".description") ? () -> Component.translatable(id + ".description")
				: () -> Component.literal("/gamerule " + key.getId());
			AbstractWidget control;
			if (booleans.get(key)) {
				@SuppressWarnings("unchecked")
				GameRules.BooleanValue value = rules.getRule((GameRules.Key<GameRules.BooleanValue>) key);
				control = control(new MenuCheckbox(0, 0, name, value.get(), on -> value.set(on, null)));
			} else {
				@SuppressWarnings("unchecked")
				GameRules.IntegerValue value = rules.getRule((GameRules.Key<GameRules.IntegerValue>) key);
				EditBox box = control(new EditBox(font, contentRight - 60, 0, 60, 18, name));
				box.setValue(Integer.toString(value.get()));
				box.setResponder(text -> {
					if (value.tryDeserialize(text)) {
						badRules.remove(key.getId());
						box.setTextColor(0xFFE0E0E0);
					} else {
						badRules.add(key.getId());
						box.setTextColor(0xFFE06060);
					}
				});
				control = box;
			}
			Row row = new Row(name, description, () -> null, control, false, false);
			row.height = ROW;
			byCategory.computeIfAbsent(key.getCategory(), category -> new ArrayList<>()).add(row);
		}
		List<Row> list = new ArrayList<>();
		for (Map.Entry<GameRules.Category, List<Row>> entry : byCategory.entrySet()) {
			list.add(heading(Component.translatable(entry.getKey().getDescriptionId())));
			list.addAll(entry.getValue());
		}
		return list;
	}

	private List<Row> experimentRows() {
		List<Row> list = new ArrayList<>();
		list.add(note(Component.translatable("selectWorld.experiments.info")));
		if (packRepository == null)
			return list;
		if (experiments.isEmpty())
			for (Pack pack : packRepository.getAvailablePacks())
				if (pack.getPackSource() == PackSource.FEATURE)
					experiments.put(pack, packRepository.getSelectedPacks().contains(pack));
		for (Map.Entry<Pack, Boolean> entry : experiments.entrySet()) {
			Pack pack = entry.getKey();
			String key = "dataPack." + pack.getId() + ".name";
			Component name = I18n.exists(key) ? Component.translatable(key) : pack.getTitle();
			Row row = new Row(name, pack::getDescription, () -> null, control(new MenuCheckbox(0, 0, name, entry.getValue(), on -> {
				experiments.put(pack, on);
				experimentsChanged = true;
			})), false, false);
			row.height = ROW;
			list.add(row);
		}
		if (experiments.isEmpty())
			list.add(note(Component.translatable("aetheris.create.experiments.none")));
		return list;
	}

	private static Component gate(String reason) {
		return Component.translatable("aetheris.create.gate." + reason);
	}

	// ---- the world's packs, through the game's screen

	/** Fetches the new world's data packs from the game's screen, as it does for its own pack screens. */
	private void fetchPacks() {
		if (packRepository != null)
			return;
		Pair<Path, PackRepository> settings = steps().aetheris$packSettings(state.getSettings().dataConfiguration());
		if (settings == null)
			return; // (the game could not make the packs' folder: it has said so and closed its screen)
		packFolder = settings.getFirst();
		packRepository = settings.getSecond();
		packLists = new PackLists(minecraft, this, packRepository, repository -> steps().aetheris$applyPacks(repository, true, this::packsBack), packFolder);
		packLists.refresh();
		experiments.clear();
		experimentsChanged = false;
	}

	private boolean packsChanged() {
		return packLists != null && packLists.changed() || experimentsChanged;
	}

	/**
	 * Puts the packs chosen into effect, as the game's pack and experiments screens do when closed; the game checks
	 * them (loading the world's data again, asking first about experimental ones) and comes back to this screen.
	 */
	private void applyPacks() {
		if (packLists != null && packLists.changed()) {
			forgetPacks();
			// (the lists hand the packs to the game's step: see fetchPacks)
			return;
		}
		if (experimentsChanged && packRepository != null) {
			// as the game's experiments screen: the experiments last, the rest as they were
			List<Pack> selected = new ArrayList<>(packRepository.getSelectedPacks());
			List<Pack> on = new ArrayList<>();
			experiments.forEach((pack, enabled) -> {
				selected.remove(pack);
				if (enabled)
					on.add(pack);
			});
			selected.addAll(Lists.reverse(on));
			packRepository.setSelected(selected.stream().map(Pack::getId).toList());
			PackRepository repository = packRepository;
			forgetPacks();
			steps().aetheris$applyPacks(repository, false, this::packsBack);
		}
	}

	/** Lets go of the fetched packs (fetched again from the world's settings when next shown); commits the lists first. */
	private void forgetPacks() {
		PackLists lists = packLists;
		packLists = null;
		packRepository = null;
		experiments.clear();
		experimentsChanged = false;
		if (lists != null && lists.changed())
			lists.commit();
	}

	/** The game's way back after its pack step was turned down or failed: the world's packs as they now are. */
	private void packsBack(WorldDataConfiguration configuration) {
		createAfterPacks = false;
		forgetPacks();
		minecraft.setScreen(game);
	}

	// ---- the game's steps

	private void create() {
		if (!badRules.isEmpty())
			return;
		if (packsChanged()) {
			createAfterPacks = true;
			applyPacks();
			return;
		}
		steps().aetheris$create();
	}

	@Override
	public void onClose() {
		SHOWN.remove(game);
		game.popScreen();
	}

	/** Shows a section, as from the sidebar (public for the development pictures). */
	public void show(Section chosen) {
		choose(chosen);
	}

	private void choose(Section chosen) {
		if (chosen == section)
			return;
		// (each of the two pack sections puts its choice into effect as it is left, so the other starts from it)
		boolean leavingPacks = section == Section.DATA_PACKS || section == Section.EXPERIMENTS;
		section = chosen;
		if (leavingPacks && packsChanged()) {
			applyPacks();
			return;
		}
		rebuildWidgets();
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
		placeControls();
		create.active = badRules.isEmpty();
		packFolderButton.visible = section == Section.DATA_PACKS && packLists != null;
		super.render(graphics, mouseX, mouseY, partialTick);
		// the screen's own title, as a window's (the owner, 2026-12-04)
		graphics.drawString(font, MenuDraw.ellipsis(font, getTitle(), sidebarRight - left - 14), left + 10, top + 9, ACCENT, false);
		graphics.drawString(font, getTitle(), contentLeft, top + 9, TEXT, false);
		int summaryLeft = contentLeft + font.width(getTitle()) + 10;
		graphics.drawString(font, MenuDraw.ellipsis(font, summary(), contentRight - summaryLeft), summaryLeft, top + 9, SUBTLE, false);
		graphics.fill(contentLeft, contentTop - 5, contentRight, contentTop - 4, PANEL_EDGE);
		drawSidebar(graphics, mouseX, mouseY);
		if (section == Section.DATA_PACKS) {
			if (packLists != null)
				packLists.draw(graphics, font, contentLeft, contentTop, contentRight, contentBottom, mouseX, mouseY);
		} else
			drawRows(graphics, mouseX, mouseY);
		if (!badRules.isEmpty() && create.isHovered())
			setTooltipForNextRenderPass(font.split(gate("badRule"), 200));
		for (var child : children())
			if (child instanceof MenuDropdown<?> dropdown)
				dropdown.renderList(graphics, mouseX, mouseY, height);
	}

	/** "Survival · Normal · Default": the world as it will be made. */
	private Component summary() {
		return Component.empty().append(state.getGameMode().displayName).append(" · ").append(state.getDifficulty().getDisplayName()).append(" · ")
			.append(state.getWorldType().describePreset());
	}

	private void drawSidebar(GuiGraphics graphics, int mouseX, int mouseY) {
		int y = contentTop;
		graphics.drawString(font, Component.translatable("aetheris.create.side"), left + 8, y + 5, SUBTLE, false);
		y += SIDE_HEAD;
		for (Section each : Section.values()) {
			boolean chosen = each == section;
			boolean hovered = mouseX >= left && mouseX < sidebarRight && mouseY >= y && mouseY < y + SIDE_ITEM;
			if (chosen) {
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, SELECTED);
				graphics.fill(left, y, left + 2, y + SIDE_ITEM, ACCENT);
			} else if (hovered)
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, HOVER);
			graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.create.section." + each.key), sidebarRight - left - 16), left + 12, y + 4,
				chosen ? TEXT : TEXT_SIDE, false);
			y += SIDE_ITEM;
		}
	}

	private double scroll() {
		return scrolls.getOrDefault(section, 0.0);
	}

	/** Puts the shown section's controls beside their rows (as scrolled), and hides the rest. */
	private void placeControls() {
		for (Map.Entry<Section, List<Row>> entry : rows.entrySet())
			for (Row row : entry.getValue()) {
				if (row.control == null)
					continue;
				boolean shownSection = entry.getKey() == section;
				int y = contentTop + row.y - (int) scroll();
				int controlY = y + (row.height - row.control.getHeight()) / 2;
				if (row.control instanceof MenuCheckbox)
					row.control.setX(contentRight - 12);
				row.control.setY(controlY);
				row.control.visible = shownSection && controlY >= contentTop && controlY + row.control.getHeight() <= contentBottom;
				row.control.active = row.gate.get() == null;
			}
	}

	private void drawRows(GuiGraphics graphics, int mouseX, int mouseY) {
		List<Row> list = rows.getOrDefault(section, List.of());
		graphics.enableScissor(contentLeft - 4, contentTop, contentRight + 4, contentBottom);
		int total = 0;
		for (Row row : list) {
			total = row.y + row.height;
			int y = contentTop + row.y - (int) scroll();
			if (y + row.height < contentTop || y > contentBottom)
				continue;
			if (row.heading) {
				MenuDraw.heading(graphics, font, row.name, contentLeft, y, contentRight);
				continue;
			}
			if (row.note) {
				PlayDraw.lines(graphics, font, row.name, contentLeft, y + 3, contentRight - contentLeft, section == Section.EXPERIMENTS ? REASON : SUBTLE, 20);
				continue;
			}
			boolean hovered = mouseX >= contentLeft && mouseX < contentRight && mouseY >= y && mouseY < y + row.height && mouseY >= contentTop && mouseY < contentBottom;
			if (hovered)
				graphics.fill(contentLeft - 4, y, contentRight + 4, y + row.height, HOVER);
			Component gate = row.gate.get();
			int textWidth = row.control.getX() - 8 - contentLeft;
			graphics.drawString(font, MenuDraw.ellipsis(font, row.name, textWidth), contentLeft, y + 5, gate == null ? TEXT : DIM, false);
			Component under = gate != null ? gate : row.description.get();
			int underLeft = contentLeft;
			if (gate != null) {
				MenuDraw.lock(graphics, contentLeft, y + 16, REASON);
				underLeft += 10;
			}
			Component shown = MenuDraw.ellipsis(font, under, textWidth - (underLeft - contentLeft));
			graphics.drawString(font, shown, underLeft, y + 17, gate != null ? REASON : SUBTLE, false);
			if (hovered && mouseX < row.control.getX() - 4 && font.width(under) > textWidth - (underLeft - contentLeft))
				setTooltipForNextRenderPass(font.split(under, 240));
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right - 5, contentTop, contentBottom, total, scroll());
	}

	private int contentHeight() {
		List<Row> list = rows.getOrDefault(section, List.of());
		return list.isEmpty() ? 0 : list.get(list.size() - 1).y + list.get(list.size() - 1).height;
	}

	private void clampScroll() {
		scrolls.put(section, Math.max(0, Math.min(scroll(), Math.max(0, contentHeight() - (contentBottom - contentTop)))));
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		for (var child : children())
			if (child instanceof MenuDropdown<?> dropdown && dropdown.listClicked(mouseX, mouseY, height))
				return true;
		if (button == 0 && mouseX >= left && mouseX < sidebarRight && mouseY >= contentTop + SIDE_HEAD) {
			int index = (int) ((mouseY - contentTop - SIDE_HEAD) / SIDE_ITEM);
			if (index >= 0 && index < Section.values().length) {
				minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
				choose(Section.values()[index]);
				return true;
			}
		}
		if (section == Section.DATA_PACKS && packLists != null && packLists.click(mouseX, mouseY))
			return true;
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (section == Section.DATA_PACKS && packLists != null && packLists.scroll(mouseX, mouseY, scrollY))
			return true;
		if (mouseX >= contentLeft && mouseX < right && mouseY >= contentTop && mouseY < contentBottom) {
			scrolls.put(section, scroll() - scrollY * 20);
			clampScroll();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (super.keyPressed(key, scanCode, modifiers))
			return true;
		// Enter makes the world, as on the game's screen (unless a box or a control has the keyboard)
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && !(getFocused() instanceof EditBox)) {
			create();
			return true;
		}
		return false;
	}

	@Override
	public void removed() {
		// (kept in SHOWN while the game's screen may still come back here: the editors and pack checks open over it)
	}
}
