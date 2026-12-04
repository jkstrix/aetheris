package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDropdown;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.DefaultUncaughtExceptionHandler;
import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.server.LanServer;
import net.minecraft.client.server.LanServerDetection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;

/**
 * The Play screen's Servers: the saved servers as cards, each pinged for its message, players and signal as the game's
 * server list pings it, and the games found on the local network under them. The chosen server's details are on the
 * right with Join, Edit, Delete and moving it up or down; Add server, Edit and Direct join open their forms in the same
 * pane. Servers are kept in the game's servers.dat through its own ServerList, and joined through its ConnectScreen.
 */
final class PlayServers implements AetherisPlayScreen.Part {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** Pings run on threads of their own, as the game's list runs them. */
	private static final ThreadPoolExecutor PINGS = new ScheduledThreadPoolExecutor(5,
		new ThreadFactoryBuilder().setNameFormat("Aetheris Server Pinger #%d").setDaemon(true).setUncaughtExceptionHandler(new DefaultUncaughtExceptionHandler(LOGGER)).build());
	static final int CARD = 40, STEP = 44, HEAD = 18;
	/** The room for the line saying no servers are saved. */
	private static final int NONE = 40;

	private enum Form {
		NONE, EDIT, ADD, DIRECT
	}

	private final Minecraft minecraft;
	private final AetherisPlayScreen screen;
	private final ServerStatusPinger pinger = new ServerStatusPinger();
	private final ServerList servers;
	private final LanServerDetection.LanServerList lanList = new LanServerDetection.LanServerList();
	private LanServerDetection.LanServerDetector detector;
	private List<LanServer> lan = List.of();
	/** The card chosen: a saved server (ServerData) or a game on the network (LanServer). */
	private Object chosen;
	private final Map<ServerData, FaviconTexture> icons = new IdentityHashMap<>();
	private final Map<ServerData, byte[]> iconBytes = new IdentityHashMap<>();
	private double scroll;
	private long lastClick;
	private Object lastClicked;
	// the form in the pane
	private Form form = Form.NONE;
	private String nameText = "", addressText = "";
	private ServerData.ServerPackStatus packs = ServerData.ServerPackStatus.PROMPT;

	PlayServers(Minecraft minecraft, AetherisPlayScreen screen) {
		this.minecraft = minecraft;
		this.screen = screen;
		this.servers = new ServerList(minecraft);
		servers.load();
		if (servers.size() > 0)
			chosen = servers.get(0);
	}

	/** One card's place: a saved server, the network's heading, or a game on the network. */
	private record Card(Object item, boolean heading, int y) {}

	private List<Card> cards() {
		List<Card> list = new ArrayList<>();
		String query = screen.query().toLowerCase(Locale.ROOT);
		// (with no servers saved, room at the top for the line saying so)
		int y = servers.size() == 0 && query.isEmpty() ? NONE : 0;
		for (int i = 0; i < servers.size(); i++) {
			ServerData data = servers.get(i);
			if (matches(query, data.name, data.ip)) {
				list.add(new Card(data, false, y));
				y += STEP;
			}
		}
		list.add(new Card(null, true, y));
		y += HEAD;
		for (LanServer server : lan)
			if (matches(query, server.getMotd(), server.getAddress())) {
				list.add(new Card(server, false, y));
				y += STEP;
			}
		return list;
	}

	/** Whether a server is found by a search: by its name or its address. */
	static boolean matches(String query, String name, String address) {
		String lower = query.toLowerCase(Locale.ROOT);
		return name.toLowerCase(Locale.ROOT).contains(lower) || address.toLowerCase(Locale.ROOT).contains(lower);
	}

	private int contentHeight() {
		List<Card> cards = cards();
		Card last = cards.get(cards.size() - 1);
		return last.y() + (last.heading() ? HEAD + 24 : CARD);
	}

	// ---- the forms, from the sidebar

	void startAdding() {
		form = Form.ADD;
		nameText = I18n.get("selectServer.defaultName");
		addressText = "";
		packs = ServerData.ServerPackStatus.PROMPT;
	}

	void startDirect() {
		form = Form.DIRECT;
		addressText = minecraft.options.lastMpIp;
	}

