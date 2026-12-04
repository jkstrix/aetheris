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
