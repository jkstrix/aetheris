package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuFrame;
import com.mojang.authlib.GameProfile;

import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.reporting.ReportPlayerScreen;
import net.minecraft.client.gui.screens.social.PlayerEntry;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.chat.ChatLog;
import net.minecraft.client.multiplayer.chat.LoggedChatEvent;
import net.minecraft.client.multiplayer.chat.LoggedChatMessage;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.CommonLinks;

/**
 * Players in the modern menus (batch 5), in place of the game's social interactions screen: All, Hidden and Blocked as
 * sections of the sidebar, the players as cards with a search box over them, and the chosen player's face, state and
 * buttons (Hide in chat or Show in chat, Report) in the pane, as the Play screen shows a world.
 * <p>
 * It extends the game's {@code SocialInteractionsScreen}, because the game tells only that screen when a player joins
 * or leaves. Who is listed, and in what order, is as on the game's screen: those online, then (under All) those whose
 * signed messages are in the chat log though they have left; hiding, showing and reporting go through the game's own
 * social manager and reporting steps, so a report is the game's report.
 */
public final class AetherisPlayersScreen extends SocialInteractionsScreen {
	private enum Section {
		ALL, HIDDEN, BLOCKED
	}

	private static final int CARD = 32, STEP = 36;

	/** A player listed: those who have left are still shown, marked. */
	private static final class Row {
		final UUID id;
		final String name;
		final Supplier<PlayerSkin> skin;
		final boolean chatReportable;
		boolean left, recentMessages;

		Row(UUID id, String name, Supplier<PlayerSkin> skin, boolean chatReportable) {
			this.id = id;
			this.name = name;
			this.skin = skin;
			this.chatReportable = chatReportable;
		}
	}

	private final Screen parent;
	private final MenuFrame frame = new MenuFrame();
	private Section section = Section.ALL;
	private List<Row> rows = new ArrayList<>();
	private EditBox search;
	private String query = "";
	private double scroll;
	private UUID chosen;
	private int paneLeft, listRight;

	public AetherisPlayersScreen(Screen parent) {
		super(parent);
		this.parent = parent;
	}

	// ---- who is listed (as the game's list makes it)

	private void reload() {
		PlayerSocialManager social = minecraft.getPlayerSocialManager();
		Collection<UUID> ids = switch (section) {
			case ALL -> minecraft.player.connection.getOnlinePlayerIds();
			case HIDDEN -> social.getHiddenPlayers();
			case BLOCKED -> minecraft.player.connection.getOnlinePlayerIds().stream().filter(social::isBlocked).toList();
		};
		Map<UUID, Row> found = new LinkedHashMap<>();
		for (UUID id : ids) {
			PlayerInfo info = minecraft.player.connection.getPlayerInfo(id);
			if (info != null)
				found.put(id, new Row(id, info.getProfile().getName(), info::getSkin, info.hasVerifiableChat()));
		}
		for (GameProfile profile : profilesInChatLog(minecraft.getReportingContext().chatLog())) {
			Row row = found.get(profile.getId());
			if (row == null && section == Section.ALL) {
				row = new Row(profile.getId(), profile.getName(), minecraft.getSkinManager().lookupInsecure(profile), true);
				row.left = true;
				found.put(profile.getId(), row);
			}
			if (row != null)
				row.recentMessages = true;
		}
		List<Row> list = new ArrayList<>(found.values());
		list.sort(order());
		rows = list;
		if (chosen == null || rows.stream().noneMatch(row -> row.id.equals(chosen)))
			chosen = rows.isEmpty() ? null : rows.get(0).id;
	}

	/** The game's order: you, then those with a report being written, then those who wrote in chat, then the rest, by name. */
	private Comparator<Row> order() {
		return Comparator.<Row, Integer>comparing(row -> {
			if (minecraft.isLocalPlayer(row.id))
				return 0;
			if (minecraft.getReportingContext().hasDraftReportFor(row.id))
				return 1;
			if (row.id.version() == 2)
				return 4;
			return row.recentMessages ? 2 : 3;
		}).thenComparing(row -> {
			if (!row.name.isBlank()) {
				int first = row.name.codePointAt(0);
				if (first == '_' || first >= 'a' && first <= 'z' || first >= 'A' && first <= 'Z' || first >= '0' && first <= '9')
					return 0;
			}
			return 1;
		}).thenComparing(row -> row.name, String::compareToIgnoreCase);
	}

