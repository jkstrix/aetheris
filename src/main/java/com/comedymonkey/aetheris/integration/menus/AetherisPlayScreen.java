package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDropdown;
import com.mojang.authlib.minecraft.BanDetails;
import com.mojang.realmsclient.RealmsMainScreen;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.SafetyScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The one Play screen of the modern menus (batch 4, decision D1), in place of the game's world list and server list: a
 * sidebar with Worlds, Servers and Realms and, under them, New world, Add server and Direct join; in the middle the
 * section's cards, with a search box over them; on the right the chosen card's details and what can be done with it,
 * and the forms for editing a world or a server, so no screen opens just for a name box.
 * <p>
 * The two sections are parts of their own ({@link PlayWorlds}, {@link PlayServers}); this screen lays out the panel and
 * the sidebar and hands each part its area. Both are made through the game's own code: worlds are read, opened, edited,
 * backed up and deleted as the game's world list does it, and servers are kept in the game's servers.dat, pinged and
 * joined as its server list does. The game's own screens still open for what this one does not hold: the screens of the
 * Create world screen ({@link AetherisCreateWorldScreen}), the confirmations, the world's optimisation and Realms.
 */
public final class AetherisPlayScreen extends Screen {
	/** The section shown when the screen is next opened from the title screen: the one shown last. */
	private static Section remembered = Section.WORLDS;
	private static final int SIDE_ITEM = 16, SIDE_HEAD = 15;

	public enum Section {
		WORLDS, SERVERS
	}

	/** What a section of the screen does, in the area it is given. */
	interface Part {
		/** Adds the section's widgets (the pane's buttons and boxes); called each time the screen is laid out. */
		void init();

		void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick);

		boolean mouseClicked(double mouseX, double mouseY, int button);

		boolean mouseScrolled(double mouseX, double mouseY, double amount);

		boolean keyPressed(int key, int scanCode, int modifiers);

		void tick();

		/** The screen is no longer showing (another opened over it, or it closed). */
		void removed();

		/** The screen is closing for good: let go of what is held (a world opened for editing). */
		void closing();

		Component searchHint();

