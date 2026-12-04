package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDropdown;
import com.comedymonkey.aetheris.integration.menus.kit.MenuLink;
import com.mojang.realmsclient.RealmsMainScreen;

import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerLinksScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ServerboundLockDifficultyPacket;
import net.minecraft.server.commands.PublishCommand;
import net.minecraft.server.ServerLinks;
import net.minecraft.util.CommonLinks;
import net.minecraft.util.HttpUtil;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.client.gui.ModListScreen;

/**
 * The pause menu of the modern menus (batch 2), in place of the game's: a rail down the left over the world (the game's
 * own blur behind it) with Resume first; Settings, Advancements, Statistics; Players, or Open to LAN in a world not yet
 * open to it; Mods; the buttons other mods add; Save and quit; and the feedback links, small. A card for the world sits at
 * the foot on the right: its name, the game mode and difficulty, and in a single-player world the difficulty to choose,
 * with the game's own lock (decision recorded in the plan: the difficulty moves out of Options to here).
 * <p>
 * Open to LAN opens as a panel beside the rail, not a screen of its own. The game's ShareToLanScreen, opened from
 * anywhere else, is swapped for this screen with the panel open (Menus).
 * <p>
 * It extends the game's PauseScreen, so a mod that asks whether the game is paused on its menu is told it is, and each
 * mod's listener for the pause screen adds its buttons here ({@link ModSlot}). The pause screen without its menu (F3 and
 * Escape) is left as the game's.
 */
public final class AetherisPauseScreen extends PauseScreen {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The game's own words on its pause screen: a button labelled with one of these, found out of sight, is not a mod's. */
	static final Set<String> GAMES_KEYS = Set.of("menu.returnToGame", "gui.advancements", "gui.stats", "menu.sendFeedback", "menu.reportBugs", "menu.feedback",
		"menu.server_links", "menu.options", "menu.shareToLan", "menu.playerReporting", "menu.returnToMenu", "gui.disconnect", "fml.menu.mods", "menu.game",
		"menu.paused");
	private static final int RAIL = 196, PAD = 12, STEP = 24, CARD = 230, LAN = 240;

	private final ModSlot slot = new ModSlot();
	private boolean lanOpen;
	// the LAN panel's choices, kept while the screen is laid out again
	private GameType lanMode;
	private Boolean lanCommands;
	private String lanPort = "";
	private int lanPortNumber = HttpUtil.getAvailablePort();
	// worked out in init and arrange
	private int railLeft, railTop, railBottom, slotLabelY, cardLeft, cardTop, lanLeft, lanTop, lanBottom;
	private final List<MenuDropdown<?>> dropdowns = new ArrayList<>();
	private MenuButton quit;
	private MenuLink feedback, bugs;
	private MenuDropdown<Difficulty> difficulty;
	private Component difficultyReason;
	private boolean difficultyLockable;
	private EditBox port;
	private MenuButton lanStart;
	private Component portProblem;

	public AetherisPauseScreen(boolean lanOpen) {
		super(true);
		this.lanOpen = lanOpen;
	}