	private static Collection<GameProfile> profilesInChatLog(ChatLog log) {
		Set<GameProfile> profiles = new ObjectLinkedOpenHashSet<>();
		for (int i = log.end(); i >= log.start(); i--) {
			LoggedChatEvent event = log.lookup(i);
			if (event instanceof LoggedChatMessage.Player player && player.message().hasSignature())
				profiles.add(player.profile());
		}
		return profiles;
	}

	/** Whether a player is found by a search: by name, in any case. */
	static boolean matches(String query, String name) {
		return name.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
	}

	private List<Row> shown() {
		return rows.stream().filter(row -> matches(query, row.name)).toList();
	}

	private Row chosenRow() {
		for (Row row : rows)
			if (row.id.equals(chosen))
				return row;
		return null;
	}

	@Override
	public void onAddPlayer(PlayerInfo info) {
		for (Row row : rows)
			if (row.id.equals(info.getProfile().getId())) {
				row.left = false;
				return;
			}
		reload();
		rebuildWidgets();
	}

	@Override
	public void onRemovePlayer(UUID id) {
		for (Row row : rows)
			if (row.id.equals(id))
				row.left = true;
	}

	/** The state under a player's name, as the game words it, or null when there is none. */
	private Component status(Row row) {
		PlayerSocialManager social = minecraft.getPlayerSocialManager();
		boolean hidden = social.isHidden(row.id), blocked = social.isBlocked(row.id);
		if (blocked && row.left)
			return Component.translatable("gui.socialInteractions.status_blocked_offline");
		if (hidden && row.left)
			return Component.translatable("gui.socialInteractions.status_hidden_offline");
		if (blocked)
			return Component.translatable("gui.socialInteractions.status_blocked");
		if (hidden)
			return Component.translatable("gui.socialInteractions.status_hidden");
		return row.left ? Component.translatable("gui.socialInteractions.status_offline") : null;
	}

	/** The server's name and how many are on it, as the game's screen heads its list. */
	private Component serverLabel() {
		int count = minecraft.getConnection().getOnlinePlayers().size();
		String name = "";
		ServerData server = minecraft.getCurrentServer();
		if (minecraft.isLocalServer())
			name = minecraft.getSingleplayerServer().getMotd();
		else if (server != null)
			name = server.name;
		return Component.translatable(count > 1 ? "gui.socialInteractions.server_label.multiple" : "gui.socialInteractions.server_label.single", name, count);
	}

	// ---- layout

	@Override
	protected void init() {
		frame.layout(width, height, 680);
		int paneWidth = Math.max(140, Math.min(200, (frame.contentRight - frame.contentLeft) * 2 / 5));
		paneLeft = frame.contentRight - paneWidth;
		listRight = paneLeft - 12;
		reload();
		int searchWidth = Math.max(80, Math.min(140, (listRight - frame.contentLeft) / 2));
		search = addRenderableWidget(new EditBox(font, listRight - searchWidth, frame.top + 5, searchWidth, 16, Component.translatable("gui.socialInteractions.search_hint")));
		search.setHint(Component.translatable("gui.socialInteractions.search_hint").withColor(DIM));
		search.setMaxLength(16);
		search.setValue(query);
		search.setResponder(text -> {
			query = text.trim();
			scroll = 0;
		});
		addRenderableWidget(new MenuButton(frame.contentRight - 90, frame.bottom - 24, 90, 20, CommonComponents.GUI_DONE, pressed -> onClose()));
		if (section == Section.BLOCKED)
			addRenderableWidget(new MenuButton(frame.contentLeft, frame.bottom - 24, Math.min(200, listRight - frame.contentLeft), 20,
				Component.translatable("gui.socialInteractions.blocking_hint"), ConfirmLinkScreen.confirmLink(this, CommonLinks.BLOCKING_HELP)));
		addPaneButtons();
	}