		/** Esc: true if the part took it (closing a form). */
		boolean back();
	}

	private final Screen parent;
	private Section section;
	private PlayWorlds worlds;
	private PlayServers servers;
	private EditBox search;
	private String query = "";
	private final List<AbstractWidget> own = new ArrayList<>();
	// worked out in init
	int left, right, top, bottom, sidebarRight, listLeft, listRight, paneLeft, paneRight, contentTop, contentBottom;

	public AetherisPlayScreen(Screen parent) {
		this(parent, remembered);
	}

	public AetherisPlayScreen(Screen parent, Section section) {
		super(Component.translatable("aetheris.play.title"));
		this.parent = parent;
		this.section = section;
	}

	public Section section() {
		return section;
	}

	/** Shows a section (opened again, as when the game asks for its world or server list while this screen is its parent). */
	public AetherisPlayScreen show(Section shown) {
		if (shown != section) {
			part().closing();
			section = shown;
			remembered = shown;
			query = "";
			if (search != null)
				search.setValue("");
		}
		return this;
	}

	Part part() {
		if (section == Section.SERVERS) {
			if (servers == null)
				servers = new PlayServers(minecraftOrGame(), this);
			return servers;
		}
		if (worlds == null)
			worlds = new PlayWorlds(minecraftOrGame(), this);
		return worlds;
	}

	private net.minecraft.client.Minecraft minecraftOrGame() {
		return minecraft != null ? minecraft : net.minecraft.client.Minecraft.getInstance();
	}

	String query() {
		return query;
	}

	/** Lays the screen out again, as when what the pane holds changes. */
	void rebuild() {
		rebuildWidgets();
	}

	<W extends AbstractWidget> W add(W widget) {
		own.add(widget);
		return addRenderableWidget(widget);
	}

	/** Adds a widget the part draws itself (it is drawn in the part's scissored area), so it takes clicks and keys. */
	<W extends net.minecraft.client.gui.components.events.GuiEventListener & NarratableEntry> W addListener(W widget) {
		return addWidget(widget);
	}

	// ---- layout

	@Override
	protected void init() {
		own.clear();
		remembered = section;
		int panelWidth = Math.min(width - 16, 760);
		left = (width - panelWidth) / 2;
		right = left + panelWidth;
		top = 8;
		bottom = height - 8;
		sidebarRight = left + Math.max(96, Math.min(132, panelWidth / 5));
		contentTop = top + 26;
		contentBottom = bottom - 30;
		listLeft = sidebarRight + 10;
		int paneWidth = Math.max(140, Math.min(220, (right - sidebarRight) * 2 / 5));
		paneRight = right - 10;
		paneLeft = paneRight - paneWidth;
		listRight = paneLeft - 12;
		int searchWidth = Math.max(80, Math.min(160, (listRight - listLeft) / 2));
		search = add(new EditBox(font, listRight - searchWidth, top + 5, searchWidth, 16, Component.translatable("aetheris.play.search")));
		search.setHint(part().searchHint().copy().withColor(DIM));
		search.setMaxLength(64);
		search.setValue(query);
		search.setResponder(text -> query = text.trim());
		add(new MenuButton(paneRight - 90, bottom - 24, 90, 20, CommonComponents.GUI_BACK, pressed -> onClose()));
		part().init();
	}

	@Override
	protected void setInitialFocus() {
		// (the keyboard goes to the cards, not the search box: arrow keys choose, Enter plays)
	}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	// ---- the sidebar

	/** One line of the sidebar: a heading (action null and section null), a section, or an action. */
	private record Side(Component name, Section section, Runnable action, Component reason, boolean plus, int y, int height) {}

	private List<Side> sides() {
		List<Side> list = new ArrayList<>();
		int y = 0;
		list.add(new Side(Component.translatable("aetheris.play.side.play"), null, null, null, false, y, SIDE_HEAD));
		y += SIDE_HEAD;
		list.add(new Side(Component.translatable("aetheris.play.worlds"), Section.WORLDS, null, null, false, y, SIDE_ITEM));
		y += SIDE_ITEM;
		Component multiplayer = multiplayerDisabledReason();
		list.add(new Side(Component.translatable("aetheris.play.servers"), Section.SERVERS, null, multiplayer, false, y, SIDE_ITEM));
		y += SIDE_ITEM;
		list.add(new Side(Component.translatable("menu.online"), null, () -> minecraft.setScreen(new RealmsMainScreen(this)), multiplayer, false, y, SIDE_ITEM));
		y += SIDE_ITEM + 6;
		list.add(new Side(Component.translatable("aetheris.play.side.new"), null, null, null, false, y, SIDE_HEAD));
		y += SIDE_HEAD;
		list.add(new Side(Component.translatable("aetheris.play.newWorld"), null, () -> CreateWorldScreen.openFresh(minecraft, this), null, true, y, SIDE_ITEM));
		y += SIDE_ITEM;
		list.add(new Side(Component.translatable("aetheris.play.addServer"), null, () -> serversThen(PlayServers::startAdding), multiplayer, true, y, SIDE_ITEM));
		y += SIDE_ITEM;
		list.add(new Side(Component.translatable("aetheris.play.directJoin"), null, () -> serversThen(PlayServers::startDirect), multiplayer, true, y, SIDE_ITEM));
		return list;
	}

	/** Add server, as from the sidebar (public for the development pictures). */
	public void startAddingServer() {
		serversThen(PlayServers::startAdding);
	}

	/** Direct join, as from the sidebar (public for the development pictures). */
	public void startDirectJoin() {
		serversThen(PlayServers::startDirect);
	}

	/** Goes to Servers (through the game's multiplayer warning, on the way in), then does something there. */
	private void serversThen(java.util.function.Consumer<PlayServers> then) {
		if (choose(Section.SERVERS) && servers != null) {
			then.accept(servers);
			rebuildWidgets();
		}
	}

	/** Chooses a section from the sidebar; false if it is not shown yet (the multiplayer warning is showing first). */
	private boolean choose(Section chosen) {
		if (chosen == Section.SERVERS && section != Section.SERVERS && !minecraft.options.skipMultiplayerWarning) {
			// (the game's own warning, on the way in; Proceed opens the game's server list, which opens this screen there)
			minecraft.setScreen(new SafetyScreen(this));
			return false;
		}
		if (chosen != section) {
			show(chosen);
			rebuildWidgets();
		}
		return true;
	}

	/** As the game's title screen says why multiplayer is not allowed, or null when it is. */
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

	// ---- drawing

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.renderBackground(graphics, mouseX, mouseY, partialTick);
		MenuDraw.panel(graphics, left, top, right, bottom);
		graphics.fill(left, top, sidebarRight, bottom, SIDEBAR);
		// the pane's edge
		graphics.fill(paneLeft - 7, contentTop, paneLeft - 6, contentBottom, PANEL_EDGE);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		// the screen's own title, as a window's (the owner, 2026-12-04)
		graphics.drawString(font, MenuDraw.ellipsis(font, getTitle(), sidebarRight - left - 14), left + 10, top + 9, ACCENT, false);
		Component title = Component.translatable("aetheris.play.title").append(" · ")
			.append(Component.translatable(section == Section.WORLDS ? "aetheris.play.worlds" : "aetheris.play.servers"));
		graphics.drawString(font, MenuDraw.ellipsis(font, title, search.getX() - listLeft - 8), listLeft, top + 9, TEXT, false);
		graphics.fill(listLeft, contentTop - 5, paneRight, contentTop - 4, PANEL_EDGE);
		drawSidebar(graphics, mouseX, mouseY);
		part().render(graphics, mouseX, mouseY, partialTick);
		// an open dropdown's list, over everything
		for (var child : children())
			if (child instanceof MenuDropdown<?> dropdown)
				dropdown.renderList(graphics, mouseX, mouseY, height);
	}

	private void drawSidebar(GuiGraphics graphics, int mouseX, int mouseY) {
		for (Side side : sides()) {
			int y = contentTop + side.y();
			if (side.section() == null && side.action() == null) {
				graphics.drawString(font, MenuDraw.ellipsis(font, side.name(), sidebarRight - left - 14), left + 8, y + 5, SUBTLE, false);
				continue;
			}
			boolean chosen = side.section() == section;
			boolean hovered = mouseX >= left && mouseX < sidebarRight && mouseY >= y && mouseY < y + SIDE_ITEM;
			boolean greyed = side.reason() != null;
			if (chosen) {
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, SELECTED);
				graphics.fill(left, y, left + 2, y + SIDE_ITEM, ACCENT);
			} else if (hovered && !greyed)
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, HOVER);
			int x = left + 12;
			if (side.plus()) {
				// New world, Add server, Direct join: a plus before each
				graphics.fill(x, y + 7, x + 5, y + 8, greyed ? DIM : ACCENT);
				graphics.fill(x + 2, y + 5, x + 3, y + 10, greyed ? DIM : ACCENT);
				x += 9;
			}
			graphics.drawString(font, MenuDraw.ellipsis(font, side.name(), sidebarRight - x - 4), x, y + 4, greyed ? DIM : chosen ? TEXT : TEXT_SIDE, false);
			if (hovered && greyed)
				setTooltipForNextRenderPass(font.split(side.reason(), 200));
		}
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		for (var child : children())
			if (child instanceof MenuDropdown<?> dropdown && dropdown.listClicked(mouseX, mouseY, height))
				return true;
		if (part().mouseClicked(mouseX, mouseY, button))
			return true;
		if (mouseX >= left && mouseX < sidebarRight && mouseY >= contentTop && button == 0)
			for (Side side : sides()) {
				int y = contentTop + side.y();
				if (mouseY < y || mouseY >= y + side.height() || side.reason() != null)
					continue;
				if (side.section() != null) {
					playClick();
					choose(side.section());
					return true;
				}
				if (side.action() != null) {
					playClick();
					side.action().run();
					return true;
				}
			}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	private void playClick() {
		minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return part().mouseScrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (key == GLFW.GLFW_KEY_F && hasControlDown()) {
			setFocused(search);
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE) {
			if (!query.isEmpty()) {
				search.setValue("");
				return true;
			}
			if (part().back())
				return true;
		}
		// the part first (the cards' arrow keys and Enter), unless a box has the keyboard
		if (!(getFocused() instanceof EditBox) && part().keyPressed(key, scanCode, modifiers))
			return true;
		return super.keyPressed(key, scanCode, modifiers);
	}

	@Override
	public void tick() {
		part().tick();
	}

	@Override
	public void removed() {
		if (worlds != null)
			worlds.removed();
		if (servers != null)
			servers.removed();
	}

	@Override
	public void onClose() {
		if (worlds != null)
			worlds.closing();
		if (servers != null)
			servers.closing();
		minecraft.setScreen(parent);
	}
}