	@Override
	protected void init() {
		slot.clear();
		dropdowns.clear();
		if (!slot.builtOutOfSight()) {
			try {
				slot.setOutOfSight(ModButtons.of(new PauseScreen(true), GAMES_KEYS));
			} catch (RuntimeException | LinkageError e) {
				slot.setOutOfSight(List.of());
				LOGGER.warn("Could not look for other mods' buttons on the game's pause screen", e);
			}
		}
		railLeft = Math.max(PAD, width / 20);
		railTop = Math.max(8, height / 10);
		int x = railLeft + PAD, inner = RAIL - 2 * PAD, y = railTop + PAD + 16;

		slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("aetheris.menus.resume"), button -> {
			minecraft.setScreen(null);
			minecraft.mouseHandler.grabMouse();
		}) {
			@Override
			protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
				MenuDraw.primaryFace(graphics, getX(), getY(), getWidth(), getHeight(), active, isHovered(), isFocused());
				graphics.drawCenteredString(minecraft.font, getMessage(), getX() + getWidth() / 2, getY() + 6, TEXT);
			}
		}));
		y += STEP + 4;
		slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("aetheris.menus.settings"),
			button -> minecraft.setScreen(new OptionsScreen(this, minecraft.options)))));
		y += STEP;
		slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("gui.advancements"),
			button -> minecraft.setScreen(new AdvancementsScreen(minecraft.player.connection.getAdvancements(), this)))));
		y += STEP;
		slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("gui.stats"),
			button -> minecraft.setScreen(new StatsScreen(this, minecraft.player.getStats())))));
		y += STEP;
		IntegratedServer server = minecraft.getSingleplayerServer();
		if (server != null && !server.isPublished())
			slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("menu.shareToLan"), button -> {
				lanOpen = !lanOpen;
				rebuildWidgets();
			})));
		else
			slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("aetheris.menus.players"),
				button -> minecraft.setScreen(new SocialInteractionsScreen(this)))));
		y += STEP;
		ServerLinks links = minecraft.player.connection.serverLinks();
		if (!links.isEmpty()) {
			slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("menu.server_links"),
				button -> minecraft.setScreen(new ServerLinksScreen(this, links)))));
			y += STEP;
		}
		slot.own(addRenderableWidget(new MenuButton(x, y, inner, 20, Component.translatable("fml.menu.mods"), button -> minecraft.setScreen(new ModListScreen(this)))));
		y += STEP;
		slotLabelY = y + 4;
		Component quitWords = minecraft.isLocalServer() ? Component.translatable("aetheris.menus.saveAndQuit") : CommonComponents.GUI_DISCONNECT;
		quit = slot.own(addRenderableWidget(new MenuButton(x, 0, inner, 20, quitWords, button -> {
			button.active = false;
			minecraft.getReportingContext().draftReportHandled(minecraft, this, this::disconnect, true);
		})));
		feedback = slot.own(addRenderableWidget(new MenuLink(x, 0, Component.translatable("aetheris.menus.feedback"), ConfirmLinkScreen.confirmLink(this,
			SharedConstants.getCurrentVersion().isStable() ? CommonLinks.RELEASE_FEEDBACK : CommonLinks.SNAPSHOT_FEEDBACK))));
		bugs = slot.own(addRenderableWidget(new MenuLink(x, 0, Component.translatable("aetheris.menus.reportBug"),
			ConfirmLinkScreen.confirmLink(this, CommonLinks.SNAPSHOT_BUGS_FEEDBACK))));
		bugs.active = !SharedConstants.getCurrentVersion().getDataVersion().isSideSeries();

		worldCard();
		if (lanOpen && server != null && !server.isPublished())
			lanPanel(server);
		else
			lanOpen = false;
		arrangeModButtons();
	}

	/** The world's card: name, mode and difficulty; the difficulty to choose and lock in a single-player world. */
	private void worldCard() {
		cardLeft = width - CARD - Math.max(PAD, width / 20);
		cardTop = height - 96 - Math.max(PAD, height / 10);
		int x = cardLeft + PAD, y = cardTop + 48;
		var levelData = minecraft.level.getLevelData();
		boolean single = minecraft.hasSingleplayerServer();
		difficultyLockable = false;
		difficultyReason = null;
		if (levelData.isHardcore())
			difficultyReason = Component.translatable("aetheris.menus.difficulty.hardcore");
		else if (!single)
			difficultyReason = Component.translatable("aetheris.menus.difficulty.server");
		else if (levelData.isDifficultyLocked())
			difficultyReason = Component.translatable("aetheris.menus.difficulty.locked");
		else
			difficultyLockable = true;
		difficulty = slot.own(addRenderableWidget(new MenuDropdown<>(x + 70, y, CARD - 2 * PAD - 70 - 16, 20, Component.translatable("options.difficulty"),
			List.of(Difficulty.values()), Difficulty::getDisplayName, minecraft.level.getDifficulty(),
			chosen -> minecraft.getConnection().send(new ServerboundChangeDifficultyPacket(chosen)))));
		difficulty.active = difficultyLockable;
		dropdowns.add(difficulty);
		if (difficultyLockable) {
			// the game's own lock: the same question, and once locked, locked for good
			slot.own(addRenderableWidget(new LockButton(x + CARD - 2 * PAD - 12, y + 4, button -> minecraft.setScreen(new ConfirmScreen(yes -> {
				if (yes)
					minecraft.getConnection().send(new ServerboundLockDifficultyPacket(true));
				minecraft.setScreen(this);
			}, Component.translatable("difficulty.lock.title"),
				Component.translatable("difficulty.lock.question", minecraft.level.getLevelData().getDifficulty().getDisplayName()))))));
		}
	}

	/** Open to LAN, as a panel beside the rail: the game mode, commands, the port, and Start. */
	private void lanPanel(IntegratedServer server) {
		if (lanMode == null)
			lanMode = server.getDefaultGameType();
		if (lanCommands == null)
			lanCommands = server.getWorldData().isAllowCommands();
		lanLeft = railLeft + RAIL + 10;
		lanTop = railTop;
		int x = lanLeft + PAD, inner = LAN - 2 * PAD, y = lanTop + PAD + 16 + 26;
		MenuDropdown<GameType> mode = slot.own(addRenderableWidget(new MenuDropdown<>(x, y + 12, inner, 20, Component.translatable("selectWorld.gameMode"),
			List.of(GameType.SURVIVAL, GameType.CREATIVE, GameType.ADVENTURE, GameType.SPECTATOR), GameType::getLongDisplayName, lanMode,
			chosen -> lanMode = chosen)));
		dropdowns.add(mode);
		y += 12 + STEP + 2;
		slot.own(addRenderableWidget(Checkbox.builder(Component.translatable("selectWorld.allowCommands.new"), font).pos(x, y).selected(lanCommands)
			.onValueChange((box, on) -> lanCommands = on).build()));
		y += STEP + 2;
		port = slot.own(addRenderableWidget(new EditBox(font, x, y + 12, inner, 20, Component.translatable("lanServer.port"))));
		port.setValue(lanPort);
		port.setHint(Component.literal(Integer.toString(lanPortNumber)).withStyle(ChatFormatting.DARK_GRAY));
		y += 12 + STEP + 8;
		lanStart = slot.own(addRenderableWidget(new MenuButton(x, y, (inner - 4) / 2, 20, Component.translatable("lanServer.start"), button -> {
			minecraft.setScreen(null);
			Component said = server.publishServer(lanMode, lanCommands, lanPortNumber) ? PublishCommand.getSuccessMessage(lanPortNumber)
				: Component.translatable("commands.publish.failed");
			minecraft.gui.getChat().addMessage(said);
			minecraft.updateTitle();
		})));
		slot.own(addRenderableWidget(new MenuButton(x + (inner + 4) / 2, y, (inner - 4) / 2, 20, CommonComponents.GUI_CANCEL, button -> {
			lanOpen = false;
			rebuildWidgets();
		})));
		lanBottom = y + 20 + PAD;
		java.util.function.Consumer<String> judge = text -> {
			lanPort = text;
			portProblem = portProblem(text);
			port.setTextColor(portProblem == null ? 0xE0E0E0 : 0xFF5555);
			port.setTooltip(portProblem == null ? null : Tooltip.create(portProblem));
			lanStart.active = portProblem == null;
		};
		port.setResponder(judge);
		judge.accept(lanPort);
	}

	/** As the game's own LAN screen judges a port typed: blank picks a free one; else 1024 to 65535 and free. */
	private Component portProblem(String text) {
		if (text.isBlank()) {
			lanPortNumber = HttpUtil.getAvailablePort();
			return null;
		}
		try {
			lanPortNumber = Integer.parseInt(text);
			if (lanPortNumber < 1024 || lanPortNumber > 65535)
				return Component.translatable("lanServer.port.invalid.new", 1024, 65535);
			return HttpUtil.isPortAvailable(lanPortNumber) ? null : Component.translatable("lanServer.port.unavailable.new", 1024, 65535);
		} catch (NumberFormatException e) {
			lanPortNumber = HttpUtil.getAvailablePort();
			return Component.translatable("lanServer.port.invalid.new", 1024, 65535);
		}
	}

	/** Lays out the mods' buttons in their slot, then Save and quit and the links under them. */
	/** How many widgets the screen had when the mods' buttons were last placed: a mod adding one later is noticed. */
	private int arrangedFor = -1;

	void arrangeModButtons() {
		int x = railLeft + PAD, inner = RAIL - 2 * PAD, y = slotLabelY;
		List<AbstractWidget> theirs = slot.theirs(this);
		if (!theirs.isEmpty())
			y += 12;
		y = slot.place(this, theirs, x, y, inner, STEP, this::addRenderableWidget, this::removeWidget);
		y += 9;
		quit.setY(y);
		y += STEP + 2;
		feedback.setPosition(x, y);
		bugs.setPosition(x + feedback.getWidth() + font.width("  ·  "), y);
		railBottom = y + 10 + PAD;
		arrangedFor = children().size();
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		// (some mods add their button after every listener has had its turn: given its place here)
		if (children().size() != arrangedFor)
			arrangeModButtons();
		renderBackground(graphics, mouseX, mouseY, partialTick);
		MenuDraw.panel(graphics, railLeft, railTop, railLeft + RAIL, railBottom);
		graphics.drawString(font, Component.translatable("aetheris.menus.paused"), railLeft + PAD, railTop + PAD, TEXT, false);
		if (!slot.theirs(this).isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.menus.fromOtherMods"), railLeft + PAD, slotLabelY, SUBTLE, false);
		graphics.fill(railLeft + PAD, quit.getY() - 6, railLeft + RAIL - PAD, quit.getY() - 5, PANEL_EDGE);
		graphics.drawString(font, "·", feedback.getX() + feedback.getWidth() + font.width("  "), feedback.getY() + 1, DIM, false);
		renderWorldCard(graphics);
		if (lanOpen)
			renderLanPanel(graphics);
		for (Renderable renderable : renderables)
			renderable.render(graphics, mouseX, mouseY, partialTick);
		if (minecraft.getReportingContext().hasDraftReport())
			graphics.blitSprite(net.minecraft.resources.ResourceLocation.withDefaultNamespace("icon/draft_report"), quit.getX() + quit.getWidth() - 17,
				quit.getY() + 3, 15, 15);
		for (MenuDropdown<?> dropdown : dropdowns)
			dropdown.renderList(graphics, mouseX, mouseY, height);
	}

	private void renderWorldCard(GuiGraphics graphics) {
		int x = cardLeft + PAD;
		MenuDraw.panel(graphics, cardLeft, cardTop, cardLeft + CARD, cardTop + 96);
		graphics.drawString(font, MenuDraw.ellipsis(font, worldName(), CARD - 2 * PAD), x, cardTop + PAD, TEXT, false);
		Component mode = minecraft.gameMode == null ? Component.empty() : minecraft.gameMode.getPlayerMode().getShortDisplayName();
		Component under = minecraft.level.getLevelData().isHardcore() ? Component.translatable("aetheris.menus.card.hardcore", mode)
			: Component.translatable("aetheris.menus.card.mode", mode, minecraft.level.getDifficulty().getDisplayName());
		graphics.drawString(font, MenuDraw.ellipsis(font, under, CARD - 2 * PAD), x, cardTop + PAD + 13, SUBTLE, false);
		graphics.drawString(font, Component.translatable("options.difficulty"), x, difficulty.getY() + 6, difficultyLockable ? TEXT : SUBTLE, false);
		if (difficultyReason != null) {
			MenuDraw.lock(graphics, x, cardTop + 96 - PAD - 9, REASON);
			graphics.drawString(font, MenuDraw.ellipsis(font, difficultyReason, CARD - 2 * PAD - 12), x + 12, cardTop + 96 - PAD - 9, REASON, false);
		} else
			graphics.drawString(font, MenuDraw.ellipsis(font, Component.translatable("aetheris.menus.difficulty.lockNote"), CARD - 2 * PAD), x,
				cardTop + 96 - PAD - 9, DIM, false);
	}

	private Component worldName() {
		IntegratedServer server = minecraft.getSingleplayerServer();
		if (server != null)
			return Component.literal(server.getWorldData().getLevelName());
		ServerData data = minecraft.getCurrentServer();
		return data != null ? Component.literal(data.name) : Component.translatable("menu.game");
	}

	private void renderLanPanel(GuiGraphics graphics) {
		int x = lanLeft + PAD;
		MenuDraw.panel(graphics, lanLeft, lanTop, lanLeft + LAN, lanBottom);
		graphics.drawString(font, Component.translatable("lanServer.title"), x, lanTop + PAD, TEXT, false);
		int y = lanTop + PAD + 16;
		for (var line : font.split(Component.translatable("lanServer.otherPlayers"), LAN - 2 * PAD)) {
			graphics.drawString(font, line, x, y, SUBTLE, false);
			y += 10;
		}
		graphics.drawString(font, Component.translatable("selectWorld.gameMode"), x, lanTop + PAD + 16 + 26, TEXT_SOFT, false);
		graphics.drawString(font, Component.translatable("lanServer.port"), x, port.getY() - 12, TEXT_SOFT, false);
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		for (MenuDropdown<?> dropdown : dropdowns)
			if (dropdown.listClicked(mouseX, mouseY, height))
				return true;
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (key == GLFW.GLFW_KEY_ESCAPE)
			for (MenuDropdown<?> dropdown : dropdowns)
				if (dropdown.isOpen()) {
					dropdown.close();
					return true;
				}
		if (key == GLFW.GLFW_KEY_ESCAPE && lanOpen) {
			lanOpen = false;
			rebuildWidgets();
			return true;
		}
		return super.keyPressed(key, scanCode, modifiers);
	}

	/** As the game's own pause screen leaves the world: saving it, or leaving the server, then the screen to go back to. */
	private void disconnect() {
		boolean local = minecraft.isLocalServer();
		ServerData data = minecraft.getCurrentServer();
		minecraft.level.disconnect();
		if (local)
			minecraft.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
		else
			minecraft.disconnect();
		TitleScreen title = new TitleScreen();
		if (local)
			minecraft.setScreen(title);
		else if (data != null && data.isRealm())
			minecraft.setScreen(new RealmsMainScreen(title));
		else
			minecraft.setScreen(new JoinMultiplayerScreen(title));
	}

	/** The difficulty's lock, a small button drawn as a padlock. */
	private static final class LockButton extends MenuButton {
		LockButton(int x, int y, OnPress onPress) {
			super(x, y, 12, 12, Component.translatable("narrator.button.difficulty_lock"), onPress);
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			MenuDraw.buttonFace(graphics, getX(), getY(), getWidth(), getHeight(), active, isHovered(), isFocused());
			MenuDraw.lock(graphics, getX() + 3, getY() + 2, isHovered() || isFocused() ? ACCENT : SUBTLE);
		}
	}
}
