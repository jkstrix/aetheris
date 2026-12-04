# The video settings screen (work list O7, with FR4)

Built 2026-12-04 from the plan the owner approved (the Claude Docs plan "Aetheris video settings screen: the plan
(O7)"), on the branch `claude/settings-screen`. It replaces the game's Video Settings screen entirely, and
`integration/AetherisVideoScreen.java` is gone.

## Where things are

- `integration/settings/SettingsModel.java`: every row, section by section, with its choices, the config values each
  choice stands for, and what each row needs before it can be changed (the one table of the settings' dependencies).
- `integration/settings/QualityPresets.java`: the quality slider's six positions and the checklist of features under it.
- `integration/settings/SettingsScreen.java`: draws the model and takes the mouse and keyboard. Nothing else.
- `integration/settings/ConfigStore.java`: the model's values in the game (the mod's config, the game's options, the card).
- `integration/settings/CardSuggestions.java` and `assets/aetheris/card_suggestions.json`: the first-launch suggestion,
  shown by `SuggestionScreen.java` over the title screen.
- Tests: `SettingsModelTest`, `QualityPresetsTest`, `CardSuggestionsTest`, `CardTest` (in `integration/settings`).

## How it behaves

- Sections down the left: Rendering, Display, World, Upscaling, Lighting, Ray tracing, Atmosphere, Materials, Camera
  and effects, Advanced. The engine's sections dim while Rendering mode is Vanilla.
- Rows on the right: name, one line of description, and a dropdown, checkbox or slider. A row whose needs are off is
  greyed with a lock and the reason ("Needs Aetheris lighting", "Your graphics card can't trace rays"). Hovering a row
  shows its description and, when greyed, the reason.
- Dropdowns stand for one or more config values together (Shadows: on, distance and map size). Values set by hand in
  the config file that match no choice show as Custom, and are left alone until a choice is made.
- Changes take effect at once, as before; the config and the game's options are saved as the screen closes.
- Render distance and simulation distance apply when the slider is let go; the quality slider applies when let go.
- DLSS: choosing it asks to download NVIDIA's file if missing (the existing DlssDownloadScreen), starts at Quality (a
  native scale becomes Quality), and offers Quality, Balanced and Performance only. Jitter and motion vectors are off
  the screen: the upscalers switch them on themselves. Frame generation needs DLSS and an RTX 40-series card or newer,
  and switches Vulkan presenting on with it.
- Lightning flashes and Distortion effects are the game's own options, shown under Camera and effects; their
  descriptions say they also cover the End storm's flashes and the Nether's and End's bending (lava's shimmer stays).

## The quality slider as built

Ray traced is exactly today's defaults, so a player who turns everything on draws the approved picture at today's
cost (`QualityPresetsTest.applyingRayTracedChangesNothingFromTheDefaults`). That differs from the plan's table in two
places, both to keep that rule: Ray traced has the shadow map at its default (Medium, 96 blocks at 4096; the rays
draw the near shadows) where the plan said Ultra, and far terrain at 96 where the plan said 128. Ultra keeps the plan's
Ultra shadows and 128 chunks. Every position is a first guess until the measured cost table (item 1).

| Row | Vanilla look | Low | Medium | High | Ultra | Ray traced |
|---|---|---|---|---|---|---|
| Aetheris lighting, sky | off, vanilla | on | on | on | on | on |
| Shadows | off | Low | Medium | High | Ultra | Medium |
| Ray tracing | off | off | off | off | off | on |
| Lamp lights | off | Near | Medium | Far | Far | Far |
| Reflections | off | off | Screen-space | Screen-space | Screen-space | Ray traced |
| Light shafts / bloom / grade | off | off / Subtle / Normal | Subtle / Normal / Normal | Normal | Normal | Normal |
| Clouds | Fancy | Fancy | Aetheris | Aetheris | Aetheris | Aetheris |
| Texture relief | off | off | Normal | Normal | Deep | Normal |
| Far terrain | off | off | 64 | 96 | 128 | 96 |
| Nether atmosphere | off | off | on | on | on | on |
| Bounce, glass, glass reflections, far terrain in rays, ray budget | unchanged | unchanged | unchanged | unchanged | unchanged | High, on, on, on, Full |

The End's atmosphere is in no preset until the owner has looked at it (`QualityPresetsTest`).

## Changes from the plan

- No Atmosphere particles row: neither the Nether's nor the End's plan asks for one, and their particles are dev
  switches only.
- No Borderless window choice: the game has windowed and fullscreen only.
- Frame rate limit in the game's steps of ten (30, 60, 90, 120, 160, 200, 240, Unlimited): the game cannot hold 144.
- Smooth lighting is under World, not Lighting: it is the game's own option and must stay usable in vanilla.
- Nether atmosphere and End atmosphere are live rows (both are built now); Target frame rate is greyed "Not built yet".
- FR4: Far terrain detail (Near 192, Normal 384, Far 768 blocks) is a row under World; `-Daetheris.farDetail` still
  wins when given, for trying other distances.
- Item lights and Glass reflections are settings now (`itemLights`, `glassMirrors`); their `-D` switches set to
  false still hold them off.
- The Vulkan probe now also reports the card's vendor, its largest heap of video memory and whether it is integrated,
  and keeps its last answer for the screen.

## First-launch suggestion

As the plan: once a session at most, over the title screen, when the card's name and memory differ from
`suggestedFor`. Three buttons: Use these, Keep my settings, Video settings (Esc keeps). Whichever is chosen is
remembered. A suggestion sets only the quality slider position and the upscaler (plus the far terrain cap and far
terrain left out of the rays on cards with 8 GB or less); it never switches frame generation on and never touches the
display options. "Suggest for my card" in the Rendering section shows it again. `-Daetheris.noSuggestion=true` keeps
it from showing (for test runs).

## Still open

- The owner's look at the screen in the game (a picture batch).
- The slider's positions, from the measured cost table (item 1).
- Target frame rate (O7's engine side), and FAR16's part 2 (coarser far terrain for rays, chosen by the slider).
- The suggestion table's per-card choices are guesses until measured on real cards.