	/** The chosen player's buttons, straight under their details: Hide in chat or Show in chat, and Report, as the game allows them. */
	private void addPaneButtons() {
		Row row = chosenRow();
		if (row == null)
			return;
		PlayerSocialManager social = minecraft.getPlayerSocialManager();
		boolean someoneElse = !minecraft.player.getUUID().equals(row.id);
		boolean chatAllowed = minecraft.getChatStatus().isChatAllowed(minecraft.isLocalServer());
		if (!someoneElse || !chatAllowed || social.isBlocked(row.id))
			return;
		int x = paneLeft, width = frame.contentRight - paneLeft, y = frame.contentTop + detailsHeight(row) + 8;
		boolean hidden = social.isHidden(row.id);
		MenuButton hide = addRenderableWidget(new MenuButton(x, y, width, 20,
			Component.translatable(hidden ? "gui.socialInteractions.show" : "gui.socialInteractions.hide"), pressed -> {
				if (hidden)
					social.showPlayer(row.id);
				else
					social.hidePlayer(row.id);
				Component said = Component.translatable(hidden ? "gui.socialInteractions.shown_in_chat" : "gui.socialInteractions.hidden_in_chat", row.name);
				minecraft.gui.getChat().addMessage(said);
				minecraft.getNarrator().sayNow(said);
				if (section == Section.HIDDEN)
					reload();
				rebuildWidgets();
			}));
		hide.setTooltip(Tooltip.create(Component.translatable(hidden ? "gui.socialInteractions.tooltip.show" : "gui.socialInteractions.tooltip.hide")));
		y += 24;
		ReportingContext reporting = minecraft.getReportingContext();
		boolean reportingEnabled = reporting.sender().isEnabled();
		MenuButton report = addRenderableWidget(new MenuButton(x, y, width, 20, Component.translatable("gui.socialInteractions.report"),
			pressed -> reporting.draftReportHandled(minecraft, this, () -> minecraft.setScreen(new ReportPlayerScreen(this, reporting, entry(row))), false)));
		report.active = reportingEnabled;
		report.setTooltip(Tooltip.create(Component.translatable(reportingEnabled ? "gui.socialInteractions.tooltip.report" : "gui.socialInteractions.tooltip.report.disabled")));
	}

	/** The game's entry for a player, which its report screen takes. */
	private PlayerEntry entry(Row row) {
		PlayerEntry entry = new PlayerEntry(minecraft, this, row.id, row.name, row.skin, row.chatReportable);
		entry.setRemoved(row.left);
		entry.setHasRecentMessages(row.recentMessages);
		return entry;
	}

	/** How tall the chosen player's details are (face, name, state), so the buttons go straight under them. */
	private int detailsHeight(Row row) {
		int height = 32 + 6 + 10 * font.split(Component.literal(row.name), frame.contentRight - paneLeft).size();
		Component status = status(row);
		if (status != null)
			height += 2 + 10 * font.split(status, frame.contentRight - paneLeft).size();
		return height;
	}

	@Override
	protected void repositionElements() {
		rebuildWidgets();
	}

	@Override
	protected void setInitialFocus() {
		// (the keyboard goes to the cards: the arrow keys choose a player)
	}

	private List<MenuFrame.Item> sides() {
		return List.of(MenuFrame.Item.of(Component.translatable("gui.socialInteractions.tab_all"), Section.ALL),
			MenuFrame.Item.of(Component.translatable("gui.socialInteractions.tab_hidden"), Section.HIDDEN),
			MenuFrame.Item.of(Component.translatable("gui.socialInteractions.tab_blocked"), Section.BLOCKED));
	}

	private void choose(Section chosenSection) {
		if (chosenSection == section)
			return;
		section = chosenSection;
		scroll = 0;
		chosen = null;
		rebuildWidgets();
		if (rows.isEmpty() && section != Section.ALL)
			minecraft.getNarrator().sayNow(empty());
	}

	private Component empty() {
		if (!query.isEmpty())
			return Component.translatable("gui.socialInteractions.search_empty");
		return Component.translatable(switch (section) {
			case ALL -> "aetheris.players.none";
			case HIDDEN -> "gui.socialInteractions.empty_hidden";
			case BLOCKED -> "gui.socialInteractions.empty_blocked";
		});
	}

	// ---- drawing

