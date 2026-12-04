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

# The modern menus, batch 3

The one Settings screen: the game's Options screen and its sub-screens folded into the video settings screen as groups
of sections, with a search box, key binds that say a shared key in words, and the resource packs as two lists.

## Where things are

- `integration/settings/SettingsScreen.java` is now the one Settings screen. It extends the game's `OptionsScreen`, so
  mods' listeners for that screen reach it, and `getTitle()` says "Settings".
- `integration/settings/Section.java` has the new sections, each in a `SectionGroup` (`SectionGroup.java`): Video (the
  ten sections as they were), Sound, Controls (Movement, Mouse, Key binds), Interface (Chat, Language, Text and font,
  Accessibility, Menus), Account (Skin, Online, Telemetry), Packs (Resource packs), About (Credits) and Other mods.
- `integration/settings/SettingsModel.java` declares the new rows as data, as before. `GameOption.java` holds every game
  option as a whole number with the game's default; `ConfigStore.java` reads and writes each through the game's
  `Options`, so each change has the game's own effect (a new sound device reloads the sound engine, and so on).
- `Setting.java` has new kinds: `ACTION` (a button that opens a link, the credits or a folder), `KEYS`, `LANGUAGES`,
  `PACKS` and `MOD_BUTTONS`. `alsoIn` shows a row in a second section.
- `KeyBindRows.java` lists and binds keys, the game's way with NeoForge's modifiers. `KeyClash.java` words a shared key.
- `PackLists.java` holds the two resource pack lists, through the game's `PackSelectionModel`.
- `SettingsSearch.java` matches a search.
- `integration/menus/Menus.java` swaps the game's `OptionsScreen` and each sub-screen for the Settings screen at its
  section: Sound, Controls (to Movement), Mouse, Key binds, Chat, Language, Font (to Text and font), Accessibility, Skin,
  Online, Telemetry, Credits, and the pack screen when it is the resource packs' (by its title). The video settings
  screen is swapped as before, whichever menus are chosen.

## How it behaves

- **One screen from both doors.** Settings on the title screen and the pause menu opens the same screen. A sub-screen
  opened from anywhere, such as the accessibility link on the title screen or a mod's button for key binds, opens it at
  that section. Esc goes back one step: it clears a search first, then closes the screen.
- **The sidebar** has the group headings over their sections. It scrolls with the mouse wheel when it is taller than
  the window.
- **Rows.** Each of the game's options is a row with a name and one line saying what it does. Names are Aetheris's,
  in the video settings' sentence case; choices use the game's own words. Continuous values are sliders (volumes, FOV,
  sensitivity, chat sizes). Choices are dropdowns (sound device, chat visibility, narrator, main hand). On and off
  values are checkboxes. A row is greyed with the reason when it needs something: prompt on links needs web links, the
  narrator needs one on the system, high contrast needs its pack, and optional data needs telemetry allowed.
- **Accessibility gathers rows**, as the game's own Accessibility screen does: subtitles, auto-jump, sneak and sprint,
  menu blur, chat opacity and spacing, view bobbing, distortion, FOV effects, glint and lightning flashes are shown
  there as well as in their own sections. A search finds each once, in its own section.
- **The field of view** moved from the game's Options screen into Camera and effects. The world's difficulty is not on
  this screen; it is on the pause menu's world card (batch 2).
- **The Menus switch** moved from Advanced to Interface → Menus, as the plan placed it. With the game's own menus, the
  Settings screen (reached only by the game's Video Settings button) shows only the video sections and Menus.
- **Search.** The box at the top right ("Search all settings", Ctrl+F) finds every row with every word typed in its
  name or description, in every section, under each section's name. Key binds are found by their name or key, and
  languages by name or region. A section's heading in the results opens that section.
- **Key binds.** The game's keys come under their categories, then "From other mods" with each mod's categories. Click
  a key, then press the new one, or a mouse button, or a modifier and a key (NeoForge's modifiers, as on the game's
  screen). Esc clears it, and right-click puts back the default. A key bound the same as another shows "Same key as
  Sprint: both act at once" under its name, with the key's box edged in the warning colour, in place of the game's red
  brackets. A changed key shows its default. Reset section puts back every key.
- **Language.** One row per language, with the one in use marked. The choice takes effect as the screen closes, as on
  the game's own screen.
- **Resource packs.** Available packs are on the left and selected packs on the right. Click a pack to move it across,
  and use the arrows on a selected pack to move it up or down. A pack made for another version asks first, as on the
  game's screen. "Open pack folder" replaces Reset section here. The packs chosen are put into effect as the screen
  closes. If the language changed too, the game loads its resources once for both. Dropping pack files on the window is
  not built yet; the game's screen copies them in.
- **Other mods' buttons** for the Options screen go in Other mods → From other mods. These are the buttons the mods'
  listeners add, and those found on the game's Options screen built out of sight. The section is there only when a mod
  has added a button.
- **Credits, Telemetry** and the accessibility guide are rows with an Open button. They open the credits roll, the
  game's links (each through the game's link confirmation) and the telemetry data folder.

