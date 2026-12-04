package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuFrame;
import com.google.common.collect.Sets;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatFormatter;
import net.minecraft.stats.StatType;
import net.minecraft.stats.Stats;
import net.minecraft.stats.StatsCounter;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Block;

/**
 * Statistics in the modern menus (batch 5), in place of the game's screen: General, Items and Mobs as sections of the
 * sidebar, a search box, and the items and mobs as tables whose columns sort when their heading is clicked (largest
 * first, then smallest first, then by name again).
 * <p>
 * It extends the game's {@code StatsScreen}, because the game hands the statistics the server sends to the screen
 * showing only when it is one ({@code onStatsUpdated}); until they come, it says they are being fetched, as the game's
 * does. The figures are the game's, each formatted as the game formats it (distances, times).
 */
public final class AetherisStatsScreen extends StatsScreen {
	private enum Section {
		GENERAL, ITEMS, MOBS
	}

	private static final int ROW = 14, TABLE_ROW = 20, HEAD = 18, STRIPE = 0x0AFFFFFF;

	/** A column of the items' or the mobs' table: its heading, the game's full name for it, and its value (-1: none). */
	private record Column<T>(Component label, Component tooltip, ToIntFunction<T> value) {}

	private final StatsCounter stats;
	private final MenuFrame frame = new MenuFrame();
	private final List<Column<Item>> itemColumns;
	private final List<Column<EntityType<?>>> mobColumns;
	private boolean loading = true, asked;
	private Section section = Section.GENERAL;
	private List<Stat<ResourceLocation>> general = List.of();
	private List<Item> items = List.of();
	private List<EntityType<?>> mobs = List.of();
	private EditBox search;
	private String query = "";
	private double scroll;
	/** The row the keyboard is on, or -1. */
	private int chosen = -1;
	/** The column sorted by (-1: by name), and which way (-1: largest first, 1: smallest first). */
	private int sortColumn = -1, sortOrder = -1;

	public AetherisStatsScreen(Screen parent, StatsCounter stats) {
		super(parent, stats);
		this.stats = stats;
		itemColumns = List.of(new Column<>(label("mined"), Stats.BLOCK_MINED.getDisplayName(),
			item -> item instanceof BlockItem block ? stats.getValue(Stats.BLOCK_MINED, block.getBlock()) : -1),
			itemColumn("broken", Stats.ITEM_BROKEN), itemColumn("crafted", Stats.ITEM_CRAFTED), itemColumn("used", Stats.ITEM_USED),
			itemColumn("pickedUp", Stats.ITEM_PICKED_UP), itemColumn("dropped", Stats.ITEM_DROPPED));
		mobColumns = List.of(new Column<>(label("killed"), Component.translatable("aetheris.stats.killed.desc"), type -> stats.getValue(Stats.ENTITY_KILLED, type)),
			new Column<>(label("killedBy"), Component.translatable("aetheris.stats.killedBy.desc"), type -> stats.getValue(Stats.ENTITY_KILLED_BY, type)));
	}

	private static Component label(String key) {
		return Component.translatable("aetheris.stats." + key);
	}

	private Column<Item> itemColumn(String key, StatType<Item> type) {
		return new Column<>(label(key), type.getDisplayName(), item -> stats.getValue(type, item));
	}

	/** The name of a general statistic, as the game's screen names it. */
	private static Component name(Stat<ResourceLocation> stat) {
		return Component.translatable("stat." + stat.getValue().toString().replace(':', '.'));
	}

	/** Whether a row is found by a search: by its name, in any case. */
	static boolean matches(String query, String name) {
		return name.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
	}

	// ---- the statistics

