# The modern menus, batch 1

Built 2026-12-04 from the modern menus plan in Claude Docs (written the same day), on the branch
`worktree-modern-menus`. The goal is every one of the game's menus in the video settings screen's look. Batch 1 sets up
the parts the rest is built on. It also does the screens that need no rebuilding: the game's dialogs and its waiting
and loading screens.

## Where things are

- `integration/menus/kit/`: the look, shared by every menu.
  - `MenuTheme` holds the colours.
  - `MenuDraw` draws the panel, the dialog box, buttons, the chevron, the lock, the checkbox, headings, the scroll bar,
    the progress bar and busy bar, and cuts text short with an ellipsis.
  - `MenuButton` is a game button drawn in the look.
  - The video settings screen and the first-launch suggestion now draw through the kit, with no change to how they look.
- `integration/menus/Menus.java`:
  - the Menus switch;
  - the two ways a screen becomes Aetheris's, a swap or a look;
  - the guard.
- `integration/menus/SwapTable.java`: which screens are swapped for one of Aetheris's as they open, matched by exact
  class.
- `integration/menus/ScreenLook.java` and `Looks.java`: the dialogs and waiting screens, drawn in the look.
- `integration/menus/ModButtons.java`: the buttons other mods add to a game screen that Aetheris replaces, kept for
  Aetheris's screen. It is used from batch 2, by the title, pause and options screens.
- `integration/menus/MenuCoverage.java`: every game, Realms and NeoForge screen, and what becomes of it:
  - replaced (with `BUILT` saying which are done);
  - restyled;
  - left alone.
- `mixin/*ScreenAccessor.java` and `mixin/AbstractWidgetAccessor.java`: read access to the screens' messages and
  progress, and the button's hovered flag. None of them changes the game, and all are in the plugin's `NOT_DEPENDED_ON`.
- Tests: `MenuCoverageTest`, `ModButtonsTest` and `SwapTableTest` (in `integration/menus`).

## How it behaves

- **Two ways in.**
  - **Swap.** A screen rebuilt as one of Aetheris's is swapped as it opens (`ScreenEvent.Opening`), by its exact class.
    Another mod's screen that extends one of the game's is that mod's, and opens as it is. Today only the video
    settings screen is swapped. The title and pause screens come in batch 2.
  - **Look.** The game holds on to some screens after opening them. The world list asks whether the screen showing is
    still its progress screen, and the death screen delays its own confirmation's buttons. Those screens stay the
    game's own, with their own buttons, focus and narration. Only their drawing is Aetheris's (`ScreenEvent.Render.Pre`,
    cancelled): each frame the look lays out the game's buttons in its own box, then draws the box, the text and the
    buttons.
- **Screens with a look:**
  - confirm, confirm link (with the warning when the link is not trusted), alert, notice with link, error, out of
    memory, data pack failure, experimental features;
  - generic message, generic waiting, progress;
  - world loading, with the game's own chunk map in the card;
  - "Loading terrain" when joining. Portal loading is left as the game's own: it carries the approved portal crossing.
- **Dialog layout.**
  - The box is up to 360 wide, with the title, the message and any warning in the accent's muted tone.
  - Buttons go side by side when each fits, and are stacked otherwise.
  - Widgets that are not buttons (a checkbox, say) are drawn by the game in their place.
- **Loading layout.** The card is up to 300 wide, with a title, a line of detail and a progress bar. When there is no
  measure of progress, a busy bar slides a third of its width every 1.6 s.
- **The switch.**
  - Settings, Advanced, Menus: Aetheris / The game's own (`aetherisMenus` in the config, on by default).
  - `-Daetheris.vanillaMenus=true` forces the game's own whatever the setting says.
  - With it off, nothing is drawn or swapped, except the video settings screen, which is Aetheris's either way because
    it is the only way to set the engine.
- **The guard.**
  - If a look throws, or one of the mixins it needs was not applied, it is not used again this session.
  - The log says which look and why, and the screen lays itself out again as on a window resize, so the game's own
    screen is shown.
  - A swap that throws leaves the game's screen opening.

## Checking it

- `./gradlew test` covers this. `MenuCoverageTest` lists every screen class in the game's jar (130 in 1.21.1) and fails
  on any screen that is in no group, or in two. It also fails on a name in a group that is not a screen.
- `./gradlew runClient -PdevMenus` opens confirm, alert, link, error, message, waiting and progress screens in the world.
  It saves `menus-*.png` pictures in the run folder's screenshots, and the log says which class each picture shows and
  whether its look failed.
- `-PdevSettings` still pictures every settings section, now drawn through the kit.

# The modern menus, batch 2

Built 2026-12-04 on the same branch: the title screen, the pause menu with Open to LAN, the death screen, and the
restyling of every menu that is not rebuilt.

## Where things are

- `integration/menus/AetherisTitleScreen.java` and `AetherisPauseScreen.java`: the two screens. Both extend the game's
  own (`TitleScreen`, `PauseScreen`), so NeoForge's `ScreenEvent.Init` reaches them and other mods add their buttons to
  them as they would to the game's.
- `integration/menus/ModSlot.java`: the slot for other mods' buttons. Every widget the screen adds itself is marked as
  its own; whatever else is on the screen after every mod has had its turn (`Menus.onInitPost`, registered last) is
  another mod's, and is laid out in the slot under "From other mods". Buttons a mod adds by a mixin into the game's
  `init` are caught too: the game's own screen is laid out once out of sight (`ModButtons`) and any button on it that
  the game does not make is carried over.