	private void startEditing(ServerData data) {
		form = Form.EDIT;
		nameText = data.name;
		addressText = data.ip;
		packs = data.getResourcePackStatus();
		screen.rebuild();
	}

	// ---- layout

	@Override
	public Component searchHint() {
		return Component.translatable("aetheris.play.search.servers");
	}

	@Override
	public void init() {
		startDetecting();
		int x = screen.paneLeft, width = screen.paneRight - screen.paneLeft, bottom = screen.contentBottom;
		// Refresh, at the foot beside Back, as on the game's list
		screen.add(new MenuButton(screen.paneRight - 90 - 4 - 90, screen.bottom - 24, 90, 20, Component.translatable("selectServer.refresh"), pressed -> refresh()));
		if (form != Form.NONE) {
			int y = screen.contentTop + 26;
			int half = (width - 4) / 2;
			MenuButton confirm = screen.add(new MenuButton(x, bottom - 20, half, 20,
				Component.translatable(form == Form.DIRECT ? "selectServer.select" : "addServer.add"), pressed -> confirmForm()));
			screen.add(new MenuButton(x + width - half, bottom - 20, half, 20, CommonComponents.GUI_CANCEL, pressed -> closeForm()));
			EditBox name = null;
			if (form != Form.DIRECT) {
				name = screen.add(new EditBox(minecraft.font, x, y, width, 18, Component.translatable("addServer.enterName")));
				name.setMaxLength(128);
				name.setValue(nameText);
				y += 34;
			}
			EditBox address = screen.add(new EditBox(minecraft.font, x, y, width, 18, Component.translatable("addServer.enterIp")));
			address.setMaxLength(128);
			address.setValue(addressText);
			y += 34;
			if (form != Form.DIRECT)
				screen.add(new MenuDropdown<>(x, y, width, 18, Component.translatable("addServer.resourcePack"), List.of(ServerData.ServerPackStatus.values()),
					status -> Component.translatable("addServer.resourcePack").append(": ").append(status.getName()), packs, chosenStatus -> packs = chosenStatus));
			EditBox nameBox = name;
			Runnable check = () -> confirm.active = ServerAddress.isValidAddress(addressText) && (nameBox == null || !nameText.isEmpty());
			if (name != null)
				name.setResponder(text -> {
					nameText = text;
					check.run();
				});
			address.setResponder(text -> {
				addressText = text;
				check.run();
			});
			check.run();
			screen.setFocused(name != null && form == Form.ADD ? name : address);
			return;
		}
		int y = bottom - 20;
		if (chosen instanceof ServerData data) {
			int index = indexOf(data), half = (width - 4) / 2;
			MenuButton up = screen.add(new MenuButton(x, y, half, 20, Component.translatable("aetheris.play.server.up"), pressed -> move(data, -1)));
			up.active = index > 0;
			MenuButton down = screen.add(new MenuButton(x + width - half, y, half, 20, Component.translatable("aetheris.play.server.down"), pressed -> move(data, 1)));
			down.active = index >= 0 && index < servers.size() - 1;
			y -= 24;
			screen.add(new MenuButton(x, y, half, 20, Component.translatable("selectServer.edit"), pressed -> startEditing(data)));
			screen.add(new MenuButton(x + width - half, y, half, 20, Component.translatable("selectServer.delete"), pressed -> delete(data)));
			y -= 30;
			screen.add(new PlayWorlds.PrimaryButton(x, y, width, 26, Component.translatable("selectServer.select"), pressed -> join(data)));
		} else if (chosen instanceof LanServer server)
			screen.add(new PlayWorlds.PrimaryButton(x, y - 6, width, 26, Component.translatable("selectServer.select"), pressed -> join(server)));
	}

	private void startDetecting() {
		if (detector != null)
			return;
		try {
			detector = new LanServerDetection.LanServerDetector(lanList);
			detector.start();
		} catch (Exception e) {
			LOGGER.warn("Unable to start LAN server detection: {}", e.getMessage());
		}
	}

	private int indexOf(ServerData data) {
		for (int i = 0; i < servers.size(); i++)
			if (servers.get(i) == data)
				return i;
		return -1;
	}