	// (the game's screen draws its own list and background in render and renderBackground, and reads its own search box
	// in keyPressed; none of those is made here, so these do what the game's base Screen does, not call up into them)

	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		if (minecraft.level == null)
			renderPanorama(graphics, partialTick);
		renderBlurredBackground(partialTick);
		renderMenuBackground(graphics);
		net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.client.event.ScreenEvent.BackgroundRendered(this, graphics));
		frame.background(graphics);
		graphics.fill(paneLeft - 7, frame.contentTop, paneLeft - 6, frame.contentBottom, PANEL_EDGE);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		renderBackground(graphics, mouseX, mouseY, partialTick);
		for (net.minecraft.client.gui.components.Renderable renderable : renderables)
			renderable.render(graphics, mouseX, mouseY, partialTick);
		frame.titles(graphics, font, getTitle(), serverLabel(), search.getX());
		frame.sidebar(graphics, font, sides(), section, mouseX, mouseY);
		List<Row> shown = shown();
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
			PlayDraw.lines(graphics, font, empty(), left, top + 4, listRight - left, SUBTLE, 3);
		Row row = chosenRow();
		if (row != null)
			drawDetails(graphics, row);
	}

	private void drawCard(GuiGraphics graphics, Row row, int left, int y, int right, int mouseX, int mouseY) {
		boolean isChosen = row.id.equals(chosen);
		boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + CARD && mouseY >= frame.contentTop && mouseY < frame.contentBottom;
		PlayDraw.card(graphics, left, y, right, y + CARD, isChosen, hovered);
		PlayerFaceRenderer.draw(graphics, row.skin.get(), left + 6, y + 4, 24);
		if (row.left)
			graphics.fill(left + 6, y + 4, left + 30, y + 28, PlayerEntry.SKIN_SHADE);
		Component status = status(row);
		int textLeft = left + 38, nameY = status == null ? y + 12 : y + 7;
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(row.name), right - textLeft - 20), textLeft, nameY, row.left ? TEXT_SIDE : TEXT, false);
		if (status != null)
			graphics.drawString(font, MenuDraw.ellipsis(font, status, right - textLeft - 20), textLeft, y + 18, SUBTLE, false);
		if (minecraft.getReportingContext().hasDraftReportFor(row.id))
			PlayDraw.warning(graphics, right - 15, y + 12, REASON);
	}

	private void drawDetails(GuiGraphics graphics, Row row) {
		int x = paneLeft, width = frame.contentRight - paneLeft, y = frame.contentTop + 2;
		PlayerFaceRenderer.draw(graphics, row.skin.get(), x, y, 32);
		if (row.left)
			graphics.fill(x, y, x + 32, y + 32, PlayerEntry.SKIN_SHADE);
		y += 38;
		y = PlayDraw.lines(graphics, font, Component.literal(row.name), x, y, width, TEXT, 4);
		Component status = status(row);
		if (status != null)
			PlayDraw.lines(graphics, font, status, x, y + 2, width, SUBTLE, 4);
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
			List<Row> shown = shown();
			if (index >= 0 && index < shown.size() && at - index * STEP < CARD) {
				setFocused(null);
				choosePlayer(shown.get(index));
				return true;
			}
		}
		return false;
	}

	private void choosePlayer(Row row) {
		if (!row.id.equals(chosen)) {
			chosen = row.id;
			rebuildWidgets();
		}
		Component status = status(row);
		minecraft.getNarrator().sayNow(status == null ? Component.literal(row.name) : Component.literal(row.name + ", ").append(status));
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
		// the key that opens this screen closes it, as on the game's
		if (!typing && minecraft.options.keySocialInteractions.matches(key, scanCode)) {
			onClose();
			return true;
		}
		if (!typing && (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP)) {
			List<Row> shown = shown();
			if (!shown.isEmpty()) {
				int at = 0;
				for (int i = 0; i < shown.size(); i++)
					if (shown.get(i).id.equals(chosen))
						at = i + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1);
				at = Math.max(0, Math.min(shown.size() - 1, at));
				choosePlayer(shown.get(at));
				int y = at * STEP, shownHeight = frame.contentBottom - frame.contentTop;
				if (y < scroll)
					scroll = y;
				else if (y + CARD > scroll + shownHeight)
					scroll = y + CARD - shownHeight;
				return true;
			}
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && shouldCloseOnEsc()) {
			onClose();
			return true;
		}
		if (getFocused() != null && getFocused().keyPressed(key, scanCode, modifiers))
			return true;
		if (key == GLFW.GLFW_KEY_TAB) {
			var tab = new net.minecraft.client.gui.navigation.FocusNavigationEvent.TabNavigation(!hasShiftDown());
			var path = nextFocusPath(tab);
			if (path == null) {
				clearFocus();
				path = nextFocusPath(tab);
			}
			if (path != null)
				changeFocus(path);
			return path != null;
		}
		return false;
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}
}