- `integration/menus/LastPlayed.java`: Continue's record of the world or server played last
  (`aetheris/last_played.json` in the game folder, written on joining). With no record, or when its world is gone,
  Continue offers the world the game lists as played last. Realms and LAN games are not recorded.
- `integration/menus/MenuPanorama.java`: the panorama shipped with the mod
  (`assets/aetheris/textures/gui/title/background/panorama_0..5.png`), shown behind the title screen and every menu that
  shows the game's panorama. Without the six files, the game's own.
- `integration/menus/Restyle.java` and the mixins `AbstractButtonMixin`, `AbstractSliderButtonMixin`, `CheckboxMixin`,
  `EditBoxMixin`, `MenuBackgroundMixin`, `AbstractSelectionListMixin`: the restyling.
- `integration/menus/kit/MenuDropdown.java` and `MenuLink.java`: a dropdown (the pause menu's difficulty and LAN game
  mode) and a text link.
- `mixin/DeathScreenAccessor.java`: the death screen's cause and score, for its look.
- `integration/DevPanorama.java`: renders panorama candidates with the engine (see Checking it).
- Tests: `LastPlayedTest`, `RestyleTest`.

## How it behaves

- **Title screen.** A panel in the middle of the screen, across and up and down (the owner), over the panorama: the logo, "with Aetheris" and the splash, then:
  - Continue (when there is something to continue), naming the world, or the server with "(server)";
  - Play, which opens Worlds, Servers and Realms under it (Servers and Realms greyed with the game's reason when
    multiplayer is not allowed);
  - Settings, Mods, Quit game;
  - other mods' buttons;
  - Language and Accessibility links.

  NeoForge's version lines stay at the bottom left; Aetheris's version and the credits link at the bottom right. The
  demo's title screen is left as the game's. On a short window (under 330 high) the logo is left out.
- **The panorama** shipped is inside a trial chamber, the room with the spawners (the owner's pick of three: snowy
  peaks at sunrise, the same at sunset, the trial chamber), six faces at 1024, as the game's own.
- **Other mods' buttons** (the slot): a button is shown once, however it came (a mod's listener, or found on the
  game's screen built out of sight); icon buttons (24 wide or less: Create's logo, Supplementaries', Dailies' squares)
  keep their size, side by side; a mod's line of words (Dailies' heading on the pause menu) is a small heading in the
  menus' quiet colour; and a button a mod adds after every listener (Supplementaries' beside Mods) is given its place
  when the screen is next drawn. Checked with Create, Supplementaries and Dailies 1.4.1. Dailies' own screens keep
  its look (the owner: only its buttons on the menus rebuilt, for now).
- **Music** starts at 0 on a new install (the owner; `OptionsMixin`): only the default, a saved volume is kept.
- **Pause menu.** A rail at the left: Resume, Settings, Advancements, Statistics, then Open to LAN (single player, not yet
  open) or Players, Server links if the server sends any, Mods, other mods' buttons, then Save and quit (or Disconnect)
  and the Feedback and Report a bug links. The world card at the bottom right gives the world's name, game mode and
  difficulty, with a difficulty dropdown and the lock. The dropdown is greyed with the reason in hardcore, on a server,
  or once locked; the lock asks first, as the game's does. The pause screen without its menu (F3 and Escape) is the
  game's.
- **Open to LAN** is a panel beside the rail (the game's own screen, when another mod opens it, becomes the pause menu
  with the panel open): game mode, commands allowed, port, Start and Cancel. It checks the port as the game does.
- **Death screen.** A look, as batch 1's dialogs: the title, the cause and the score in the box, and the game's own
  Respawn and Title screen buttons, still held back a second. The confirmation behind Title screen has a look too.
- **Restyling.** On every screen that is a menu, the game's buttons, sliders, checkboxes, text boxes, lists and the menu
  background are drawn in the look; the screen's layout, text and behaviour stay its own. This covers the game's options
  screens, Realms and reporting (decision D5), and other mods' menus and config screens. Not restyled: inventories and
  containers (any mod's too), chat, the sign, book and command block editors, the credits, and the screens
  `MenuCoverage` leaves alone. If drawing a restyled widget throws, restyling is off for the session and the log says
  why.
- **The switch.** Menus set to the game's own turns all of it off: no swaps, no looks, no restyling, the game's
  panorama.

## Checking it

- `./gradlew test`: the new tests, and `MenuCoverageTest` with the title, pause, LAN and death screens built and the
  advancements screen moved to replaced (decision D4; its rebuild comes in a later batch).
- `-PdevMenus` now also pictures the title screen, the pause menu, the LAN panel, the death screen, the restyled options
  screen and NeoForge's own config screen, with a stand-in mod button ("World map (a mod's button)") on the title and
  pause screens (`-Daetheris.devModButton=true` adds it on its own).
- `-PdevPanorama="peak@12300,water@23500,spawn@6000"` renders panorama candidates with the engine into
  `screenshots/aetheris-panorama/<spot>/`. Spots are `peak`, `water`, `spawn`, `here` or `x y z`, each with an optional
  time of day, and also `mountain` (the nearest peaks) and `trial` (the biggest room of the nearest trial chamber);
  spots within 64 blocks of where the player starts are skipped (`-Daetheris.devPanoramaAway`). With automatic exposure
  on, the six faces of a spot share the exposure the view ahead settled at (`AutoExposure.hold`), or their edges would
  not meet. The difficulty is peaceful meanwhile; the time, weather, difficulty, the player's place and game mode are
  put back after. `-PdevQuit` quits the game when the pictures are done; `-PdevModButton` adds the stand-in button
  on its own.
- Not built: the plan's "What's new in Aetheris" card on the title screen. The repo has no changelog for it to read.
