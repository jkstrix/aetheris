package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.menus.Journal.State;
import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuFrame;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.CriterionProgress;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.multiplayer.ClientAdvancements;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;

/**
 * The advancements screen of the modern menus: the Journal, the design the owner chose (2026-12-04). The tabs down the
 * sidebar under their mods' names, each with a ring of how far along it is; a Next up strip of the advancements closest
 * to done in every tab; filters (earned, in progress, challenges, not started) that dim the rest of the tree; the tree,
 * dragged to move and scrolled to zoom, with a minimap; and a card beside it with the tab's summary, or the steps of the
 * advancement clicked.
 * <p>
 * It extends the game's {@code AdvancementsScreen} so that what looks for that screen still finds it, and takes the
 * advancements from the game as the game's does, as their listener ({@link ClientAdvancements.Listener}); none of the
 * game's screen's own drawing, tabs or layout is used. The game only sends the advancements a player can see, so there
 * is no count of those still hidden.
 */
public final class AetherisAdvancementsScreen extends AdvancementsScreen {
	private enum Filter {
		ALL("all"), EARNED("earned"), PROGRESS("progress"), CHALLENGES("challenges"), OPEN("open");

		final String key;

		Filter(String key) {
			this.key = key;
		}
	}

	/** A tab: its root advancement, its mod's name, and its advancements with a display, the root first. */
	private static final class Tab {
		final AdvancementNode root;
		final DisplayInfo display;
		final String group;
		final List<Adv> advs = new ArrayList<>();

		Tab(AdvancementNode root, DisplayInfo display, String group) {
			this.root = root;
			this.display = display;
			this.group = group;
		}
	}

	/** An advancement shown: its place in its tab's tree, linked to the nearest one above it that is shown. */
	private static final class Adv {
		final AdvancementNode node;
		final DisplayInfo display;
		final Tab tab;
		Adv parent;
		final List<Adv> children = new ArrayList<>();

		Adv(AdvancementNode node, DisplayInfo display, Tab tab) {
			this.node = node;
			this.display = display;
			this.tab = tab;
		}
	}

	/** Steps done of all, and whether the game counts it earned. */
	private record Steps(int done, int total, boolean earned) {}

	/** Somewhere to click, found again each frame as it is drawn. */
	private record Hit(int left, int top, int right, int bottom, Runnable action) {
		boolean contains(double x, double y) {
			return x >= left && x < right && y >= top && y < bottom;
		}
	}

	private static final int SIDE_ITEM = 16, SIDE_HEAD = 15, NEXT_CARD = 28, CHIP = 14;
	/** The tree's spacing, in the view's pixels at a scale of 1, for each step of the game's layout. */
	private static final int X_STEP = 46, Y_STEP = 32, NODE = 11;
	private static final int GRID = 0xFF1B1D23, TREE_BACK = 0xFF0F1014, LINK = 0xFF343843, EARNED_FILL = 0xFF2A2416, PROGRESS_FILL = 0xFF1C1E25,
		OPEN_FILL = 0xFF131418, CARD_BACK = 0x990D0E11;

	private final Screen parent;
	private final ClientAdvancements advancements;
	private final Map<AdvancementHolder, AdvancementProgress> progress = new HashMap<>();
	private final MenuFrame frame = new MenuFrame();
	private final List<Hit> hits = new ArrayList<>();
	private List<Tab> tabs = List.of();
	private boolean dirty = true;
	private AdvancementHolder selectedRoot;
	private Tab tab;
	private Adv chosen;
	private Filter filter = Filter.ALL;
	private EditBox search;
	private String query = "";
	// the tree's view: its scale, and where the tree's origin is from the view's corner
	private double scale = 1, viewX, viewY;
	private boolean viewSet;
	private double sideScroll, cardScroll;
	private int cardHeight;
	// worked out by init
	private int treeLeft, treeTop, treeRight, treeBottom, cardLeft, nextTop, filtersTop;
	private boolean nextShown;
	// a press in the tree: where, and whether it has moved far enough to be a drag
	private boolean pressed, moved;
	private double pressX, pressY;

	public AetherisAdvancementsScreen(Screen parent, ClientAdvancements advancements) {
		super(advancements, parent);
		this.parent = parent;
		this.advancements = advancements;
	}

	// ---- the game's advancements, as their listener

	@Override
	public void onAddAdvancementRoot(AdvancementNode node) {
		dirty = true;
	}

	@Override
	public void onRemoveAdvancementRoot(AdvancementNode node) {
		dirty = true;
	}

	@Override
	public void onAddAdvancementTask(AdvancementNode node) {
		dirty = true;
	}

	@Override
	public void onRemoveAdvancementTask(AdvancementNode node) {
		dirty = true;
	}

	@Override
	public void onAdvancementsCleared() {
		progress.clear();
		dirty = true;
	}

	@Override
	public void onUpdateAdvancementProgress(AdvancementNode node, AdvancementProgress made) {
		progress.put(node.holder(), made);
	}

	@Override
	public void onSelectedTabChanged(AdvancementHolder root) {
		selectedRoot = root;
	}

	/** Builds the tabs again when the game has added or taken away advancements, and follows the tab the game has chosen. */
	private void refresh() {
		if (dirty) {
			dirty = false;
			Map<String, List<Tab>> groups = new LinkedHashMap<>();
			groups.put(groupName("minecraft"), new ArrayList<>());
			for (AdvancementNode root : advancements.getTree().roots()) {
				Optional<DisplayInfo> display = root.advancement().display();
				if (display.isEmpty())
					continue;
				Tab built = new Tab(root, display.get(), groupName(root.holder().id().getNamespace()));
				add(built, root, null);
				groups.computeIfAbsent(built.group, group -> new ArrayList<>()).add(built);
			}
			tabs = groups.values().stream().flatMap(List::stream).toList();
			if (chosen != null)
				chosen = find(chosen.node.holder());
		}
		Tab now = null;
		for (Tab each : tabs)
			if (each.root.holder().equals(selectedRoot))
				now = each;
		if (now == null && !tabs.isEmpty()) {
			now = tabs.get(0);
			advancements.setSelectedTab(now.root.holder(), true);
		}
		if (now != tab) {
			// (after a rebuild the same tab is a new object: its view and choice are kept)
			boolean same = tab != null && now != null && now.root.holder().equals(tab.root.holder());
			tab = now;
			if (!same) {
				chosen = null;
				viewSet = false;
				cardScroll = 0;
			}
		}
	}

	private static void add(Tab tab, AdvancementNode node, Adv above) {
		Adv next = above;
		Optional<DisplayInfo> display = node.advancement().display();
		if (display.isPresent()) {
			next = new Adv(node, display.get(), tab);
			next.parent = above;
			if (above != null)
				above.children.add(next);
			tab.advs.add(next);
		}
		for (AdvancementNode child : node.children())
			add(tab, child, next);
	}

	private Adv find(AdvancementHolder holder) {
		for (Tab each : tabs)
			for (Adv adv : each.advs)
				if (adv.node.holder().equals(holder))
					return adv;
		return null;
	}

	private static String groupName(String namespace) {
		if (namespace.equals("minecraft"))
			return "Minecraft";
		return ModList.get().getModContainerById(namespace).map(container -> container.getModInfo().getDisplayName()).orElse(namespace);
	}