	@Override
	public void onStatsUpdated() {
		// (each time the server sends them; the figures are read as they are drawn)
		List<Stat<ResourceLocation>> customs = new ArrayList<>();
		for (Stat<ResourceLocation> stat : Stats.CUSTOM)
			customs.add(stat);
		customs.sort(Comparator.comparing(stat -> name(stat).getString()));
		general = customs;
		// the items and blocks the player has a figure for, as the game's screen lists them
		Set<Item> found = Sets.newIdentityHashSet();
		for (Item item : BuiltInRegistries.ITEM)
			for (Column<Item> column : itemColumns.subList(1, itemColumns.size()))
				if (column.value().applyAsInt(item) > 0)
					found.add(item);
		for (Block block : BuiltInRegistries.BLOCK)
			if (stats.getValue(Stats.BLOCK_MINED, block) > 0)
				found.add(block.asItem());
		found.remove(Items.AIR);
		items = new ArrayList<>(found);
		List<EntityType<?>> killed = new ArrayList<>();
		for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE)
			if (stats.getValue(Stats.ENTITY_KILLED, type) > 0 || stats.getValue(Stats.ENTITY_KILLED_BY, type) > 0)
				killed.add(type);
		mobs = killed;
		boolean first = loading;
		loading = false;
		if (first)
			rebuildWidgets();
	}

	@Override
	public boolean isPauseScreen() {
		return !loading;
	}

	// ---- layout

	@Override
	protected void init() {
		frame.layout(width, height, 760);
		if (!asked) {
			asked = true;
			minecraft.getConnection().send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
		}
		int searchWidth = Math.max(80, Math.min(160, (frame.contentRight - frame.contentLeft) / 3));
		search = addRenderableWidget(new EditBox(font, frame.contentRight - searchWidth, frame.top + 5, searchWidth, 16, Component.translatable("aetheris.stats.search")));
		search.setHint(Component.translatable("aetheris.stats.search").withColor(DIM));
		search.setMaxLength(64);
		search.setValue(query);
		search.setResponder(text -> {
			query = text.trim();
			scroll = 0;
			chosen = -1;
		});
		search.visible = !loading;
		addRenderableWidget(new MenuButton(frame.contentRight - 90, frame.bottom - 24, 90, 20, CommonComponents.GUI_DONE, pressed -> onClose()));
	}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	@Override
	protected void setInitialFocus() {
		// (the keyboard goes to the rows: the arrow keys move through them)
	}

	private List<MenuFrame.Item> sides() {
		Component waiting = loading ? Component.translatable("multiplayer.downloadingStats") : null;
		Component none = Component.translatable("aetheris.stats.none");
		return List.of(new MenuFrame.Item(Component.translatable("stat.generalButton"), Section.GENERAL, waiting),
			new MenuFrame.Item(Component.translatable("stat.itemsButton"), Section.ITEMS, waiting != null ? waiting : items.isEmpty() ? none : null),
			new MenuFrame.Item(Component.translatable("stat.mobsButton"), Section.MOBS, waiting != null ? waiting : mobs.isEmpty() ? none : null));
	}

	private void choose(Section chosenSection) {
		if (chosenSection == section)
			return;
		section = chosenSection;
		scroll = 0;
		chosen = -1;
		sortColumn = -1;
		sortOrder = -1;
	}

	// ---- the rows shown

	private List<Stat<ResourceLocation>> generalRows() {
		return general.stream().filter(stat -> matches(query, name(stat).getString())).toList();
	}

	private <T> List<T> tableRows(List<T> all, List<Column<T>> columns, Function<T, Component> name) {
		Comparator<T> byName = Comparator.comparing(row -> name.apply(row).getString());
		Comparator<T> order = byName;
		if (sortColumn >= 0 && sortColumn < columns.size()) {
			ToIntFunction<T> value = columns.get(sortColumn).value();
			Comparator<T> byValue = Comparator.comparingInt(value);
			order = (sortOrder < 0 ? byValue.reversed() : byValue).thenComparing(byName);
		}
		return all.stream().filter(row -> matches(query, name.apply(row).getString())).sorted(order).toList();
	}

	private int rowCount() {
		return switch (section) {
			case GENERAL -> generalRows().size();
			case ITEMS -> tableRows(items, itemColumns, Item::getDescription).size();
			case MOBS -> tableRows(mobs, mobColumns, EntityType::getDescription).size();
		};
	}

	private int rowHeight() {
		return section == Section.GENERAL ? ROW : TABLE_ROW;
	}

	private int listTop() {
		return frame.contentTop + (section == Section.GENERAL ? 0 : HEAD);
	}

	/** The width of each figure's column in a table of {@code count} columns. */
	private int columnWidth(int count) {
		int room = frame.contentRight - frame.contentLeft - 8 - 140;
		return count > 2 ? Math.max(38, Math.min(64, room / count)) : Math.max(60, Math.min(96, room / count));
	}

	/** Where column {@code index} of {@code count} ends (its figures are set to the right). */
	private int columnRight(int index, int count) {
		return frame.contentRight - 8 - (count - 1 - index) * columnWidth(count);
	}

	// ---- drawing

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		frame.background(graphics);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		Component header = getTitle().copy().append(" · ").append(Component.translatable(switch (section) {
			case GENERAL -> "stat.generalButton";
			case ITEMS -> "stat.itemsButton";
			case MOBS -> "stat.mobsButton";
		}));
		frame.titles(graphics, font, getTitle(), header, search.visible ? search.getX() : frame.contentRight);
		Component reason = frame.sidebar(graphics, font, sides(), section, mouseX, mouseY);
		if (reason != null)
			setTooltipForNextRenderPass(font.split(reason, 200));
		if (loading) {
			Component waiting = Component.translatable("multiplayer.downloadingStats");
			int middle = (frame.contentLeft + frame.contentRight) / 2, y = (frame.contentTop + frame.contentBottom) / 2 - 10;
			graphics.drawString(font, waiting, middle - font.width(waiting) / 2, y, TEXT_SOFT, false);
			MenuDraw.busyBar(graphics, middle - 60, y + 14, 120, net.minecraft.Util.getMillis());
			return;
		}
		switch (section) {
			case GENERAL -> drawGeneral(graphics, mouseX, mouseY);
			case ITEMS -> drawTable(graphics, tableRows(items, itemColumns, Item::getDescription), itemColumns, Item::getDescription, Item::getDefaultInstance, mouseX, mouseY);
			case MOBS -> drawTable(graphics, tableRows(mobs, mobColumns, EntityType::getDescription), mobColumns, EntityType::getDescription, AetherisStatsScreen::egg, mouseX, mouseY);
		}
	}

	/** A mob's spawn egg, to stand for it in the table, or null when it has none. */
	private static ItemStack egg(EntityType<?> type) {
		SpawnEggItem egg = SpawnEggItem.byId(type);
		return egg == null ? null : new ItemStack(egg);
	}

	private void drawGeneral(GuiGraphics graphics, int mouseX, int mouseY) {
		List<Stat<ResourceLocation>> rows = generalRows();
		int left = frame.contentLeft, right = frame.contentRight, top = listTop(), bottom = frame.contentBottom;
		graphics.enableScissor(left, top, right, bottom);
		for (int i = 0; i < rows.size(); i++) {
			int y = top + i * ROW - (int) scroll;
			if (y + ROW < top || y > bottom)
				continue;
			Stat<ResourceLocation> stat = rows.get(i);
			drawRowFace(graphics, i, left, y, right, y + ROW, mouseX, mouseY);
			int value = stats.getValue(stat);
			String shown = stat.format(value);
			graphics.drawString(font, MenuDraw.ellipsis(font, name(stat), right - left - font.width(shown) - 16), left + 6, y + 3, TEXT_SOFT, false);
			graphics.drawString(font, shown, right - 6 - font.width(shown), y + 3, value == 0 ? DIM : TEXT, false);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right + 3, top, bottom, rows.size() * ROW, scroll);
		if (rows.isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.stats.search.none"), left + 6, top + 6, SUBTLE, false);
	}

	/** A row's face: every other row a shade lighter, the one under the pointer lighter still, the keyboard's marked. */
	private void drawRowFace(GuiGraphics graphics, int index, int left, int top, int right, int bottom, int mouseX, int mouseY) {
		if (index % 2 == 0)
			graphics.fill(left, top, right, bottom, STRIPE);
		if (index == chosen) {
			graphics.fill(left, top, right, bottom, SELECTED);
			graphics.fill(left, top, left + 2, bottom, ACCENT);
		} else if (mouseX >= left && mouseX < right && mouseY >= top && mouseY < bottom && mouseY >= listTop() && mouseY < frame.contentBottom)
			graphics.fill(left, top, right, bottom, HOVER);
	}

	private <T> void drawTable(GuiGraphics graphics, List<T> rows, List<Column<T>> columns, Function<T, Component> name, Function<T, ItemStack> icon,
		int mouseX, int mouseY) {
		int left = frame.contentLeft, right = frame.contentRight, top = listTop(), bottom = frame.contentBottom;
		int count = columns.size(), width = columnWidth(count), nameRight = columnRight(0, count) - width;
		// the headings: Name, then each figure's; the one sorted by in the accent, with which way
		int headY = frame.contentTop + 5;
		graphics.drawString(font, Component.translatable("aetheris.stats.name"), left + 6, headY, sortColumn < 0 ? ACCENT : SUBTLE, false);
		for (int c = 0; c < count; c++) {
			Column<T> column = columns.get(c);
			int columnRight = columnRight(c, count);
			Component label = MenuDraw.ellipsis(font, column.label(), width - 12);
			boolean sorted = c == sortColumn;
			int labelX = columnRight - 4 - font.width(label);
			graphics.drawString(font, label, labelX, headY, sorted ? ACCENT : SUBTLE, false);
			if (sorted)
				arrow(graphics, labelX - 8, headY + 2, sortOrder < 0, ACCENT);
			if (mouseY >= frame.contentTop && mouseY < top && mouseX >= columnRight - width && mouseX < columnRight)
				setTooltipForNextRenderPass(font.split(column.tooltip(), 200));
		}
		graphics.fill(left, top - 2, right, top - 1, PANEL_EDGE);
		graphics.enableScissor(left, top, right, bottom);
		for (int i = 0; i < rows.size(); i++) {
			int y = top + i * TABLE_ROW - (int) scroll;
			if (y + TABLE_ROW < top || y > bottom)
				continue;
			T row = rows.get(i);
			drawRowFace(graphics, i, left, y, right, y + TABLE_ROW, mouseX, mouseY);
			int x = left + 6;
			ItemStack stack = icon.apply(row);
			if (stack != null)
				graphics.renderFakeItem(stack, x, y + 2);
			x += 20;
			graphics.drawString(font, MenuDraw.ellipsis(font, name.apply(row), nameRight - x - 4), x, y + 6, TEXT_SOFT, false);
			for (int c = 0; c < count; c++) {
				int value = columns.get(c).value().applyAsInt(row);
				String shown = value < 0 ? Component.translatable("stats.none").getString() : StatFormatter.DEFAULT.format(value);
				graphics.drawString(font, shown, columnRight(c, count) - 4 - font.width(shown), y + 6, value <= 0 ? DIM : TEXT, false);
			}
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right + 3, top, bottom, rows.size() * TABLE_ROW, scroll);
		if (rows.isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.stats.search.none"), left + 6, top + 6, SUBTLE, false);
	}

	/** A small triangle, five pixels wide: pointing down (largest first) or up. */
	private static void arrow(GuiGraphics graphics, int x, int y, boolean down, int colour) {
		for (int i = 0; i < 3; i++) {
			int row = down ? i : 2 - i;
			graphics.fill(x + i, y + row, x + 5 - i, y + row + 1, colour);
		}
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (super.mouseClicked(mouseX, mouseY, button))
			return true;
		if (button != 0 || loading)
			return false;
		Object side = frame.clicked(sides(), mouseX, mouseY);
		if (side instanceof Section clicked) {
			playClick();
			choose(clicked);
			return true;
		}
		// a table's headings sort it
		if (section != Section.GENERAL && mouseY >= frame.contentTop && mouseY < listTop() && mouseX >= frame.contentLeft && mouseX < frame.contentRight) {
			int count = section == Section.ITEMS ? itemColumns.size() : mobColumns.size();
			int width = columnWidth(count), clicked = -1;
			for (int c = 0; c < count; c++)
				if (mouseX >= columnRight(c, count) - width && mouseX < columnRight(c, count))
					clicked = c;
			playClick();
			sortBy(clicked);
			return true;
		}
		if (frame.inContent(mouseX, mouseY) && mouseY >= listTop()) {
			int row = (int) ((mouseY - listTop() + scroll) / rowHeight());
			if (row >= 0 && row < rowCount()) {
				setFocused(null);
				chosen = row;
				narrateChosen();
				return true;
			}
		}
		return false;
	}

	/** Sorts by a column: largest first, then smallest first, then by name again; by name for -1. */
	private void sortBy(int column) {
		if (column < 0) {
			sortColumn = -1;
			sortOrder = -1;
		} else if (column != sortColumn) {
			sortColumn = column;
			sortOrder = -1;
		} else if (sortOrder < 0)
			sortOrder = 1;
		else {
			sortColumn = -1;
			sortOrder = -1;
		}
		chosen = -1;
	}

	private void playClick() {
		minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!loading && frame.inContent(mouseX, mouseY)) {
			scrollTo(scroll - scrollY * rowHeight() * 3);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	private void scrollTo(double to) {
		int most = Math.max(0, rowCount() * rowHeight() - (frame.contentBottom - listTop()));
		scroll = Math.max(0, Math.min(most, to));
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (key == GLFW.GLFW_KEY_F && hasControlDown() && !loading) {
			setFocused(search);
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && !query.isEmpty()) {
			search.setValue("");
			return true;
		}
		if (!loading && !(getFocused() instanceof EditBox)) {
			int count = rowCount(), page = Math.max(1, (frame.contentBottom - listTop()) / rowHeight() - 1);
			int to = switch (key) {
				case GLFW.GLFW_KEY_DOWN -> chosen + 1;
				case GLFW.GLFW_KEY_UP -> chosen < 0 ? 0 : chosen - 1;
				case GLFW.GLFW_KEY_PAGE_DOWN -> chosen + page;
				case GLFW.GLFW_KEY_PAGE_UP -> chosen - page;
				case GLFW.GLFW_KEY_HOME -> 0;
				case GLFW.GLFW_KEY_END -> count - 1;
				default -> Integer.MIN_VALUE;
			};
			if (to != Integer.MIN_VALUE && count > 0) {
				chosen = Math.max(0, Math.min(count - 1, to));
				// kept in view
				int y = chosen * rowHeight(), shown = frame.contentBottom - listTop();
				if (y < scroll)
					scrollTo(y);
				else if (y + rowHeight() > scroll + shown)
					scrollTo(y + rowHeight() - shown);
				narrateChosen();
				return true;
			}
		}
		return super.keyPressed(key, scanCode, modifiers);
	}

	/** Says the row the keyboard is on: its name and each figure. */
	private void narrateChosen() {
		Component said = switch (section) {
			case GENERAL -> {
				List<Stat<ResourceLocation>> rows = generalRows();
				if (chosen < 0 || chosen >= rows.size())
					yield null;
				Stat<ResourceLocation> stat = rows.get(chosen);
				yield Component.empty().append(name(stat)).append(": ").append(stat.format(stats.getValue(stat)));
			}
			case ITEMS -> said(tableRows(items, itemColumns, Item::getDescription), itemColumns, Item::getDescription);
			case MOBS -> said(tableRows(mobs, mobColumns, EntityType::getDescription), mobColumns, EntityType::getDescription);
		};
		if (said != null)
			minecraft.getNarrator().sayNow(said);
	}

	private <T> Component said(List<T> rows, List<Column<T>> columns, Function<T, Component> name) {
		if (chosen < 0 || chosen >= rows.size())
			return null;
		T row = rows.get(chosen);
		var line = Component.empty().append(name.apply(row));
		for (Column<T> column : columns) {
			int value = column.value().applyAsInt(row);
			if (value >= 0)
				line.append(", ").append(column.tooltip()).append(": ").append(StatFormatter.DEFAULT.format(value));
		}
		return line;
	}
}
