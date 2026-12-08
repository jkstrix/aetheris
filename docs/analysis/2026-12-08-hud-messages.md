# Boss bars, toasts and advancement messages

Built 2026-12-08 on `main`, from the owner's picks on the HUD messages design canvas (five designs for each). The picks
were:

- **Boss bars 3 · Inline**
- **Alerts 5 · Tagged card**
- **Advancement messages 3 · Ribbon**
- **other mods' toasts too**

The look is the Journal's (the advancements screen). It is written down as the "Aetheris Journal" design system, which
the canvas uses.

## Where things are

- `integration/hud/Hud.java`:
  - the switch: the "Boss bars and messages" row under Menus in the settings screen, the `aetherisHud` config value,
    and `-Daetheris.vanillaHud=true` to force the game's own;
  - the three parts (boss bars, toasts, ribbons), each failing to the game's own for the session on any error.
- `BossRow.java` and `BossBars.java`: the boss bars.
- `Toasts.java`, `Cards.java`, `KeyCaps.java` and `ModToasts.java`: the toasts.
- `RibbonClock.java` and `Ribbons.java`: the advancement ribbon.
- Mixins:
  - `BossHealthOverlayMixin`: draws the boss bars.
  - `ToastComponentMixin`: render, getToast and clear.
  - `GuiGraphicsToastMixin`: other mods' toasts.
  - Read-only accessors for the advancement, recipe, tutorial and system toasts.
  - All of them are in the plugin's `NOT_DEPENDED_ON`.
- `kit/MenuDraw` gained the Journal's shapes (box, outline, dashed, octagon), shared with the advancements screen.
- Tests: `BossRowTest`, `KeyCapsTest`, `CardsTest`, `ModToastsTest` and `RibbonClockTest` (in `integration/hud`).
- Dev pictures: `-PdevHud` (`integration/DevHud`, left out of the release jars). It makes everything on the client, so
  nothing is written to the world. It saves hud-1 (a challenge's ribbon and every kind of card), hud-2 (a goal's) and
  hud-3 (a task's).

## How it behaves

- **Boss bars.**
  - Each boss gets one row: a colour stripe, its name in a dark tag, the bar and the percentage.
  - The tags are as wide as the widest name, within the screen, and the rows are centred.
  - Notched bars show their notches. Health just lost shows as a fading trail that holds for a moment, then falls.
  - NeoForge's per-bar event is still posted for every row, with vanilla's place. A mod that cancels it and draws its
    own bar keeps working.
- **Toasts.**
  - Toasts become cards in a stack at the top right. Each card can be as tall as it needs, where the game's slots are a
    fixed 32 pixels.
  - Each card starts with a kind chip:
    - **Tips** show the key as a key cap ("Hold [Left Button]") and their progress.
    - **Recipes** show up to four of the new items, newest first, and "+N" for the rest.
    - **System messages** say Notice or Warning. The warnings are the game's failures: packs, world access, chunk
      load and save, low disk space, and unsecure server.
  - The game keeps its queue, its timing, its sounds and its in-place updates (getToast), so new recipes still join the
    card showing.
- **Other mods' toasts.** A toast of a class the game doesn't have keeps its own drawing, on the card's panel:
  - Any texture it draws over its whole area (its background) is left out.
  - Dark text is lightened to read on the dark panel.
  - Its item, words and marks are its own.
- **Ribbons.**
  - Advancements are taken from the game's toasts as they are added (NeoForge's ToastAddEvent) and shown one at a time
    as a band across the screen, under the boss bars.
  - The strength follows the kind:
    - A challenge is loud, with its title at twice the size.
    - A goal is a full band.
    - A task is a thin, quiet band.
  - Each band says the kind earned and the tab ("Challenge earned · Nether").
  - The game's sounds are kept.
  - A ribbon shows as long as the game's toast would. It is cut to half when two or more wait.
  - While a ribbon shows, the toast stack moves below it.
- **Switched off, or a failure.** The toasts and ribbons showing go back to the game's queue, as its own toasts.

## Not done

- No look was asked for when the HUD is hidden (F1): nothing shows and nothing moves on, as in the game.
- Seen in the game and approved by the owner on 2026-12-08 ("That works"), after the fix for the toasts giving themselves back to the game at the first toast (a tip's accessor was waited for before any tip existed).
