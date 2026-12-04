package com.comedymonkey.aetheris.integration.menus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BinaryOperator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.settings.Section;
import com.comedymonkey.aetheris.integration.settings.SettingsScreen;
import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;
import com.comedymonkey.aetheris.mixin.AdvancementsScreenAccessor;
import com.comedymonkey.aetheris.mixin.JoinMultiplayerScreenAccessor;
import com.comedymonkey.aetheris.mixin.ModListScreenAccessor;
import com.comedymonkey.aetheris.mixin.SocialInteractionsScreenAccessor;
import com.comedymonkey.aetheris.mixin.StatsScreenAccessor;
import com.comedymonkey.aetheris.mixin.SelectWorldScreenAccessor;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ShareToLanScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.CreditsAndAttributionScreen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;
import net.neoforged.neoforge.client.gui.ModListScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen;
import net.minecraft.client.gui.screens.options.ChatOptionsScreen;
import net.minecraft.client.gui.screens.options.FontOptionsScreen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.MouseSettingsScreen;
import net.minecraft.client.gui.screens.options.OnlineOptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.SkinCustomizationScreen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.options.controls.ControlsScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * The game's menus in Aetheris's look (docs/analysis/2026-12-04-modern-menus.md), and the one switch that puts them back
 * to the game's own.
 * <p>
 * Two ways in. A screen rebuilt as one of Aetheris's (the title and pause screens, the one Settings screen for the
 * game's Options screen and each of its sub-screens, the one Play screen for the world and server lists, and the Create
 * world screen) is
 * swapped for it as it opens, by its exact class ({@link SwapTable}). A screen the game holds on to after opening it (its
 * dialogs and loading screens: the world list asks whether the screen is still its progress screen, the death screen
 * delays its confirmation's buttons after opening it) stays the game's own, and only its drawing is Aetheris's
 * ({@link ScreenLook}, given in {@link Looks}).
 * <p>
 * The switch is AetherisConfig.MENUS, with {@code -Daetheris.vanillaMenus=true} over it for a game that cannot reach the
 * setting. Off, nothing here draws and nothing is swapped, but for the video settings screen, the only way to set the
 * engine, which is Aetheris's either way. And a guard: should a look throw, it is not used again this session, the log
 * says which and why, and the game draws its own screen.
 */
public final class Menus {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The game's own menus whatever the setting says. */
	private static final boolean FORCED_VANILLA = Boolean.getBoolean("aetheris.vanillaMenus");

	private static final SwapTable<Screen> SWAPS = new SwapTable<>();
	/** The looks, by the exact name of the game's screen class each is for, with the mixins each needs. */
	private static final Map<String, Look> LOOKS = new HashMap<>();
	/** The screens, by class name, whose look or swap has failed this session. */
	private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();

	private record Look(ScreenLook look, List<String> mixins) {}

	private Menus() {}

	/** Sets up the swaps and looks, once, as the client starts. */
	public static void setUp() {
		swap(VideoSettingsScreen.class, (current, opening) -> new SettingsScreen(wayBack(opening, current)), true);
		// the game's Options screen and each of its sub-screens: the one Settings screen, at the sub-screen's section
		settings(OptionsScreen.class, Section.RENDERING);
		settings(SoundOptionsScreen.class, Section.SOUND);
		settings(ControlsScreen.class, Section.MOVEMENT);
		settings(MouseSettingsScreen.class, Section.MOUSE);
		settings(KeyBindsScreen.class, Section.KEY_BINDS);
		settings(ChatOptionsScreen.class, Section.CHAT);
		settings(LanguageSelectScreen.class, Section.LANGUAGE);
		settings(FontOptionsScreen.class, Section.TEXT);
		settings(AccessibilityOptionsScreen.class, Section.ACCESSIBILITY);
		settings(SkinCustomizationScreen.class, Section.SKIN);
		settings(OnlineOptionsScreen.class, Section.ONLINE);
		settings(TelemetryInfoScreen.class, Section.TELEMETRY);
		settings(CreditsAndAttributionScreen.class, Section.CREDITS);
		// the pack screen is the resource packs' only when opened for them (it is the data packs' too, when making a world)
		swap(PackSelectionScreen.class, (current, opening) -> resourcePacks(opening) ? new SettingsScreen(current, Section.RESOURCE_PACKS) : opening, false);
		// the demo's title screen has its own buttons (play the demo, reset it): left as the game's
		swap(TitleScreen.class, (current, opening) -> Minecraft.getInstance().isDemo() ? opening : new AetherisTitleScreen(), false);
		// the pause screen without its menu (F3 and Escape) is left as the game's
		swap(PauseScreen.class, (current, opening) -> ((PauseScreen) opening).showsPauseMenu() ? new AetherisPauseScreen(false) : opening, false);
		// Open to LAN is a panel of the pause screen
		swap(ShareToLanScreen.class, (current, opening) -> Minecraft.getInstance().getSingleplayerServer() != null ? new AetherisPauseScreen(true) : opening, false);
		// the world list and the server list: the one Play screen, at Worlds or Servers (the same screen again when it is
		// the list's parent, as when the game's multiplayer warning opens the server list)
		swap(SelectWorldScreen.class, (current, opening) -> play(opening, AetherisPlayScreen.Section.WORLDS), false);
		swap(JoinMultiplayerScreen.class, (current, opening) -> play(opening, AetherisPlayScreen.Section.SERVERS), false);
		// batch 5: Statistics, Players and Mods, each going back where the game's would
		swap(StatsScreen.class, (current, opening) -> AetherisMixinPlugin.applied("StatsScreenAccessor") && Minecraft.getInstance().player != null
			? new AetherisStatsScreen(((StatsScreenAccessor) opening).aetheris$lastScreen(), Minecraft.getInstance().player.getStats()) : opening, false);
		swap(SocialInteractionsScreen.class, (current, opening) -> AetherisMixinPlugin.applied("SocialInteractionsScreenAccessor") && Minecraft.getInstance().player != null
			? new AetherisPlayersScreen(((SocialInteractionsScreenAccessor) opening).aetheris$lastScreen()) : opening, false);
		swap(ModListScreen.class, (current, opening) -> AetherisMixinPlugin.applied("ModListScreenAccessor")
			? new AetherisModsScreen(((ModListScreenAccessor) opening).aetheris$lastScreen()) : opening, false);
		// the advancements: the Journal, the design the owner chose (decision D4)
		swap(AdvancementsScreen.class, (current, opening) -> AetherisMixinPlugin.applied("AdvancementsScreenAccessor") && Minecraft.getInstance().player != null
			? new AetherisAdvancementsScreen(((AdvancementsScreenAccessor) opening).aetheris$lastScreen(), Minecraft.getInstance().player.connection.getAdvancements())
			: opening, false);
		// Create world: the game's screen kept underneath for its steps, shown as Aetheris's
		swap(CreateWorldScreen.class, (current, opening) -> AetherisMixinPlugin.applied("CreateWorldScreenAccessor")
			? AetherisCreateWorldScreen.forGame((CreateWorldScreen) opening) : opening, false);
		Looks.register();
	}

	/** Whether the menus are Aetheris's now. */
	public static boolean on() {
		return !FORCED_VANILLA && AetherisConfig.SPEC.isLoaded() && AetherisConfig.MENUS.get();
	}

	/** The Play screen for the game's world or server list: where the list goes back to, it goes back to. */
	private static Screen play(Screen opening, AetherisPlayScreen.Section section) {
		Screen back;
		if (opening instanceof SelectWorldScreen && AetherisMixinPlugin.applied("SelectWorldScreenAccessor"))
			back = ((SelectWorldScreenAccessor) opening).aetheris$lastScreen();
		else if (opening instanceof JoinMultiplayerScreen && AetherisMixinPlugin.applied("JoinMultiplayerScreenAccessor"))
			back = ((JoinMultiplayerScreenAccessor) opening).aetheris$lastScreen();
		else
			return opening;
		return back instanceof AetherisPlayScreen screen ? screen.show(section) : new AetherisPlayScreen(back, section);
	}

	private static void settings(Class<? extends Screen> games, Section section) {
		swap(games, (current, opening) -> new SettingsScreen(wayBack(opening, current), section), false);
	}

	/** Said by {@link #lastScreenOf} when it cannot read where a screen goes back to. */
	static final Object UNREAD = new Object();

	/**
	 * Where the Settings screen opened in place of one of the game's settings screens goes back to: where the game's
	 * would (its lastScreen). The screen showing as it opened only when that cannot be read. Never the screen showing:
	 * that may be a Settings screen going back to the game's screen being opened (with the menus switched on while it
	 * was open), and the two would each go back to the other.
	 */
	static Screen wayBack(Screen opening, Screen current) {
		return wayBack(opening, current, Menus::lastScreenOf);
	}

	@SuppressWarnings("unchecked")
	static <S> S wayBack(S opening, S current, java.util.function.Function<S, Object> read) {
		Object back = read.apply(opening);
		return back == UNREAD ? current : (S) back;
	}

	private static Object lastScreenOf(Screen screen) {
		if (screen instanceof net.minecraft.client.gui.screens.options.OptionsSubScreen && AetherisMixinPlugin.applied("OptionsSubScreenAccessor"))
			return ((com.comedymonkey.aetheris.mixin.OptionsSubScreenAccessor) screen).aetheris$lastScreen();
		if (screen instanceof OptionsScreen && AetherisMixinPlugin.applied("OptionsScreenAccessor"))
			return ((com.comedymonkey.aetheris.mixin.OptionsScreenAccessor) screen).aetheris$lastScreen();
		if (screen instanceof TelemetryInfoScreen && AetherisMixinPlugin.applied("TelemetryInfoScreenAccessor"))
			return ((com.comedymonkey.aetheris.mixin.TelemetryInfoScreenAccessor) screen).aetheris$lastScreen();
		if (screen instanceof CreditsAndAttributionScreen && AetherisMixinPlugin.applied("CreditsAndAttributionScreenAccessor"))
			return ((com.comedymonkey.aetheris.mixin.CreditsAndAttributionScreenAccessor) screen).aetheris$lastScreen();
		return UNREAD;
	}

	/** Whether a pack screen is the resource packs' (by its title, the game's own words for it). */
	static boolean resourcePacks(Screen screen) {
		return screen.getTitle().getContents() instanceof TranslatableContents words && words.getKey().equals("resourcePack.title");
	}

	static void swap(Class<? extends Screen> games, BinaryOperator<Screen> make, boolean always) {
		check(games.getName());
		SWAPS.put(games, make, always);
	}

	/** Gives the game's screen of exactly this class a look, used while every mixin named is applied. */
	static void look(String gamesClass, ScreenLook look, String... mixins) {
		check(gamesClass);
		LOOKS.put(gamesClass, new Look(look, List.of(mixins)));
	}

	private static void check(String gamesClass) {
		// (a screen nested in one of the game's, as the death screen's confirmation, is covered by the screen it is in)
		int nested = gamesClass.indexOf('$');
		if (!MenuCoverage.REPLACED.contains(nested < 0 ? gamesClass : gamesClass.substring(0, nested)))
			LOGGER.warn("{} is given Aetheris's look but is not listed as replaced (integration.menus.MenuCoverage)", gamesClass);
	}

	/** Swaps a screen as it opens, wherever it is opened from (the game, or another mod's button). */
	public static void onOpening(ScreenEvent.Opening event) {
		Screen opening = event.getNewScreen();
		if (opening == null || !AetherisConfig.SPEC.isLoaded())
			return;
		SwapTable.Entry<Screen> entry = SWAPS.find(opening.getClass());
		String name = opening.getClass().getName();
		if (entry == null || FAILED.contains(name) || !entry.always() && !on())
			return;
		try {
			event.setNewScreen(entry.make().apply(event.getCurrentScreen(), opening));
		} catch (RuntimeException | LinkageError e) {
			fail(name, e);
		}
	}

	/**
	 * Once every mod has added its widgets to a screen as it is laid out: a screen of Aetheris's with a slot for other
	 * mods' buttons (the title and pause screens) gives them their places. Registered last of the listeners.
	 */
	public static void onInitPost(ScreenEvent.Init.Post event) {
		try {
			if (event.getScreen() instanceof AetherisTitleScreen title)
				title.arrangeModButtons();
			else if (event.getScreen() instanceof AetherisPauseScreen pause)
				pause.arrangeModButtons();
			else if (event.getScreen() instanceof SettingsScreen settings)
				settings.arrangeModButtons();
		} catch (RuntimeException e) {
			LOGGER.warn("Could not place other mods' buttons on {}", event.getScreen().getClass().getName(), e);
		}
	}

	/** Draws a screen in its look, in place of the game's drawing of it. */
	public static void onRender(ScreenEvent.Render.Pre event) {
		if (!on())
			return;
		Screen screen = event.getScreen();
		String name = screen.getClass().getName();
		Look look = LOOKS.get(name);
		if (look == null || FAILED.contains(name))
			return;
		for (String mixin : look.mixins())
			if (!AetherisMixinPlugin.applied(mixin)) {
				fail(name, new IllegalStateException(mixin + " was not applied"));
				return;
			}
		try {
			if (look.look().draw(screen, event.getGuiGraphics(), event.getMouseX(), event.getMouseY(), event.getPartialTick()))
				event.setCanceled(true);
		} catch (RuntimeException | LinkageError e) {
			fail(name, e);
			// the look may have moved the screen's buttons: the screen lays itself out again, as on a change of window size
			try {
				screen.resize(Minecraft.getInstance(), screen.width, screen.height);
			} catch (RuntimeException again) {
				LOGGER.warn("{} could not lay itself out again", name, again);
			}
		}
	}

	private static void fail(String name, Throwable e) {
		if (FAILED.add(name))
			LOGGER.error("Aetheris's look for {} failed, so the game's own screen is shown in its place for the rest of this session", name, e);
	}

	/** Whether a screen's look or swap has failed this session (for the tests and the development pictures). */
	public static boolean failed(String gamesClass) {
		return FAILED.contains(gamesClass);
	}
}