## Checking it

- `./gradlew test`: `GameOptionRowsTest` checks that every game option has a row that reads it, and that every game
  option is read and written through the game's `Options` (`ConfigStore.covers`). It also checks that music's default
  is 0 (as `OptionsMixin` makes it), each section has rows, Accessibility gathers its rows, the new gates fire, the
  action rows open their places, the shared-key words are right, and the search matches every word in any case.
  `SettingsModelTest` covers every new row reading back each choice, the defaults not reading as Custom, and every row
  having its words. `MenuCoverageTest` counts the Options screen and its sub-screens as built.
- `-PdevSettings` now opens the game's Options screen (which opens the Settings screen), pictures every section, then
  pictures a search for "chat". `-PdevQuit` quits after.
- Not built: dropping pack files on the window, and the game's warning screen for Fabulous graphics on a card the game
  has warned about. Fabulous is greyed while Aetheris draws, and with Rendering mode Vanilla the choice is made without
  the warning.

# The modern menus, batch 4

Play: one Play screen for the worlds and the servers (decision D1), with each world's details, its edit form, and the
server forms in the screen, and a Create world screen with five sections in place of the game's tabs and sub-screens.

## Where things are

- `integration/menus/AetherisPlayScreen.java` is the Play screen. The sidebar has Play (Worlds, Servers, Realms) and New
  (New world, Add server, Direct join). Servers, Realms, Add server and Direct join are greyed with the game's reason when
  multiplayer is not allowed. The middle column is a list of cards with a search box over it (Ctrl+F; Esc clears it
  first). The right pane shows what is chosen. The screen remembers the section shown last this session.
- `PlayWorlds.java` is the Worlds section. The cards show each world's icon, name, when it was last played and the
  game's line about it, with a warning mark when the game would warn. The pane shows its details with Play, Edit,
  Re-create and Delete straight under them; where the pane is too short for both, the details are left out and the
  buttons are at its top (the owner, 2026-12-04). Edit opens the edit form in the pane: name, Reset icon,
  Open folder, Make backup, Open backups folder, Optimise world, and Save or Cancel. Double-click or Enter plays.
- `PlayServers.java` is the Servers section: the saved servers, then those found on the network. Each card shows the
  server's icon, name, its message, and its ping as bars (a sweep while it is being asked). The pane shows players,
  version, message and player list, with Join, Edit, Delete, Move up and Move down. Add server, Edit and Direct join
  are forms in the pane. Refresh (or F5) asks every server again; Shift with the arrows moves a server.
- `PlayDraw.java` draws the cards, the warning mark, the ping bars and wrapped lines.
- `AetherisCreateWorldScreen.java` is Create world, with Game (name, game mode, difficulty, allow commands), World
  (world type, Customise, seed, structures, bonus chest), Rules (every game rule under its category: switches as
  checkboxes, numbers as boxes, a bad number turns red and greys Create), Data packs (the two lists, as resource packs
  in Settings) and Experiments (each feature pack as a checkbox). A setting that cannot be changed is greyed with a lock
  and the reason ("Hardcore is always Hard"). The header sums up the choice ("Survival · Normal · Default").
- `kit/MenuCheckbox.java` is the checkbox.
- `integration/settings/PackLists.java` now takes any pack repository, so Create world's Data packs use it too.
- `Menus.java` swaps the game's world list and server list for the Play screen at Worlds or Servers. When the list's
  parent is the Play screen already, as when the game's multiplayer warning opens the server list, it is that screen
  again. Create world is swapped for Aetheris's.
- The title screen's Play opens the Play screen; the buttons that unfolded under it are gone.
- The top of the sidebar on the Play, Create world and Settings screens shows the screen's own title, as a window's,
  in place of "AETHERIS" (the owner, 2026-12-04).

## How it uses the game

- The world list, server list, pings, network servers, icons, joining, deleting, backups, optimising and re-creating are
  the game's own code, called the game's way, so worlds and servers behave exactly as on the game's screens.
- Create world keeps the game's `CreateWorldScreen` underneath, built out of sight, and shows its settings
  (`WorldCreationUiState`). Creating, reading the chosen data packs and putting them into effect are the game's own
  steps, called through `mixin.CreateWorldScreenAccessor`. So the temporary data pack folder, the checks on the packs
  and the experimental features warning are all the game's. The game's editors for flat and buffet worlds open from
  Customise, restyled.
- `mixin.SelectWorldScreenAccessor`, `JoinMultiplayerScreenAccessor` and `CreateWorldScreenAccessor` are not depended
  on: without one, that screen stays the game's.
- The game's multiplayer warning stays the game's screen, restyled, and opens on the way into Servers.
- With Menus off, the game's own screens are used.