	// ---- drawing

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		Font font = minecraft.font;
		int left = screen.listLeft, right = screen.listRight, top = screen.contentTop, bottom = screen.contentBottom;
		graphics.enableScissor(left, top, right, bottom);
		for (Card card : cards()) {
			int y = top + card.y() - (int) scroll;
			if (y + CARD < top || y > bottom)
				continue;
			if (card.heading())
				drawNetworkHeading(graphics, font, left, y, right);
			else if (card.item() instanceof ServerData data)
				drawServer(graphics, font, data, left, y, right, mouseX, mouseY);
			else if (card.item() instanceof LanServer server)
				drawLan(graphics, font, server, left, y, right, mouseX, mouseY);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right + 4, top, bottom, contentHeight(), scroll);
		if (servers.size() == 0 && screen.query().isEmpty() && scroll < 30)
			PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.servers.none"), left, top + 4 - (int) scroll, right - left, SUBTLE, 3);
		if (form != Form.NONE)
			drawForm(graphics, font);
		else if (chosen instanceof ServerData data)
			drawDetails(graphics, font, data, mouseX, mouseY);
		else if (chosen instanceof LanServer server)
			drawLanDetails(graphics, font, server);
	}

	private void drawNetworkHeading(GuiGraphics graphics, Font font, int left, int y, int right) {
		MenuDraw.heading(graphics, font, Component.translatable("aetheris.play.servers.network"), left, y - 2, right);
		if (lan.isEmpty()) {
			graphics.drawString(font, Component.translatable("lanServer.scanning"), left, y + HEAD, SUBTLE, false);
			graphics.drawString(font, LoadingDotsText.get(Util.getMillis()), left + font.width(Component.translatable("lanServer.scanning")) + 4, y + HEAD, DIM, false);
		}
	}

	private void drawServer(GuiGraphics graphics, Font font, ServerData data, int left, int y, int right, int mouseX, int mouseY) {
		ping(data);
		boolean isChosen = data == chosen;
		boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + CARD && mouseY >= screen.contentTop && mouseY < screen.contentBottom;
		PlayDraw.card(graphics, left, y, right, y + CARD, isChosen, hovered);
		drawIcon(graphics, data, left + 4, y + 4, 32);
		int textLeft = left + 42, statusRight = right - 6;
		// the signal, and the players beside it
		int statusWidth = drawStatus(graphics, font, data, statusRight, y + 5);
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(data.name), statusRight - statusWidth - 6 - textLeft), textLeft, y + 5, TEXT, false);
		List<FormattedCharSequence> motd = font.split(data.motd, right - textLeft - 6);
		for (int i = 0; i < Math.min(2, motd.size()); i++)
			graphics.drawString(font, motd.get(i), textLeft, y + 16 + i * 10, SUBTLE, false);
	}

	/** Draws a server's state at the right (signal and players, or why it cannot be reached); returns the width used. */
	private int drawStatus(GuiGraphics graphics, Font font, ServerData data, int right, int y) {
		int x = right - 10;
		switch (data.state()) {
			case INITIAL, PINGING -> PlayDraw.signal(graphics, x, y, -1, ACCENT, Util.getMillis());
			case UNREACHABLE -> PlayDraw.cross(graphics, x + 2, y, REASON);
			case INCOMPATIBLE -> {
				PlayDraw.warning(graphics, x, y, REASON);
				Component version = data.version;
				int width = font.width(version);
				graphics.drawString(font, version, x - 4 - width, y, REASON, false);
				return 14 + width;
			}
			case SUCCESSFUL -> {
				PlayDraw.signal(graphics, x, y, PlayDraw.bars(data.ping), ACCENT, 0);
				int width = font.width(data.status);
				graphics.drawString(font, data.status, x - 4 - width, y, SUBTLE, false);
				return 14 + width;
			}
		}
		return 12;
	}

	private void drawLan(GuiGraphics graphics, Font font, LanServer server, int left, int y, int right, int mouseX, int mouseY) {
		boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + CARD && mouseY >= screen.contentTop && mouseY < screen.contentBottom;
		PlayDraw.card(graphics, left, y, right, y + CARD, server == chosen, hovered);
		// a house of fills for the icon: a game on this network
		graphics.fill(left + 4, y + 4, left + 36, y + 36, CONTROL);
		graphics.fill(left + 13, y + 18, left + 27, y + 29, TEXT_SIDE);
		for (int row = 0; row < 7; row++)
			graphics.fill(left + 20 - row - 2, y + 11 + row, left + 20 + row + 2, y + 12 + row, ACCENT);
		int textLeft = left + 42;
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("lanServer.title"), right - textLeft - 6), textLeft, y + 5, TEXT, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(server.getMotd()), right - textLeft - 6), textLeft, y + 16, SUBTLE, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, address(server.getAddress()), right - textLeft - 6), textLeft, y + 27, DIM, false);
	}

	private Component address(String address) {
		return minecraft.options.hideServerAddress ? Component.translatable("selectServer.hiddenAddress") : Component.literal(address);
	}

	private void drawDetails(GuiGraphics graphics, Font font, ServerData data, int mouseX, int mouseY) {
		int x = screen.paneLeft, width = screen.paneRight - screen.paneLeft, y = screen.contentTop + 2;
		drawIcon(graphics, data, x, y, 48);
		y += 54;
		y = PlayDraw.lines(graphics, font, Component.literal(data.name), x, y, width, TEXT, 2) + 2;
		y = PlayDraw.lines(graphics, font, address(data.ip), x, y, width, SUBTLE, 1) + 4;
		switch (data.state()) {
			case INITIAL, PINGING -> y = PlayDraw.lines(graphics, font, Component.translatable("multiplayer.status.pinging"), x, y, width, SUBTLE, 1);
			case UNREACHABLE -> {
				PlayDraw.cross(graphics, x, y, REASON);
				y = PlayDraw.lines(graphics, font, Component.translatable("multiplayer.status.no_connection"), x + 12, y, width - 12, REASON, 2);
			}
			case INCOMPATIBLE -> {
				PlayDraw.warning(graphics, x, y, REASON);
				y = PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.server.incompatible", data.version), x + 12, y, width - 12, REASON, 3);
			}
			case SUCCESSFUL -> {
				PlayDraw.signal(graphics, x, y, PlayDraw.bars(data.ping), ACCENT, 0);
				y = PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.server.online", data.ping), x + 14, y, width - 14, TEXT_SOFT, 1);
				if (data.players != null)
					y = PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.server.players", data.players.online(), data.players.max()), x, y, width, SUBTLE, 1);
				y = PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.server.version", data.version), x, y, width, SUBTLE, 1);
			}
		}
		y += 4;
		// the server's message, then who is on, as far as there is room above the buttons
		int room = (screen.contentBottom - 84 - y) / 10;
		if (room > 0) {
			int before = y;
			y = PlayDraw.lines(graphics, font, data.motd, x, y, width, TEXT_SOFT, Math.min(4, room));
			room -= (y - before) / 10;
		}
		if (room > 1 && !data.playerList.isEmpty()) {
			y += 4;
			for (int i = 0; i < Math.min(room - 1, data.playerList.size()); i++) {
				graphics.drawString(font, MenuDraw.ellipsis(font, data.playerList.get(i), width), x, y, SUBTLE, false);
				y += 10;
			}
		}
	}

	private void drawLanDetails(GuiGraphics graphics, Font font, LanServer server) {
		int x = screen.paneLeft, width = screen.paneRight - screen.paneLeft, y = screen.contentTop + 2;
		y = PlayDraw.lines(graphics, font, Component.translatable("lanServer.title"), x, y, width, TEXT, 1) + 2;
		y = PlayDraw.lines(graphics, font, Component.literal(server.getMotd()), x, y, width, TEXT_SOFT, 3) + 2;
		PlayDraw.lines(graphics, font, address(server.getAddress()), x, y, width, SUBTLE, 1);
	}

	private void drawForm(GuiGraphics graphics, Font font) {
		int x = screen.paneLeft, y = screen.contentTop + 16;
		String title = switch (form) {
			case ADD -> "aetheris.play.server.adding";
			case EDIT -> "aetheris.play.server.editing";
			default -> "aetheris.play.server.direct";
		};
		graphics.drawString(font, Component.translatable(title), x, screen.contentTop + 2, ACCENT, false);
		if (form != Form.DIRECT) {
			graphics.drawString(font, Component.translatable("addServer.enterName"), x, y + 2, SUBTLE, false);
			y += 34;
		}
		graphics.drawString(font, Component.translatable("addServer.enterIp"), x, y + 2, SUBTLE, false);
	}

	private void drawIcon(GuiGraphics graphics, ServerData data, int x, int y, int size) {
		FaviconTexture icon = icons.computeIfAbsent(data, server -> FaviconTexture.forServer(minecraft.getTextureManager(), server.ip));
		byte[] bytes = data.getIconBytes();
		if (!Arrays.equals(bytes, iconBytes.get(data))) {
			try {
				if (bytes == null)
					icon.clear();
				else
					icon.upload(NativeImage.read(bytes));
				iconBytes.put(data, bytes);
			} catch (Throwable e) {
				LOGGER.error("Invalid icon for server {} ({})", data.name, data.ip, e);
				data.setIconBytes(null);
				servers.save();
			}
		}
		RenderSystem.enableBlend();
		graphics.blit(icon.textureLocation(), x, y, 0.0F, 0.0F, size, size, size, size);
		RenderSystem.disableBlend();
	}

	/** Pings a server the first time it is drawn, as the game's list does. */
	private void ping(ServerData data) {
		if (data.state() != ServerData.State.INITIAL)
			return;
		data.setState(ServerData.State.PINGING);
		data.motd = CommonComponents.EMPTY;
		data.status = CommonComponents.EMPTY;
		PINGS.submit(() -> {
			try {
				pinger.pingServer(data, () -> minecraft.execute(servers::save), () -> data.setState(
					data.protocol == SharedConstants.getCurrentVersion().getProtocolVersion() ? ServerData.State.SUCCESSFUL : ServerData.State.INCOMPATIBLE));
			} catch (UnknownHostException e) {
				data.setState(ServerData.State.UNREACHABLE);
				data.motd = Component.translatable("multiplayer.status.cannot_resolve").withColor(REASON);
			} catch (Exception e) {
				data.setState(ServerData.State.UNREACHABLE);
				data.motd = Component.translatable("multiplayer.status.cannot_connect").withColor(REASON);
			}
		});
	}

	// ---- the game's steps

	private void join(ServerData data) {
		ConnectScreen.startConnecting(screen, minecraft, ServerAddress.parseString(data.ip), data, false, null);
	}

	private void join(LanServer server) {
		join(new ServerData(server.getMotd(), server.getAddress(), ServerData.Type.LAN));
	}

	private void refresh() {
		// as the game's Refresh: everything pinged again, the network looked at again
		for (int i = 0; i < servers.size(); i++)
			servers.get(i).setState(ServerData.State.INITIAL);
		pinger.removeAll();
		servers.load();
		chosen = servers.size() > 0 ? servers.get(0) : null;
		closeIcons();
		screen.rebuild();
	}

	private void move(ServerData data, int by) {
		int index = indexOf(data), to = index + by;
		if (index < 0 || to < 0 || to >= servers.size())
			return;
		servers.swap(index, to);
		servers.save();
		screen.rebuild();
	}

	private void delete(ServerData data) {
		minecraft.setScreen(new ConfirmScreen(yes -> {
			if (yes) {
				servers.remove(data);
				servers.save();
				chosen = servers.size() > 0 ? servers.get(0) : null;
			}
			minecraft.setScreen(screen);
		}, Component.translatable("selectServer.deleteQuestion"), Component.translatable("selectServer.deleteWarning", data.name),
			Component.translatable("selectServer.deleteButton"), CommonComponents.GUI_CANCEL));
	}

	private void confirmForm() {
		if (!ServerAddress.isValidAddress(addressText))
			return;
		switch (form) {
			case EDIT -> {
				if (chosen instanceof ServerData data) {
					boolean moved = !data.ip.equals(addressText);
					data.name = nameText;
					data.ip = addressText;
					data.setResourcePackStatus(packs);
					if (moved) {
						data.setState(ServerData.State.INITIAL);
						data.setIconBytes(null);
					}
					servers.save();
				}
			}
			case ADD -> {
				// (as the game's list: a server joined directly before, kept hidden, is shown again with the new name)
				ServerData data = servers.unhide(addressText);
				ServerData added = new ServerData(nameText, addressText, ServerData.Type.OTHER);
				added.setResourcePackStatus(packs);
				if (data != null) {
					data.copyNameIconFrom(added);
					data.setResourcePackStatus(packs);
				} else {
					servers.add(added, false);
					data = added;
				}
				servers.save();
				chosen = data;
			}
			case DIRECT -> {
				minecraft.options.lastMpIp = addressText;
				minecraft.options.save();
				ServerData data = servers.get(addressText);
				if (data == null) {
					data = new ServerData(I18n.get("selectServer.defaultName"), addressText, ServerData.Type.OTHER);
					servers.add(data, true);
					servers.save();
				}
				form = Form.NONE;
				join(data);
				return;
			}
			default -> {}
		}
		form = Form.NONE;
		screen.rebuild();
	}

	private void closeForm() {
		form = Form.NONE;
		screen.rebuild();
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button != 0 || mouseX < screen.listLeft || mouseX >= screen.listRight || mouseY < screen.contentTop || mouseY >= screen.contentBottom)
			return false;
		double at = mouseY - screen.contentTop + scroll;
		for (Card card : cards()) {
			if (card.heading() || at < card.y() || at >= card.y() + CARD)
				continue;
			boolean twice = card.item() == lastClicked && Util.getMillis() - lastClick < 250L;
			lastClick = Util.getMillis();
			lastClicked = card.item();
			if (twice && form == Form.NONE) {
				minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
				if (card.item() instanceof ServerData data)
					join(data);
				else if (card.item() instanceof LanServer server)
					join(server);
				return true;
			}
			choose(card.item());
			return true;
		}
		return false;
	}

	private void choose(Object item) {
		if (item == chosen)
			return;
		chosen = item;
		form = Form.NONE;
		if (item instanceof ServerData data)
			minecraft.getNarrator().sayNow(Component.translatable("narrator.select", data.name));
		screen.rebuild();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (mouseX < screen.listLeft || mouseX >= screen.listRight + 8 || mouseY < screen.contentTop || mouseY >= screen.contentBottom)
			return false;
		scroll -= amount * 20;
		clampScroll();
		return true;
	}

	private void clampScroll() {
		scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight() - (screen.contentBottom - screen.contentTop))));
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (key == GLFW.GLFW_KEY_F5) {
			refresh();
			return true;
		}
		if (form != Form.NONE)
			return false;
		List<Object> items = new ArrayList<>();
		for (Card card : cards())
			if (!card.heading())
				items.add(card.item());
		if (items.isEmpty())
			return false;
		int index = items.indexOf(chosen);
		if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP) {
			int by = key == GLFW.GLFW_KEY_DOWN ? 1 : -1;
			// Shift and an arrow moves a saved server, as on the game's list
			if (net.minecraft.client.gui.screens.Screen.hasShiftDown() && chosen instanceof ServerData data) {
				move(data, by);
				return true;
			}
			choose(items.get(Math.max(0, Math.min(items.size() - 1, index + by))));
			return true;
		}
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && screen.getFocused() == null) {
			if (chosen instanceof ServerData data)
				join(data);
			else if (chosen instanceof LanServer server)
				join(server);
			return chosen != null;
		}
		return false;
	}

	@Override
	public void tick() {
		List<LanServer> found = lanList.takeDirtyServers();
		if (found != null) {
			int before = lan.size();
			lan = List.copyOf(found);
			if (lan.size() > before)
				minecraft.getNarrator().say(Component.translatable("multiplayer.lan.server_found", Component.literal(lan.get(lan.size() - 1).getMotd())));
		}
		pinger.tick();
	}

	@Override
	public void removed() {
		if (detector != null) {
			detector.interrupt();
			detector = null;
		}
		pinger.removeAll();
	}

	@Override
	public void closing() {
		removed();
		closeIcons();
		form = Form.NONE;
	}

	private void closeIcons() {
		icons.values().forEach(FaviconTexture::close);
		icons.clear();
		iconBytes.clear();
	}

	@Override
	public boolean back() {
		if (form != Form.NONE) {
			closeForm();
			return true;
		}
		return false;
	}
}