	private Steps steps(Adv adv) {
		AdvancementProgress made = progress.get(adv.node.holder());
		AdvancementRequirements requirements = adv.node.advancement().requirements();
		int done = made == null ? 0 : requirements.count(name -> {
			CriterionProgress criterion = made.getCriterion(name);
			return criterion != null && criterion.isDone();
		});
		return new Steps(done, requirements.size(), made != null && made.isDone());
	}

	private State state(Adv adv) {
		Steps steps = steps(adv);
		return Journal.state(steps.done(), steps.earned());
	}

	/** When it was earned: when its last step was done. */
	private Instant earnedAt(Adv adv) {
		AdvancementProgress made = progress.get(adv.node.holder());
		if (made == null || !made.isDone())
			return null;
		Instant last = null;
		for (String name : made.getCompletedCriteria()) {
			CriterionProgress criterion = made.getCriterion(name);
			Instant at = criterion == null ? null : criterion.getObtained();
			if (at != null && (last == null || at.isAfter(last)))
				last = at;
		}
		return last;
	}

	private String date(Instant at) {
		if (at == null)
			return "";
		return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(minecraft.getLanguageManager().getJavaLocale())
			.format(at.atZone(ZoneId.systemDefault()));
	}

	private boolean passes(Adv adv, Filter by) {
		return switch (by) {
			case ALL -> true;
			case EARNED -> state(adv) == State.EARNED;
			case PROGRESS -> state(adv) == State.PROGRESS;
			case CHALLENGES -> adv.display.getType() == AdvancementType.CHALLENGE;
			case OPEN -> state(adv) == State.OPEN;
		};
	}

	private boolean searched(Adv adv) {
		return query.isEmpty() || Journal.matches(query, adv.display.getTitle().getString(), adv.display.getDescription().getString());
	}

	/** Whether an advancement is shown at full strength in the tree: it passes the filter and the search. */
	private boolean lit(Adv adv) {
		return passes(adv, filter) && searched(adv);
	}

	private boolean tabShown(Tab each) {
		if (query.isEmpty() || Journal.matches(query, each.display.getTitle().getString(), ""))
			return true;
		for (Adv adv : each.advs)
			if (searched(adv))
				return true;
		return false;
	}

	private int earnedCount(Tab each) {
		int earned = 0;
		for (Adv adv : each.advs)
			if (steps(adv).earned())
				earned++;
		return earned;
	}

	private static int percent(int earned, int total) {
		return total == 0 ? 0 : (int) Math.floor(100.0 * earned / total);
	}

	private List<Adv> nextUp(int most) {
		List<Adv> all = new ArrayList<>();
		Map<Adv, Double> closeness = new HashMap<>();
		for (Tab each : tabs)
			for (Adv adv : each.advs) {
				Steps steps = steps(adv);
				double close = Journal.closeness(steps.done(), steps.total(), steps.earned());
				if (close >= 0) {
					all.add(adv);
					closeness.put(adv, close);
				}
			}
		all.sort(Comparator.comparingDouble((Adv adv) -> closeness.get(adv)).reversed());
		return all.subList(0, Math.min(most, all.size()));
	}

	// ---- layout

	@Override
	protected void init() {
		// (wide, as the mockup: the tree wants the room)
		frame.layout(width, height, 1180);
		int panelWidth = frame.right - frame.left;
		frame.sidebarRight = frame.left + Math.max(110, Math.min(170, panelWidth / 6));
		frame.contentLeft = frame.sidebarRight + 10;
		advancements.setListener(this);
		refresh();
		int searchWidth = Math.max(80, Math.min(170, (frame.contentRight - frame.contentLeft) / 3));
		search = addRenderableWidget(new EditBox(font, frame.contentRight - searchWidth, frame.top + 5, searchWidth, 16, Component.translatable("aetheris.advancements.search")));
		search.setHint(Component.translatable("aetheris.advancements.search").withColor(DIM));
		search.setMaxLength(64);
		search.setValue(query);
		search.setResponder(text -> {
			query = text.trim();
			sideScroll = 0;
		});
		addRenderableWidget(new MenuButton(frame.contentRight - 90, frame.bottom - 24, 90, 20, CommonComponents.GUI_DONE, pressedButton -> onClose()));
		// the Next up strip folds away when the window is short, so the tree keeps its room
		int room = frame.contentBottom - frame.contentTop;
		nextShown = room >= 230;
		int y = frame.contentTop;
		if (nextShown) {
			nextTop = y;
			y += 13 + NEXT_CARD + 7;
		}
		filtersTop = y;
		y += CHIP + 6;
		treeTop = y;
		treeBottom = frame.contentBottom;
		int contentWidth = frame.contentRight - frame.contentLeft;
		cardLeft = frame.contentRight - Math.max(140, Math.min(220, contentWidth * 3 / 10));
		treeLeft = frame.contentLeft;
		treeRight = cardLeft;
		viewSet = false;
	}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	@Override
	protected void setInitialFocus() {
		// (the keyboard goes to the tabs: the arrow keys move through them)
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}

	private void fit(boolean whole) {
		if (tab == null || tab.advs.isEmpty())
			return;
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		for (Adv adv : tab.advs) {
			minX = Math.min(minX, worldX(adv));
			maxX = Math.max(maxX, worldX(adv));
			minY = Math.min(minY, worldY(adv));
			maxY = Math.max(maxY, worldY(adv));
		}
		double[] view = Journal.fit(minX, minY, maxX, maxY, worldY(tab.advs.get(0)), tab.advs.size(), treeRight - treeLeft, treeBottom - treeTop, whole);
		scale = view[0];
		viewX = view[1];
		viewY = view[2];
		viewSet = true;
	}

	private static double worldX(Adv adv) {
		return adv.display.getX() * X_STEP;
	}

	private static double worldY(Adv adv) {
		return adv.display.getY() * Y_STEP;
	}

	private int screenX(Adv adv) {
		return (int) Math.round(treeLeft + viewX + worldX(adv) * scale);
	}

	private int screenY(Adv adv) {
		return (int) Math.round(treeTop + viewY + worldY(adv) * scale);
	}

	private int half() {
		return Math.max(4, (int) Math.round(NODE * scale));
	}

	private void zoomAt(double x, double y, double factor) {
		double next = Journal.zoomed(scale, factor);
		double localX = x - treeLeft, localY = y - treeTop;
		viewX = localX - (localX - viewX) * (next / scale);
		viewY = localY - (localY - viewY) * (next / scale);
		scale = next;
	}

	private void centreOn(Adv adv) {
		viewX = (treeRight - treeLeft) / 2.0 - worldX(adv) * scale;
		viewY = (treeBottom - treeTop) / 2.0 - worldY(adv) * scale;
	}

	private void chooseTab(Tab each) {
		if (each == null)
			return;
		advancements.setSelectedTab(each.root.holder(), true);
		refresh();
		int earned = earnedCount(each);
		minecraft.getNarrator().sayNow(Component.empty().append(each.display.getTitle()).append(", ")
			.append(Component.translatable("aetheris.advancements.tabCount", earned, each.advs.size(), percent(earned, each.advs.size()))));
	}