## Checking it

- `./gradlew test`: `PlayScreenTest` checks the world and server searches and the ping bars. `MenuCoverageTest` counts
  the world list, edit world, server list, edit server, direct join, create world, game rules and experiments screens
  as built.
- `-PdevMenus` now also pictures Worlds and Servers (opened through the game's own lists), the Add server and Direct join
  forms, and each section of Create world.
- Not built: dropping pack files on the window, for data packs as for resource packs.

# The modern menus, batch 5

Statistics, Players, Mods, and the advancements screen as the Journal (design 2 of
`2026-12-04-advancement-designs.html`), the design the owner chose on 2026-12-04.

## What it adds

- `integration/menus/kit/MenuFrame.java`: the frame these screens share. It holds the panel, the sidebar with the
  screen's title at its top and its sections under it, the header over the content, and where everything goes. It is
  a helper the screen holds, not a class it extends, because the screens extend the game's own classes (below).
- `AetherisStatsScreen`: General, Items and Mobs in the sidebar, with a search. Items and mobs are tables whose column
  headings sort, largest first, then smallest first, then by name again. Each figure is formatted as the game formats
  it. Until the server sends the figures, it says they are being fetched, as the game's does.
- `AetherisPlayersScreen`: All, Hidden and Blocked. Each player is a card with their face. The pane beside the cards
  holds Hide or Show in chat and Report, which go through the game's own social manager and reporting.
- `AetherisModsScreen`: All mods, With settings, and Updates (greyed out when every mod is up to date). It has a search
  by name or id. A mod's pane shows its logo, version, Config, Website and Get the update, then its details and
  description. Open mods folder sits in the footer.
- `AetherisAdvancementsScreen` (the Journal) and `Journal` (its reckoning):
  - The sidebar lists the tabs under each mod's name, Minecraft first, each with a ring and its percentage.
  - The Next up strip shows the advancements closest to done in every tab, by the share of steps done. One-step
    advancements are never in it, because they are only ever none or all. Clicking a card opens its tab and its card.
    The strip folds away when the window is short, so the tree keeps its room.
  - Filters (All, Earned, In progress, Challenges, Not started) show counts for the tab and dim the rest of the tree.
    The search covers every tab: tabs without a match leave the sidebar, and the advancements that don't match dim.
  - In the tree, tasks are squares, goals have their corners cut, and challenges have a second square round them.
    Earned is amber, in progress is grey with a bar under it, and not started is greyed. You drag to move, scroll to
    zoom, and use +, - and Fit and a minimap. A tree of more than 45 advancements opens at its root, at a readable
    size.
  - The card beside the tree shows the tab's summary (its ring, tasks, goals and challenges earned, how many are in
    progress, and the latest earned) or the advancement clicked. That card has its kind, its description, when it was
    earned, its steps as a checklist (those still to do first), what comes before it and what it leads to.
  - Steps are named with the game's own names for the biome, mob, effect, item or block they are, and otherwise with
    the criterion's name made readable.
  - Keys: Up and Down move through the tabs, Left and Right move the tree, Ctrl+F searches, and Esc clears the search,
    then the card, then closes. The advancements key closes the screen, as on the game's.

## How it uses the game

- Each screen extends the game's own class, so the game's notices still reach it and anything that looks for the
  game's screen still finds it. The game sends the statistics to a `StatsScreen` (`onStatsUpdated`). It tells a
  `SocialInteractionsScreen` when players join and leave. NeoForge's mod list and the game's `AdvancementsScreen` are
  extended so that checks on the screen's class still hold. None of the game's own drawing or layout on those screens
  is used. Where the game's method would touch the parts that are not built (its lists and tabs), the screen draws and
  handles keys as `Screen` does.
- The advancements come from the game as they come to the game's screen: as the listener of `ClientAdvancements`. Choosing
  a tab tells the server, as the game's screen does, and closing the screen sends the game's closed-screen notice. The
  game only sends the advancements a player can see, so the Journal has no count of those still hidden.
- `mixin.StatsScreenAccessor`, `SocialInteractionsScreenAccessor`, `ModListScreenAccessor` and
  `AdvancementsScreenAccessor` read the screen each goes back to. None is depended on: without one, that screen stays
  the game's.
- The menus follow only their own switch (decision D3). They show with Aetheris rendering off too (the owner,
  2026-12-04).

## Checking it

- `./gradlew test`: `Batch5SearchTest` checks the three searches. `JournalTest` checks the states, Next up's order,
  step names, the search, and where a tree opens and how far it zooms. `MenuCoverageTest` counts Statistics, Players,
  Mods and the advancements screen as built.
- `-PdevMenus` now also pictures Statistics, Players, Mods and the Journal, each opened through the game's own screen.
- Still to do: one pass with Menus set to the game's own, to check every screen is the game's again.