	private void choose(Adv adv) {
		if (adv == null) {
			chosen = null;
			cardScroll = 0;
			return;
		}
		if (tab == null || !adv.tab.root.holder().equals(tab.root.holder())) {
			advancements.setSelectedTab(adv.tab.root.holder(), true);
			refresh();
			if (!viewSet)
				fit(false);
			centreOn(adv);
		}
		chosen = adv;
		cardScroll = 0;
		minecraft.getNarrator().sayNow(Component.empty().append(adv.display.getTitle()).append(", ").append(status(adv)));
	}

	// ---- drawing

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		frame.background(graphics);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// (the game's screen's own drawing is not used: the base screen's, as Screen draws it)
		refresh();
		hits.clear();
		renderBackground(graphics, mouseX, mouseY, partialTick);
		for (Renderable renderable : renderables)
			renderable.render(graphics, mouseX, mouseY, partialTick);
		Component header = getTitle();
		if (tab != null) {
			int earned = earnedCount(tab);
			header = Component.empty().append(tab.display.getTitle()).append(" · ")
				.append(Component.translatable("aetheris.advancements.tabCount", earned, tab.advs.size(), percent(earned, tab.advs.size())));
		}
		frame.titles(graphics, font, getTitle(), header, search.getX());
		drawSidebar(graphics, mouseX, mouseY);
		int all = 0, earnedAll = 0;
		for (Tab each : tabs) {
			all += each.advs.size();
			earnedAll += earnedCount(each);
		}
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.advancements.total", earnedAll, all, tabs.size()), frame.contentRight - 100 - frame.contentLeft),
			frame.contentLeft, frame.bottom - 18, DIM, false);
		if (tab == null) {
			int middle = (frame.contentLeft + frame.contentRight) / 2, y = (frame.contentTop + frame.contentBottom) / 2 - 10;
			graphics.drawCenteredString(font, Component.translatable("advancements.empty"), middle, y, TEXT_SOFT);
			graphics.drawCenteredString(font, Component.translatable("advancements.sad_label"), middle, y + 14, DIM);
			return;
		}
		if (!viewSet)
			fit(false);
		if (nextShown)
			drawNextUp(graphics, mouseX, mouseY);
		drawFilters(graphics, mouseX, mouseY);
		Adv hovered = drawTree(graphics, mouseX, mouseY);
		drawCard(graphics, mouseX, mouseY);
		if (hovered != null)
			setTooltipForNextRenderPass(List.of(hovered.display.getTitle().getVisualOrderText(),
				Component.empty().append(typeName(hovered.display.getType())).append(" · ").append(status(hovered)).withColor(SUBTLE).getVisualOrderText()));
	}

	private static Component typeName(AdvancementType type) {
		return Component.translatable("aetheris.advancements." + type.getSerializedName());
	}

	/** "Earned on 3 Dec 2026", "3 of 5 steps", or "Not started". */
	private Component status(Adv adv) {
		Steps steps = steps(adv);
		return switch (Journal.state(steps.done(), steps.earned())) {
			case EARNED -> {
				String when = date(earnedAt(adv));
				yield when.isEmpty() ? Component.translatable("aetheris.advancements.earned") : Component.translatable("aetheris.advancements.earnedOn", when);
			}
			case PROGRESS -> Component.translatable("aetheris.advancements.steps", steps.done(), steps.total());
			case OPEN -> Component.translatable("aetheris.advancements.open");
		};
	}

	// the sidebar: each mod's tabs under its name, each with a ring and its percentage

	private record SideRow(Tab tab, String group, int y) {}

	private List<SideRow> sideRows() {
		List<SideRow> rows = new ArrayList<>();
		boolean groups = tabs.stream().map(each -> each.group).distinct().count() > 1;
		String group = null;
		int y = 0;
		for (Tab each : tabs) {
			if (!tabShown(each))
				continue;
			if (groups && !each.group.equals(group)) {
				group = each.group;
				if (!rows.isEmpty())
					y += 6;
				rows.add(new SideRow(null, group, y));
				y += SIDE_HEAD;
			}
			rows.add(new SideRow(each, null, y));
			y += SIDE_ITEM;
		}
		return rows;
	}

	private int sideHeight(List<SideRow> rows) {
		return rows.isEmpty() ? 0 : rows.get(rows.size() - 1).y() + SIDE_ITEM;
	}

	private void drawSidebar(GuiGraphics graphics, int mouseX, int mouseY) {
		List<SideRow> rows = sideRows();
		int left = frame.left, right = frame.sidebarRight, top = frame.contentTop, bottom = frame.bottom - 6;
		sideScroll = Math.max(0, Math.min(sideScroll, Math.max(0, sideHeight(rows) - (bottom - top))));
		graphics.enableScissor(left, top, right, bottom);
		int percentWidth = font.width("100%");
		for (SideRow row : rows) {
			int y = top + row.y() - (int) sideScroll;
			if (y + SIDE_ITEM < top || y > bottom)
				continue;
			if (row.tab() == null) {
				graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(row.group()), right - left - 14), left + 8, y + 5, SUBTLE, false);
				continue;
			}
			Tab each = row.tab();
			boolean isChosen = each == tab;
			boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + SIDE_ITEM && mouseY >= top && mouseY < bottom;
			if (isChosen) {
				graphics.fill(left, y, right, y + SIDE_ITEM, SELECTED);
				graphics.fill(left, y, left + 2, y + SIDE_ITEM, ACCENT);
			} else if (hovered)
				graphics.fill(left, y, right, y + SIDE_ITEM, HOVER);
			smallItem(graphics, each.display.getIcon(), left + 7, y + 2);
			int earned = earnedCount(each), share = percent(earned, each.advs.size());
			String percentText = share + "%";
			graphics.drawString(font, percentText, right - 6 - font.width(percentText), y + 4, share == 100 ? ACCENT : SUBTLE, false);
			int ringCentre = right - 6 - percentWidth - 8;
			ring(graphics, ringCentre, y + 8, 5, 2, each.advs.isEmpty() ? 0 : (double) earned / each.advs.size());
			graphics.drawString(font, MenuDraw.ellipsis(font, each.display.getTitle(), ringCentre - 8 - (left + 22)), left + 22, y + 4, isChosen ? TEXT : TEXT_SIDE, false);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right - 3, top, bottom, sideHeight(rows), sideScroll);
	}

	/** An item drawn at three quarters of its size, 12 pixels square. */
	private static void smallItem(GuiGraphics graphics, ItemStack stack, int x, int y) {
		graphics.pose().pushPose();
		graphics.pose().translate(x, y, 0);
		graphics.pose().scale(0.75f, 0.75f, 1);
		graphics.renderFakeItem(stack, 0, 0);
		graphics.pose().popPose();
	}

	/** A ring of {@code radius} and {@code thickness}, filled clockwise from the top to {@code share}, row by row. */
	private static void ring(GuiGraphics graphics, int centreX, int centreY, int radius, int thickness, double share) {
		for (int dy = -radius; dy < radius; dy++) {
			int runStart = 0, runColour = 0;
			for (int dx = -radius; dx <= radius; dx++) {
				int colour = 0;
				if (dx < radius) {
					double px = dx + 0.5, py = dy + 0.5, distance = Math.sqrt(px * px + py * py);
					if (distance <= radius && distance >= radius - thickness) {
						double angle = Math.atan2(px, -py);
						if (angle < 0)
							angle += Math.PI * 2;
						colour = angle / (Math.PI * 2) < share ? ACCENT : PANEL_EDGE;
					}
				}
				if (colour != runColour) {
					if (runColour != 0)
						graphics.fill(centreX + runStart, centreY + dy, centreX + dx, centreY + dy + 1, runColour);
					runStart = dx;
					runColour = colour;
				}
			}
		}
	}

	// Next up: the advancements closest to done, in every tab

	private void drawNextUp(GuiGraphics graphics, int mouseX, int mouseY) {
		int left = frame.contentLeft, right = frame.contentRight, y = nextTop;
		Component title = Component.translatable("aetheris.advancements.next");
		Component note = Component.translatable("aetheris.advancements.next.note");
		graphics.drawString(font, title, left, y + 1, ACCENT, false);
		int noteX = left + font.width(title) + 6;
		graphics.drawString(font, note, noteX, y + 1, DIM, false);
		graphics.fill(noteX + font.width(note) + 6, y + 5, right, y + 6, PANEL_EDGE);
		int cardsTop = y + 13;
		int count = Math.max(2, Math.min(4, (right - left) / 130));
		List<Adv> next = nextUp(count);
		if (next.isEmpty()) {
			graphics.drawString(font, Component.translatable("aetheris.advancements.next.none"), left, cardsTop + 10, DIM, false);
			return;
		}
		int gap = 6, cardWidth = (right - left - (count - 1) * gap) / count;
		for (int i = 0; i < next.size(); i++) {
			Adv adv = next.get(i);
			Steps steps = steps(adv);
			int x = left + i * (cardWidth + gap);
			boolean hovered = mouseX >= x && mouseX < x + cardWidth && mouseY >= cardsTop && mouseY < cardsTop + NEXT_CARD;
			graphics.fill(x, cardsTop, x + cardWidth, cardsTop + NEXT_CARD, hovered ? CONTROL_HOVER : CONTROL_EDGE);
			graphics.fill(x + 1, cardsTop + 1, x + cardWidth - 1, cardsTop + NEXT_CARD - 1, CONTROL);
			graphics.renderFakeItem(adv.display.getIcon(), x + 5, cardsTop + 6);
			int textX = x + 26, textWidth = cardWidth - 30;
			graphics.drawString(font, MenuDraw.ellipsis(font, adv.display.getTitle(), textWidth), textX, cardsTop + 4, TEXT, false);
			Component under = Component.empty().append(adv.tab.display.getTitle()).append(" · ")
				.append(Component.translatable("aetheris.advancements.steps", steps.done(), steps.total()));
			graphics.drawString(font, MenuDraw.ellipsis(font, under, textWidth), textX, cardsTop + 13, DIM, false);
			MenuDraw.progressBar(graphics, textX, cardsTop + 23, textWidth, (double) steps.done() / steps.total());
			hits.add(new Hit(x, cardsTop, x + cardWidth, cardsTop + NEXT_CARD, () -> choose(adv)));
		}
	}

	// the filters, each with how many of the tab's advancements pass it

	private void drawFilters(GuiGraphics graphics, int mouseX, int mouseY) {
		int x = frame.contentLeft, y = filtersTop;
		for (Filter each : Filter.values()) {
			Component label = Component.translatable("aetheris.advancements.filter." + each.key);
			int count = 0;
			for (Adv adv : tab.advs)
				if (passes(adv, each))
					count++;
			String countText = String.valueOf(count);
			int chipWidth = font.width(label) + 5 + font.width(countText) + 14;
			if (x + chipWidth > frame.contentRight)
				break;
			boolean on = each == filter;
			boolean hovered = mouseX >= x && mouseX < x + chipWidth && mouseY >= y && mouseY < y + CHIP;
			graphics.fill(x, y, x + chipWidth, y + CHIP, on ? ACCENT : hovered ? CONTROL_HOVER : CONTROL_EDGE);
			graphics.fill(x + 1, y + 1, x + chipWidth - 1, y + CHIP - 1, CONTROL);
			graphics.drawString(font, label, x + 7, y + 3, on ? TEXT : TEXT_SIDE, false);
			graphics.drawString(font, countText, x + 7 + font.width(label) + 5, y + 3, on ? ACCENT : DIM, false);
			Filter chosenFilter = each;
			hits.add(new Hit(x, y, x + chipWidth, y + CHIP, () -> filter = chosenFilter));
			x += chipWidth + 6;
		}
	}

	// the tree

	/** Draws the tree; returns the advancement under the pointer, for its tooltip, or null. */
	private Adv drawTree(GuiGraphics graphics, int mouseX, int mouseY) {
		int left = treeLeft, top = treeTop, right = treeRight, bottom = treeBottom;
		graphics.fill(frame.contentLeft, top - 1, frame.contentRight, top, PANEL_EDGE);
		graphics.fill(left, top, right, bottom, TREE_BACK);
		graphics.enableScissor(left, top, right, bottom);
		double gridX = 28 * scale, gridY = 20 * scale;
		if (gridX >= 8) {
			for (double x = left + floorMod(viewX, gridX); x < right; x += gridX)
				graphics.fill((int) x, top, (int) x + 1, bottom, GRID);
			for (double y = top + floorMod(viewY, gridY); y < bottom; y += gridY)
				graphics.fill(left, (int) y, right, (int) y + 1, GRID);
		}
		int half = half();
		boolean inTree = mouseX >= left && mouseX < right && mouseY >= top && mouseY < bottom;
		// links first, under the nodes
		for (Adv adv : tab.advs) {
			if (adv.parent == null)
				continue;
			int x1 = screenX(adv.parent) + half + 1, y1 = screenY(adv.parent), x2 = screenX(adv) - half - 1, y2 = screenY(adv);
			int colour = steps(adv).earned() ? ACCENT : LINK;
			if (!lit(adv))
				colour = colour & 0xFFFFFF | 0x30000000;
			int middle = (x1 + x2) / 2;
			graphics.fill(Math.min(x1, middle), y1, Math.max(x1, middle) + 1, y1 + 1, colour);
			graphics.fill(middle, Math.min(y1, y2), middle + 1, Math.max(y1, y2) + 1, colour);
			graphics.fill(Math.min(middle, x2), y2, Math.max(middle, x2) + 1, y2 + 1, colour);
		}
		Adv hovered = null;
		boolean overTools = overTools(mouseX, mouseY) || overMinimap(mouseX, mouseY);
		for (Adv adv : tab.advs) {
			int x = screenX(adv), y = screenY(adv);
			if (x + half + 6 < left || x - half - 6 > right || y + half + 8 < top || y - half - 6 > bottom)
				continue;
			boolean over = inTree && !overTools && !pressedMoving() && Math.abs(mouseX - x) <= half + 2 && Math.abs(mouseY - y) <= half + 2;
			if (over)
				hovered = adv;
			drawNode(graphics, adv, x, y, half, over);
		}
		drawTools(graphics, mouseX, mouseY);
		drawMinimap(graphics);
		graphics.disableScissor();
		return hovered;
	}

	private boolean pressedMoving() {
		return pressed && moved;
	}

	private static double floorMod(double value, double step) {
		double mod = value % step;
		return mod < 0 ? mod + step : mod;
	}

	private void drawNode(GuiGraphics graphics, Adv adv, int x, int y, int half, boolean hovered) {
		Steps steps = steps(adv);
		State state = Journal.state(steps.done(), steps.earned());
		int edge = switch (state) {
			case EARNED -> ACCENT;
			case PROGRESS -> SUBTLE;
			case OPEN -> CONTROL_EDGE;
		};
		int fill = switch (state) {
			case EARNED -> EARNED_FILL;
			case PROGRESS -> PROGRESS_FILL;
			case OPEN -> OPEN_FILL;
		};
		if (hovered)
			edge = TEXT;
		AdvancementType type = adv.display.getType();
		if (type == AdvancementType.GOAL)
			octagon(graphics, x, y, half, Math.max(2, half / 2), edge, fill);
		else if (type == AdvancementType.CHALLENGE) {
			int outer = half + Math.max(2, (int) Math.round(3 * scale));
			outline(graphics, x - outer, y - outer, x + outer + 1, y + outer + 1, edge);
			box(graphics, x, y, half - 1, edge, fill);
		} else
			box(graphics, x, y, half, edge, fill);
		if (scale >= 0.45) {
			graphics.pose().pushPose();
			graphics.pose().translate(x, y, 0);
			float size = (float) scale;
			graphics.pose().scale(size, size, 1);
			graphics.renderFakeItem(adv.display.getIcon(), -8, -8);
			graphics.pose().popPose();
		}
		// over the item (which is drawn nearer): the not started greyed, the dimmed faded, the chosen marked
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 300);
		if (state == State.OPEN)
			graphics.fill(x - half + 1, y - half + 1, x + half, y + half, 0x99131418);
		if (state == State.PROGRESS && steps.total() > 1) {
			int barTop = y + half + Math.max(2, (int) Math.round(4 * scale));
			graphics.fill(x - half, barTop, x + half + 1, barTop + 2, PANEL_EDGE);
			graphics.fill(x - half, barTop, x - half + Math.max(1, (int) Math.round((2 * half + 1) * (double) steps.done() / steps.total())), barTop + 2, ACCENT);
		}
		if (adv == chosen)
			dashed(graphics, x - half - Math.max(3, (int) Math.round(6 * scale)), y - half - Math.max(3, (int) Math.round(6 * scale)),
				x + half + 1 + Math.max(3, (int) Math.round(6 * scale)), y + half + 1 + Math.max(3, (int) Math.round(6 * scale)), TEXT);
		if (!lit(adv)) {
			int out = half + Math.max(3, (int) Math.round(6 * scale));
			graphics.fill(x - out, y - out, x + out + 1, y + out + 1 + 4, 0xDB0F1014);
		}
		graphics.pose().popPose();
	}

	private static void box(GuiGraphics graphics, int x, int y, int half, int edge, int fill) {
		graphics.fill(x - half, y - half, x + half + 1, y + half + 1, edge);
		graphics.fill(x - half + 1, y - half + 1, x + half, y + half, fill);
	}

	private static void outline(GuiGraphics graphics, int left, int top, int right, int bottom, int colour) {
		graphics.fill(left, top, right, top + 1, colour);
		graphics.fill(left, bottom - 1, right, bottom, colour);
		graphics.fill(left, top, left + 1, bottom, colour);
		graphics.fill(right - 1, top, right, bottom, colour);
	}

	private static void dashed(GuiGraphics graphics, int left, int top, int right, int bottom, int colour) {
		for (int x = left; x < right; x += 5) {
			graphics.fill(x, top, Math.min(right, x + 3), top + 1, colour);
			graphics.fill(x, bottom - 1, Math.min(right, x + 3), bottom, colour);
		}
		for (int y = top; y < bottom; y += 5) {
			graphics.fill(left, y, left + 1, Math.min(bottom, y + 3), colour);
			graphics.fill(right - 1, y, right, Math.min(bottom, y + 3), colour);
		}
	}

	/** A goal's shape: a square with its corners cut by {@code cut}, drawn row by row. */
	private static void octagon(GuiGraphics graphics, int x, int y, int half, int cut, int edge, int fill) {
		for (int dy = -half; dy <= half; dy++) {
			int fromEdge = Math.min(dy + half, half - dy);
			int inset = Math.max(0, cut - fromEdge);
			int left = x - half + inset, right = x + half + 1 - inset;
			if (dy == -half || dy == half) {
				graphics.fill(left, y + dy, right, y + dy + 1, edge);
				continue;
			}
			// the diagonal steps join the rows above and below them
			int nextInset = Math.max(0, cut - Math.min(dy + 1 + half, half - dy - 1));
			int priorInset = Math.max(0, cut - Math.min(dy - 1 + half, half - dy + 1));
			int edgeWidth = Math.max(1, Math.max(Math.abs(inset - nextInset), Math.abs(inset - priorInset)));
			graphics.fill(left, y + dy, left + edgeWidth, y + dy + 1, edge);
			graphics.fill(right - edgeWidth, y + dy, right, y + dy + 1, edge);
			graphics.fill(left + edgeWidth, y + dy, right - edgeWidth, y + dy + 1, fill);
		}
	}

	// the zoom buttons and the minimap, over the tree's corners

	private int toolsTop() {
		return treeBottom - 20;
	}

	private int[] toolEdges() {
		int x = treeLeft + 6;
		int fitWidth = font.width(Component.translatable("aetheris.advancements.fit")) + 10;
		return new int[] { x, x + 15, x + 17, x + 32, x + 34, x + 34 + fitWidth };
	}

	private boolean overTools(double mouseX, double mouseY) {
		int[] edges = toolEdges();
		return mouseY >= toolsTop() && mouseY < toolsTop() + 14 && mouseX >= edges[0] && mouseX < edges[5];
	}

	private void drawTools(GuiGraphics graphics, int mouseX, int mouseY) {
		int[] edges = toolEdges();
		Component[] labels = { Component.literal("+"), Component.literal("−"), Component.translatable("aetheris.advancements.fit") };
		Runnable[] actions = { () -> zoomAt((treeLeft + treeRight) / 2.0, (treeTop + treeBottom) / 2.0, 1.25),
			() -> zoomAt((treeLeft + treeRight) / 2.0, (treeTop + treeBottom) / 2.0, 0.8), () -> fit(true) };
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 300);
		int top = toolsTop();
		for (int i = 0; i < 3; i++) {
			int x0 = edges[i * 2], x1 = edges[i * 2 + 1];
			boolean hovered = mouseX >= x0 && mouseX < x1 && mouseY >= top && mouseY < top + 14;
			MenuDraw.buttonFace(graphics, x0, top, x1 - x0, 14, true, hovered, false);
			graphics.drawCenteredString(font, labels[i], (x0 + x1) / 2, top + 3, TEXT_SOFT);
			hits.add(new Hit(x0, top, x1, top + 14, actions[i]));
		}
		graphics.pose().popPose();
	}

	private static final int MINI_WIDTH = 84, MINI_HEIGHT = 50;

	private boolean minimapShown() {
		return treeRight - treeLeft >= 220 && treeBottom - treeTop >= 110;
	}

	private boolean overMinimap(double mouseX, double mouseY) {
		int x = treeRight - MINI_WIDTH - 6, y = treeBottom - MINI_HEIGHT - 6;
		return minimapShown() && mouseX >= x && mouseX < x + MINI_WIDTH && mouseY >= y && mouseY < y + MINI_HEIGHT;
	}

	/** The minimap's scale and offset {scale, x, y}, from the tree's place to the minimap's. */
	private double[] minimapMapping() {
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		for (Adv adv : tab.advs) {
			minX = Math.min(minX, worldX(adv));
			maxX = Math.max(maxX, worldX(adv));
			minY = Math.min(minY, worldY(adv));
			maxY = Math.max(maxY, worldY(adv));
		}
		double mapScale = Math.min(Math.min((MINI_WIDTH - 10) / Math.max(1, maxX - minX), (MINI_HEIGHT - 10) / Math.max(1, maxY - minY)), 0.25);
		int boxX = treeRight - MINI_WIDTH - 6, boxY = treeBottom - MINI_HEIGHT - 6;
		return new double[] { mapScale, boxX + MINI_WIDTH / 2.0 - (minX + maxX) / 2 * mapScale, boxY + MINI_HEIGHT / 2.0 - (minY + maxY) / 2 * mapScale };
	}

	private void drawMinimap(GuiGraphics graphics) {
		if (!minimapShown() || tab.advs.isEmpty())
			return;
		int boxX = treeRight - MINI_WIDTH - 6, boxY = treeBottom - MINI_HEIGHT - 6;
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 300);
		graphics.fill(boxX, boxY, boxX + MINI_WIDTH, boxY + MINI_HEIGHT, PANEL_EDGE);
		graphics.fill(boxX + 1, boxY + 1, boxX + MINI_WIDTH - 1, boxY + MINI_HEIGHT - 1, 0xEB0D0E11);
		double[] map = minimapMapping();
		for (Adv adv : tab.advs) {
			int x = (int) Math.round(worldX(adv) * map[0] + map[1]), y = (int) Math.round(worldY(adv) * map[0] + map[2]);
			int colour = switch (state(adv)) {
				case EARNED -> ACCENT;
				case PROGRESS -> SUBTLE;
				case OPEN -> CONTROL_EDGE;
			};
			graphics.fill(x - 1, y - 1, x + 1, y + 1, colour);
		}
		// what the view shows, cut to the box
		int vx0 = (int) Math.round(-viewX / scale * map[0] + map[1]), vy0 = (int) Math.round(-viewY / scale * map[0] + map[2]);
		int vx1 = (int) Math.round((treeRight - treeLeft - viewX) / scale * map[0] + map[1]), vy1 = (int) Math.round((treeBottom - treeTop - viewY) / scale * map[0] + map[2]);
		vx0 = Math.max(boxX + 1, vx0);
		vy0 = Math.max(boxY + 1, vy0);
		vx1 = Math.min(boxX + MINI_WIDTH - 1, vx1);
		vy1 = Math.min(boxY + MINI_HEIGHT - 1, vy1);
		if (vx1 > vx0 && vy1 > vy0)
			outline(graphics, vx0, vy0, vx1, vy1, 0xC0F2F2F2);
		graphics.pose().popPose();
	}

	// the card: the tab's summary, or the advancement chosen

	private void drawCard(GuiGraphics graphics, int mouseX, int mouseY) {
		int left = cardLeft, right = frame.contentRight, top = treeTop, bottom = treeBottom;
		graphics.fill(left, top, right, bottom, CARD_BACK);
		graphics.fill(left, top, left + 1, bottom, PANEL_EDGE);
		cardScroll = Math.max(0, Math.min(cardScroll, Math.max(0, cardHeight - (bottom - top))));
		graphics.enableScissor(left + 1, top, right, bottom);
		int start = top + 8 - (int) cardScroll;
		int end = chosen != null ? drawDetail(graphics, chosen, left + 9, start, right - 8, mouseX, mouseY) : drawSummary(graphics, left + 9, start, right - 8, mouseX, mouseY);
		cardHeight = end - start + 16;
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right - 3, top, bottom, cardHeight, cardScroll);
	}

	/** A heading in the card: the name in the accent, a dim note after it, and a rule to the right. */
	private int cardHeading(GuiGraphics graphics, Component name, Component note, int x, int y, int right) {
		graphics.drawString(font, name, x, y, ACCENT, false);
		int after = x + font.width(name) + 5;
		if (note != null) {
			graphics.drawString(font, note, after, y, DIM, false);
			after += font.width(note) + 5;
		}
		if (after < right)
			graphics.fill(after, y + 4, right, y + 5, PANEL_EDGE);
		return y + 14;
	}

	private boolean cardHovered(int mouseX, int mouseY, int top, int bottom) {
		return mouseX >= cardLeft && mouseX < frame.contentRight && mouseY >= Math.max(top, treeTop) && mouseY < Math.min(bottom, treeBottom);
	}

	private int drawSummary(GuiGraphics graphics, int x, int y, int right, int mouseX, int mouseY) {
		int earned = earnedCount(tab), total = tab.advs.size();
		ring(graphics, x + 17, y + 17, 17, 4, total == 0 ? 0 : (double) earned / total);
		int textX = x + 42;
		graphics.drawString(font, percent(earned, total) + "%", textX, y + 4, TEXT, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, tab.display.getTitle(), right - textX), textX, y + 14, SUBTLE, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.advancements.earnedCount", earned, total), right - textX), textX, y + 24, DIM, false);
		y += 44;
		y = cardHeading(graphics, Component.translatable("aetheris.advancements.thisTab"), null, x, y, right);
		for (AdvancementType type : new AdvancementType[] { AdvancementType.TASK, AdvancementType.GOAL, AdvancementType.CHALLENGE }) {
			int all = 0, got = 0;
			for (Adv adv : tab.advs)
				if (adv.display.getType() == type) {
					all++;
					if (steps(adv).earned())
						got++;
				}
			y = statLine(graphics, Component.translatable("aetheris.advancements." + type.getSerializedName() + "s"),
				Component.translatable("aetheris.advancements.of", got, all), x, y, right);
		}
		int inProgress = 0;
		for (Adv adv : tab.advs)
			if (state(adv) == State.PROGRESS)
				inProgress++;
		y = statLine(graphics, Component.translatable("aetheris.advancements.filter.progress"), Component.literal(String.valueOf(inProgress)), x, y, right);
		y += 6;
		y = cardHeading(graphics, Component.translatable("aetheris.advancements.recent"), null, x, y, right);
		List<Adv> recent = new ArrayList<>();
		Map<Adv, Instant> when = new HashMap<>();
		for (Adv adv : tab.advs) {
			Instant at = earnedAt(adv);
			if (at != null) {
				recent.add(adv);
				when.put(adv, at);
			}
		}
		recent.sort(Comparator.comparing((Adv adv) -> when.get(adv)).reversed());
		if (recent.isEmpty()) {
			graphics.drawString(font, Component.translatable("aetheris.advancements.recent.none"), x, y, DIM, false);
			return y + 12;
		}
		for (Adv adv : recent.subList(0, Math.min(5, recent.size()))) {
			boolean hovered = cardHovered(mouseX, mouseY, y - 2, y + 13) && mouseX >= x - 4;
			if (hovered)
				graphics.fill(x - 4, y - 2, right + 2, y + 13, HOVER);
			smallItem(graphics, adv.display.getIcon(), x, y - 1);
			String day = date(when.get(adv));
			int dayWidth = font.width(day);
			graphics.drawString(font, day, right - dayWidth, y + 2, DIM, false);
			graphics.drawString(font, MenuDraw.ellipsis(font, adv.display.getTitle(), right - dayWidth - 6 - (x + 16)), x + 16, y + 2, TEXT_SIDE, false);
			if (y + 13 > treeTop && y - 2 < treeBottom)
				hits.add(new Hit(cardLeft, Math.max(treeTop, y - 2), frame.contentRight, Math.min(treeBottom, y + 13), () -> {
					choose(adv);
					centreOn(adv);
				}));
			y += 15;
		}
		return y;
	}

	private int statLine(GuiGraphics graphics, Component name, Component value, int x, int y, int right) {
		graphics.drawString(font, name, x, y, SUBTLE, false);
		graphics.drawString(font, value, right - font.width(value), y, TEXT_SIDE, false);
		return y + 11;
	}

	private int drawDetail(GuiGraphics graphics, Adv adv, int x, int y, int right, int mouseX, int mouseY) {
		Steps steps = steps(adv);
		State state = Journal.state(steps.done(), steps.earned());
		boolean challenge = adv.display.getType() == AdvancementType.CHALLENGE;
		int boxX = x + (challenge ? 2 : 0), boxY = y + (challenge ? 2 : 0);
		if (challenge)
			outline(graphics, boxX - 2, boxY - 2, boxX + 28, boxY + 28, state == State.EARNED ? ACCENT : CONTROL_EDGE);
		graphics.fill(boxX, boxY, boxX + 26, boxY + 26, state == State.EARNED ? ACCENT : CONTROL_EDGE);
		graphics.fill(boxX + 1, boxY + 1, boxX + 25, boxY + 25, state == State.EARNED ? EARNED_FILL : OPEN_FILL);
		graphics.renderFakeItem(adv.display.getIcon(), boxX + 5, boxY + 5);
		int textX = x + 34, textWidth = right - textX;
		List<FormattedCharSequence> title = font.split(adv.display.getTitle(), Math.max(20, textWidth));
		int lineY = y + 1;
		for (int i = 0; i < Math.min(2, title.size()); i++, lineY += 10)
			graphics.drawString(font, title.get(i), textX, lineY, TEXT, false);
		// the kind as a chip, then the tab's name
		Component kind = typeName(adv.display.getType());
		int chipColour = switch (adv.display.getType()) {
			case TASK -> 0xFF2F343D;
			case GOAL -> 0xFF2F5A3B;
			case CHALLENGE -> 0xFF6A5222;
		};
		int chipWidth = font.width(kind) + 6;
		graphics.fill(textX, lineY, textX + chipWidth, lineY + 11, chipColour);
		graphics.drawString(font, kind, textX + 3, lineY + 2, 0xFFE8E8E8, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, adv.tab.display.getTitle(), right - textX - chipWidth - 5), textX + chipWidth + 5, lineY + 2, SUBTLE, false);
		y = Math.max(lineY + 14, y + (challenge ? 34 : 30)) + 2;
		for (FormattedCharSequence line : font.split(adv.display.getDescription(), Math.max(20, right - x))) {
			graphics.drawString(font, line, x, y, TEXT_SOFT, false);
			y += 10;
		}
		y += 4;
		Component status = switch (state) {
			case EARNED -> {
				String when = date(earnedAt(adv));
				Component word = Component.translatable("aetheris.advancements.earned").withColor(ACCENT);
				yield when.isEmpty() ? word : Component.empty().append(word).append(Component.translatable("aetheris.advancements.on", when).withColor(SUBTLE));
			}
			case PROGRESS -> Component.empty().append(Component.translatable("aetheris.advancements.inProgress").withColor(ACCENT))
				.append(Component.literal(" · ").withColor(SUBTLE)).append(Component.translatable("aetheris.advancements.steps", steps.done(), steps.total()).withColor(SUBTLE));
			case OPEN -> Component.translatable("aetheris.advancements.open").withColor(SUBTLE);
		};
		for (FormattedCharSequence line : font.split(status, Math.max(20, right - x))) {
			graphics.drawString(font, line, x, y, SUBTLE, false);
			y += 10;
		}
		if (steps.total() > 1) {
			MenuDraw.progressBar(graphics, x, y + 1, right - x, (double) steps.done() / steps.total());
			y += 8;
		}
		y += 6;
		// the steps: those still to do first
		List<String[]> rows = new ArrayList<>();
		AdvancementProgress made = progress.get(adv.node.holder());
		if (steps.total() > 1) {
			for (List<String> group : adv.node.advancement().requirements().requirements()) {
				boolean done = false;
				for (String name : group) {
					CriterionProgress criterion = made == null ? null : made.getCriterion(name);
					done |= criterion != null && criterion.isDone();
				}
				rows.add(new String[] { group.isEmpty() ? "" : group.get(0), done ? "1" : "" });
			}
			rows.sort(Comparator.comparing((String[] row) -> !row[1].isEmpty()));
		}
		y = cardHeading(graphics, Component.translatable("aetheris.advancements.stepsTitle"),
			steps.total() > 1 && steps.done() < steps.total() ? Component.translatable("aetheris.advancements.left", steps.total() - steps.done()) : null, x, y, right);
		if (rows.isEmpty()) {
			// one step: what the advancement asks
			check(graphics, x, y, steps.earned());
			for (FormattedCharSequence line : font.split(adv.display.getDescription(), Math.max(20, right - x - 12))) {
				graphics.drawString(font, line, x + 12, y, steps.earned() ? TEXT_SIDE : DIM, false);
				y += 10;
			}
			y += 1;
		} else {
			int columns = right - x >= 170 ? 2 : 1, columnWidth = (right - x - (columns - 1) * 8) / columns;
			for (int i = 0; i < rows.size(); i++) {
				int column = i % columns, rowY = y + (i / columns) * 11, columnX = x + column * (columnWidth + 8);
				boolean done = !rows.get(i)[1].isEmpty();
				check(graphics, columnX, rowY, done);
				graphics.drawString(font, MenuDraw.ellipsis(font, stepName(rows.get(i)[0]), columnWidth - 12), columnX + 12, rowY, done ? TEXT_SIDE : DIM, false);
			}
			y += (rows.size() + columns - 1) / columns * 11;
		}
		y += 6;
		Component after = adv.parent != null
			? Component.translatable("aetheris.advancements.after", adv.parent.display.getTitle().copy().withColor(TEXT_SIDE))
			: Component.translatable("aetheris.advancements.first");
		for (FormattedCharSequence line : font.split(after, Math.max(20, right - x))) {
			graphics.drawString(font, line, x, y, DIM, false);
			y += 10;
		}
		if (!adv.children.isEmpty()) {
			graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable(adv.children.size() == 1 ? "aetheris.advancements.leadsOne" : "aetheris.advancements.leads",
				adv.children.size()), right - x), x, y, DIM, false);
			y += 10;
		}
		y += 6;
		Component back = Component.translatable("aetheris.advancements.back");
		int backWidth = font.width(back);
		boolean hovered = cardHovered(mouseX, mouseY, y - 1, y + 10) && mouseX >= x && mouseX < x + backWidth;
		graphics.drawString(font, back, x, y, hovered ? TEXT : SUBTLE, false);
		if (y + 10 > treeTop && y - 1 < treeBottom)
			hits.add(new Hit(x, Math.max(treeTop, y - 1), x + backWidth, Math.min(treeBottom, y + 10), () -> choose(null)));
		return y + 10;
	}

	private static void check(GuiGraphics graphics, int x, int y, boolean on) {
		graphics.fill(x, y, x + 8, y + 8, on ? ACCENT : CONTROL_EDGE);
		graphics.fill(x + 1, y + 1, x + 7, y + 7, on ? ACCENT : OPEN_FILL);
		if (on) {
			// the tick
			graphics.fill(x + 2, y + 4, x + 3, y + 5, TICK);
			graphics.fill(x + 3, y + 5, x + 4, y + 6, TICK);
			graphics.fill(x + 4, y + 4, x + 5, y + 5, TICK);
			graphics.fill(x + 5, y + 3, x + 6, y + 4, TICK);
		}
	}

	/** A step's name: the game's name for the biome, mob, effect, item or block it is, or its own made readable. */
	private static Component stepName(String criterion) {
		ResourceLocation id = ResourceLocation.tryParse(criterion);
		if (id != null)
			for (String kind : new String[] { "biome", "entity", "effect", "item", "block", "enchantment" }) {
				String key = id.toLanguageKey(kind);
				if (I18n.exists(key))
					return Component.translatable(key);
			}
		return Component.literal(Journal.prettify(criterion));
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (super.mouseClicked(mouseX, mouseY, button))
			return true;
		if (button != 0)
			return false;
		for (int i = hits.size() - 1; i >= 0; i--)
			if (hits.get(i).contains(mouseX, mouseY)) {
				hits.get(i).action().run();
				minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1));
				return true;
			}
		if (mouseX >= frame.left && mouseX < frame.sidebarRight && mouseY >= frame.contentTop && mouseY < frame.bottom - 6) {
			for (SideRow row : sideRows()) {
				int y = frame.contentTop + row.y() - (int) sideScroll;
				if (row.tab() != null && mouseY >= y && mouseY < y + SIDE_ITEM) {
					chooseTab(row.tab());
					return true;
				}
			}
			return false;
		}
		if (tab != null && overMinimap(mouseX, mouseY)) {
			double[] map = minimapMapping();
			double worldX = (mouseX - map[1]) / map[0], worldY = (mouseY - map[2]) / map[0];
			viewX = (treeRight - treeLeft) / 2.0 - worldX * scale;
			viewY = (treeBottom - treeTop) / 2.0 - worldY * scale;
			return true;
		}
		if (tab != null && mouseX >= treeLeft && mouseX < treeRight && mouseY >= treeTop && mouseY < treeBottom) {
			setFocused(null);
			pressed = true;
			moved = false;
			pressX = mouseX;
			pressY = mouseY;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		if (pressed && button == 0) {
			if (Math.abs(mouseX - pressX) + Math.abs(mouseY - pressY) > 3)
				moved = true;
			if (moved) {
				viewX += dragX;
				viewY += dragY;
			}
			return true;
		}
		return getFocused() != null && isDragging() && button == 0 && getFocused().mouseDragged(mouseX, mouseY, button, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (pressed && button == 0) {
			pressed = false;
			if (!moved && tab != null) {
				int half = half();
				Adv hit = null;
				for (Adv adv : tab.advs)
					if (Math.abs(mouseX - screenX(adv)) <= half + 2 && Math.abs(mouseY - screenY(adv)) <= half + 2)
						hit = adv;
				if (hit != null)
					choose(hit);
			}
			return true;
		}
		return super.mouseReleased(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= frame.left && mouseX < frame.sidebarRight && mouseY >= frame.contentTop) {
			sideScroll -= scrollY * 16;
			return true;
		}
		if (tab == null)
			return false;
		if (mouseX >= cardLeft && mouseX < frame.contentRight && mouseY >= treeTop && mouseY < treeBottom) {
			cardScroll -= scrollY * 16;
			return true;
		}
		if (mouseX >= treeLeft && mouseX < treeRight && mouseY >= treeTop && mouseY < treeBottom) {
			zoomAt(mouseX, mouseY, scrollY > 0 ? 1.15 : 1 / 1.15);
			return true;
		}
		return false;
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		// (the game's screen's own key handling is not used: Screen's, with this screen's keys first)
		boolean typing = getFocused() instanceof EditBox;
		if (key == GLFW.GLFW_KEY_F && hasControlDown()) {
			setFocused(search);
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && !query.isEmpty()) {
			search.setValue("");
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && chosen != null) {
			choose(null);
			return true;
		}
		// the key that opens this screen closes it, as on the game's
		if (!typing && minecraft.options.keyAdvancements.matches(key, scanCode)) {
			minecraft.setScreen(null);
			minecraft.mouseHandler.grabMouse();
			return true;
		}
		if (!typing && (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_PAGE_DOWN || key == GLFW.GLFW_KEY_PAGE_UP)) {
			List<Tab> shown = tabs.stream().filter(this::tabShown).toList();
			if (!shown.isEmpty()) {
				int at = Math.max(0, shown.indexOf(tab)) + (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_PAGE_DOWN ? 1 : -1);
				chooseTab(shown.get(Math.max(0, Math.min(shown.size() - 1, at))));
				keepTabInView();
				return true;
			}
		}
		if (!typing && tab != null && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT)) {
			viewX += key == GLFW.GLFW_KEY_LEFT ? 32 : -32;
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && shouldCloseOnEsc()) {
			onClose();
			return true;
		}
		if (getFocused() != null && getFocused().keyPressed(key, scanCode, modifiers))
			return true;
		if (key == GLFW.GLFW_KEY_TAB) {
			var navigation = new net.minecraft.client.gui.navigation.FocusNavigationEvent.TabNavigation(!hasShiftDown());
			var path = nextFocusPath(navigation);
			if (path == null) {
				clearFocus();
				path = nextFocusPath(navigation);
			}
			if (path != null)
				changeFocus(path);
			return path != null;
		}
		return false;
	}

	private void keepTabInView() {
		for (SideRow row : sideRows())
			if (row.tab() == tab) {
				int shown = frame.bottom - 6 - frame.contentTop;
				if (row.y() < sideScroll)
					sideScroll = row.y();
				else if (row.y() + SIDE_ITEM > sideScroll + shown)
					sideScroll = row.y() + SIDE_ITEM - shown;
			}
	}
}
