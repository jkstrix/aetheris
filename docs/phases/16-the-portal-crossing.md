# The Portal Crossing

Date: 2026-11-30. On branch `portal-crossing`. The owner's words: "I want a new nether portal transition. I want to remove
the wobble and lean into the lighting and craziness of our new portal design", and "flashing lights, swirling vortexes
and colourful lightning, no more purple wobble".

Built, unit-tested on the fake device, and the shader compiled for OpenGL by shaderc in the tests (both programs it
makes). The shader has also been **run on this machine's GPU outside the game** (a standalone OpenGL context, with a
screenshot of the owner's world standing in for the frame, and the timeline's numbers chosen by hand), to look at stills of
each stage and to time it. **Nothing here has run in the game.** The hooks into the game are verified against the
decompiled NeoForge 1.21.1 sources, not by running them; the look is a first cut to be tuned on the card.

## What it is

While the engine draws, the look ("Fantasy Colour") is on, the new setting **Portal Crossing** is on, and the player's
portal strength comes from a portal (not the Confusion effect), going through a Nether portal is drawn as the portal's own
tear closing in over the screen, made of the same material as the approved portal (`lib/rift.glsl`): the same blocky
sixteenth-of-a-block pixels, the same palette (near-black violet skin, dark red rivers, bright red veins that beat, cracks
that surge red-orange, the violet rim, white-violet sparks), the same heartbeat, the same turning. In its place the game's
own effects of the portal give way:

1. **No wobble.** The game's projection warp (`GameRenderer.renderLevel`) is not applied.
2. **No purple overlay.** `Gui.renderPortalOverlay` draws nothing.
3. **No purple loading screen.** Between the worlds the game shows `ReceivingLevelScreen`, whose background for a Nether
   portal is the portal's purple texture stretched over the screen. While the crossing has drawn the screen as all tear
   beneath it that frame, that background is left out and the player stays inside the tear between the worlds (the
   screen's "Downloading terrain" words, and the hotbar, are drawn over it as ever). This one was not in the brief's list;
   it is the same purple, and the brief's "at s = 1 the screen is all tear" would otherwise be cut by a flash of purple. It
   has its own guard (below) and is easily taken out if unwanted (`ReceivingLevelScreenMixin`).

With the Confusion (nausea) effect the game's own wobble stays exactly as it is, and nothing of this is drawn.

## The stages of s

s is the game's own strength, `spinningEffectIntensity`, interpolated by the partial tick exactly as `renderLevel` does
for its wobble (`Mth.lerp(partialTick(true), o, now)`), so a paused game holds still. Verified in
`LocalPlayer.handleConfusionTransitionEffect`: it rises 0.0125 a tick in a portal (0 to 1 in 80 ticks, four seconds, for a
survival player; creative players are sent after one tick), falls 0.05 a tick after (a second), and is not moved while the
loading screen is shown (`aiStep` skips it then).

- **Going in, s from 0.** The tear closes in from the screen's edges as an iris: an opening whose shape is between a
  circle and the screen's own shape (`OPEN_SHAPE`), sized `OPEN_FROM * (1 - s)^OPEN_CURVE` of the way to the corners, so
  at the first touch only the fingers in the corners show and it is shut at s = 1. Its rim is ragged with the skin's dark
  fingers (the portal's own, grown in over the first `FINGERS_GROW` of s) and small steps, and burns: red-orange in its
  cracks (`RIM_HOT`, the portal's crack colour) and the portal's violet just outside. Beyond the rim the skin is worn
  through (the depth shows there: stars, the violet stain, now and then the red country) and thickest towards the edges.
- **The swirl.** Two layers of the skin turn against each other about the middle (the second at `COUNTER_TURN` of the
  first's speed, backwards), each wound into a spiral tightest at the middle and wound tighter as s rises; a band just
  outside the rim (the throat) turns `THROAT_SPEED` times as fast, so the skin turns faster nearer the middle. The speed
  grows from the portal's own skin's turn at s = 0 to `TURN_FASTEST` at s = 1 (CPU, `CrossingTimeline`: the angle is
  added up frame by frame, so a change of speed never whips the pattern round). Four small whirlpools drift round with
  the second layer, each a little spiral of the skin's rivers with a dark eye, placed by hash between the rim and the
  corners. The world still seen through the opening falls inward (each pixel shows what is `PULL` of the way further out at
  s = 1 and at the corners, red a little further and blue a little less, so its edges fringe) and is twisted round about
  the middle by up to `TWIST` radians, most at the middle. Nothing sways: it is one way, inward and round.
- **Lightning.** Forked bolts leap from the rim outward, and between whirlpools: thin, bright, jagged (a slow wander with
  sharp jags, two forks each), a few frames each, restriking (flickering) while they live, in white-violet, hot magenta,
  electric blue-violet, red-orange and, one in thirty-odd, a sickly green as a shock. More of them and more often as s
  rises: none below s = 0.15, up to 14 a second at s = 1, half as many again in the finale. Each lights the skin round it
  while it lives.
- **Flashing lights.** Each bolt and each heartbeat stroke asks for a flash: the whole picture lifted in its colour, most
  near where it came from. The heartbeat quickens from the portal's rate to three times it at s = 1, and each stroke sends
  a ring out from the middle to the corners as the portal's does. Flashes are rationed (see the accessibility section): at
  most one starts every 0.34 seconds, each faded in 0.22.
- **The finale (s from 0.875, the last half second, and between the worlds).** Flashes come at the ration's limit, bolts
  half as many again; at s = 1 the screen is all tear, and through the worn middle the depth rushes outward as if falling
  in (the stars laid out by the logarithm of the distance from the middle, so they open out and stretch as they come).
- **Between the worlds.** While the loading screen is shown the crossing is held at s = 1, all tear (not interpolated:
  see below).
- **Arriving.** The tear is burnt away from the middle outwards: the opening grows from the middle, fast at first
  (`ARRIVE_CURVE` under 1), its rim brighter (`RIM_ARRIVING`) and the skin by it burning; one last large white-violet flash
  at the start (it waits for the ration if it must, at most a third of a second), three bolts at once and a few more; the
  world thrown outward from the middle by up to `PULL_ARRIVE`, dying away with s. It takes the game's own second (s
  falling 0.05 a tick), and never less than `CrossingStrength.ARRIVAL_SECONDS` (1) of game time, so a creative player,
  sent through after one tick, sees it too.
- **Backing out** (s falling without having crossed: the player stepped out) is drawn as going in, unwinding.

The world's own light is not touched (the pass is over the finished picture; automatic exposure has measured before it),
and the Nether portal block's look is not touched (`lib/rift.glsl` is unchanged; a test holds it to its text as of
4db9cc8).

## Rising, falling and the dimension change

The strength alone cannot tell "falling because I stepped out" from "falling because I arrived". The dimension change is
told by the player object: `ClientPacketListener.handleRespawn` makes a new `LocalPlayer` for the new world and copies
both numbers into it (`localplayer1.spinningEffectIntensity = localplayer.spinningEffectIntensity`, and the old value). So
a new player that comes with a strength above nothing has crossed (`CrossingStrength`). What the fields are on the first
frames in the new world, and what is done:

- During the loading screen they are frozen at the old player's last tick, typically 0.9875 and 1. Interpolated, s would
  run from 0.9875 to 1 and back twenty times a second as the partial tick goes round (the opening flickering). So the
  crossing is held at 1, not interpolated, while the screen is shown.
- On the first frames after it, before the next tick, they still say "rising" (0.9875 to 1). That is not taken for going in
  again; only a rise after the strength has been seen to fall is. And the arrival's strength only ever falls (the copied
  numbers' last rise ends after the arrival has begun; it is held off).
- The arrival's clock is the new player's own ticks (`tickCount`, which the client level moves each tick), from the first
  frame without the loading screen, plus the partial tick.

## How it is drawn

`integration/AetherisClient.bringUpToSize`, once the world has been brought up to the window's size: the upscaler (or
DLSS), then motion blur, then **the crossing** (`integration/PortalCrossing.worldFinished`, `crossing/CrossingPass`), then
frame generation is given the frame; the interface after. So it is over the world and the hand and under the interface,
at the window's size. Three draws, inside one preserved graphics state, timed as a stage ("portal crossing" in the
overlay's figures, and "engine: the portal crossing" in the whole frame's ledger):

1. the window's colour copied (`util/copy.frag`) into a texture of the crossing's own;
2. the tear (`crossing/crossing.frag` with `TEAR` defined), once for each of the portal's pixels on the screen, into a
   small RGBA16F picture of its own (160 up, as many across as the window's shape asks: about 285 × 160 at 16:9). The tear
   is blocky, so every screen pixel within one of the portal's pixels works out the same; done for every pixel of a 4K
   window it cost about 0.62 ms of an RTX 5090, done this way about 0.05 ms in all;
3. the crossing at the window's size (`crossing/crossing.frag`): the world through the opening, the tear read from that
   picture, the bolts and the flash, into the window's colour.

Timed offline on this machine's RTX 5090 at 3840 × 2160 (both draws of the shader, not the copy): **0.05 ms** with no
bolts at any s; **0.45 to 0.66 ms** with eight bolts alive at once, the most there can be (two or three are alive at a time
at the default rate, about 0.2 ms). Not measured in the game.

Nothing exists until the first frame with a crossing. When a crossing ends, the window-sized copy and the tear's picture
are let go of at once; the programs are kept 30 seconds of game time (so the next portal does not compile them again), and
let go of then. Switched off (the setting, the look, the engine), everything is let go of at once.

**Frame generation.** The crossing is drawn before frame generation is given the frame, so the frame it is given (its
"hudless" picture) has the crossing in it, and a generated frame is made from two such frames with the world's motion
vectors. That is right for what the crossing is, a picture over the world that changes from frame to frame: drawn after the
hudless capture, DLSS would take every pixel it changed for interface and not interpolate it, and since the crossing changes
every pixel of the opening too (the world falls inward and turns), that would be the whole frame, halving the frames shown
for the length of the crossing. The cost of the way chosen: where the camera turns while standing in the portal, a
generated frame moves the screen-fixed tear by up to half a frame's camera motion, a slight smear in a swirl that is
moving anyway. Not seen.

**DLSS and the temporal upscaler** run before the crossing, so their history never holds it (it would ghost). **Motion
blur** runs before it, so the tear is not smeared by the camera's motion. **Automatic exposure** measures before the hand,
so the tear does not change the exposure. **Vulkan or OpenGL presenting**: the main target's colour is what is presented,
after the interface, either way; the crossing is in it.

## The hooks, and why they are safe

All three are `require = 0`: if one does not apply (another mod, another NeoForge build), the game's own effect simply
stays. None is among the mixins the engine refuses to start without (`AetherisMixinPlugin.TARGETS`); the two new mixin
classes are in its `NOT_DEPENDED_ON` (the wobble's hook is a new method in `GameRendererMixin`, which was already there).

- **The wobble**: `GameRendererMixin.aetheris$noWobble`, `@ModifyExpressionValue` on the one call of `Mth.lerp(FFF)F` in
  `GameRenderer.renderLevel` (verified: `float f3 = Mth.lerp(f, player.oSpinningEffectIntensity,
  player.spinningEffectIntensity) * f2 * f2; if (f3 > 0.0F) { ...rotate, scale, rotate... }`, and no other `Mth.lerp` in that
  method). MixinExtras is on the project's class path (the existing `@Local` comes from it; the build compiles the new
  hook). While the crossing replaces the portal's effects the strength handed on is 0, so `f3` is 0 and the projection is
  left alone; otherwise the game's own value goes on untouched. The same code is the nausea wobble: a player with Confusion
  is never replaced.
- **The purple overlay**: `GuiMixin`, `@Inject` at the head of the private `Gui.renderPortalOverlay(GuiGraphics, float)`,
  cancelled under the same conditions. (`Gui.renderCameraOverlays` calls it when the strength is above nothing and the
  player does not have Confusion.)
- **The loading screen**: `ReceivingLevelScreenMixin`, `@Inject` at the head of `renderBackground`, cancelled only when the
  screen's reason is `NETHER_PORTAL`, the conditions hold, and the crossing was drawn this very frame as all tear (the
  engine's frame number is checked). In any other frame the screen is the game's own. Verified: the world is drawn while
  the loading screen is shown (`GameRenderer.render` draws the level whenever there is one), and `Screen.render` draws the
  background first.
  **Except one frame** (seen by the owner on 2026-12-01 as a purple flash as the world loads): `Minecraft.setLevel` sets
  the screen and then forces a tick, `runTick(false)`, which renders a frame with the world left out, so the crossing was
  not drawn under it and the purple showed. Now, in a loading screen frame in which the crossing was not drawn, if a
  crossing was shown at the last frame and the conditions hold, `PortalCrossing.coverLoadingScreen` draws it there and
  then, from the screen's `renderBackground` (the interface queued so far flushed first), into the main target, and the
  background is left out. The old player and the old world are still the game's at that moment, so `CrossingStrength`
  takes the loading screen with the old player's strength above nothing as between the worlds already (all tear; before,
  it was "going in" at the old strength, and the screen's guard let the purple through). The copy it reads is the cleared
  target, which an all-tear screen never shows. Seen in the test game's log: the forced frame now drawn as between the
  worlds; seen by the owner, 2026-12-01: "Perfect".

The conditions (`Crossing.replacesGame`): the setting on, the look above 0, the engine drawing the world (so F10 gives the
game's own effects back at once), the picture shown (not a debug layer, not a panoramic screenshot), a player, and not
the Confusion effect.

## Accessibility

The game's two accessibility options are read each frame:

- **Hide Lightning Flashes** (`options.hideLightningFlash()`): **no bolts and no flashes at all**, not even the arrival's;
  no rings; the heartbeat is not quickened and shows only as a slow, gentle swell (a cosine at the portal's own rate,
  `SWELL` strong, in the veins and the rim). The tear, the swirl, the whirlpools and the fall inwards remain.
- **Distortion Effects** (`options.screenEffectScale()`, 0 to 1): multiplies the fall inwards and the twist, the speed of
  every turning (the layers, the throat, the whirlpools, the depth), the rush of the depth, and the tear's breathing and the
  drift of its fingers. At 0 the tear closes still and quiet: nothing turns, nothing is pulled, and the world through the
  opening is exactly the world.

**Never more than three flashes a second over the whole screen.** Whole-screen brightness changes come from one place,
the flash, and the flash is rationed on the CPU (`CrossingTimeline`), where every bolt and heartbeat that asks for one is
known: a flash starts only when the last started at least `FLASH_GAP` (0.34 s) of game time before, so never more than
three in any second; each fades to nothing within `FLASH_LENGTH` (0.22 s), before the next may start; a request that cannot
be granted is dropped (the arrival's waits up to half a second); and the ration carries from one crossing to the next. The
owner's flash multiplier changes how strong a flash is, never how often. The rest of what changes brightness is local and
thin: bolts (thin lines, which may come faster, as the brief allows), their light on the skin round them, the veins and
cracks, the ring. Unit-tested (`CrossingTimelineTest`): at frame rates from 4 to 500 a second, at the full crossing in its
finale, with bolts and flashes multiplied to the most allowed (10), over 60 seconds, every gap between flash starts is at
least 0.34 s, no four fall within a second, and each has faded to nothing before the next starts; likewise for a whole
crossing at 60 frames a second, and across two crossings back to back.

## Every tunable

All of the look is in `shaders/crossing/crossing.frag`, at the top, each with a comment. (The dev reload does not reload
engine shaders; the crossing's programs are made again the next time a crossing starts after they were let go of, that is,
30 seconds after the last crossing or when the setting is switched off and on, and they read the shader files afresh then.)

| Constant | Default | What it does |
|---|---|---|
| `SCREEN_BLOCKS_HIGH` | 3.0 | how many portal blocks the screen's height spans: the size of the tear's blocky pixels (at most 10) |
| `CROSSING_EXPOSURE` | 1.0 | the exposure the rift's light is fitted to the screen at (the Nether's) |
| `OPEN_SHAPE` | 0.6 | the opening: 0 a circle, 1 the screen's shape |
| `OPEN_FROM`, `OPEN_CURVE`, `ARRIVE_CURVE` | 1.12, 0.9, 0.55 | the opening's size, going in and arriving |
| `FINGER_REACH`, `FINGER_SCALE`, `FINGERS_GROW`, `RIM_ROUGH` | 0.35, 1.2, 0.15, 0.08 | the rim's fingers and steps |
| `RIM_WIDTH`, `RIM_GLOW`, `RIM_ARRIVING`, `RIM_EVEN` | 0.025, 1.1, 1.6, 0.12 | the burning rim: width, brightness, extra arriving, share lit all along |
| `RIM_HOT`, `RIM_VIOLET` | the portal's | the rim's colours |
| `BURN_WIDTH`, `BURN` | 0.25, 1.2 | arriving: how far in and how hot the skin burns by the rim |
| `SKIN_DARK`, `SKIN_LIGHT`, `RIVER`, `VEIN`, `CRACK` | the portal's | the skin's colours |
| `SKIN_BIAS` | 0 | added to the skin's thickness everywhere |
| `CRACK_EAGER` | 4 | how often the cracks surge at s = 1 (the portal's 10 at s = 0; lower is more often) |
| `COUNTER_TURN` | 0.65 | the second layer's speed, backwards, as a share of the first's |
| `SPIRAL_INNER`, `SPIRAL_OUTER`, `SPIRAL_GAIN` | 1.8, 0.9, 1.5 | the layers' spirals, and how much tighter at s = 1 |
| `THROAT_SPEED`, `THROAT_WIDTH`, `THROAT_FROM` | 2.5, 0.45, 0.3 | the fast band by the rim |
| `VORTICES` | 4 | how many whirlpools (also `CrossingTimeline.VORTICES`) |
| `VORTEX_NEAREST`, `VORTEX_SPREAD` | 0.25, 0.5 | where they sit between the rim and the corners |
| `VORTEX_SIZE`, `VORTEX_SIZE_SPREAD`, `VORTEX_WIND`, `VORTEX_SPIN`, `VORTEX_EYE` | 0.40, 0.30, 2.2, 3.0, 0.9 | their size, winding, spin and dark eye |
| `DEPTH_CELLS_ROUND`, `DEPTH_CELLS_OUT`, `DEPTH_STAR_CHANCE`, `DEPTH_STREAK`, `DEPTH_TURN`, `DEPTH_NEAR` | 48, 6, 0.9, 2.5, 0.25, 0.08 | the depth's stars: density, chance, how drawn out as they rush, turning |
| `DEPTH_DARK`, `STAR_COLD`, `STAR_WARM`, `STAIN_VIOLET`, `STAIN_BLUE`, `COUNTRY` | the portal's | the depth's colours |
| `COUNTRY_MORE` | 0.6 | how much more often the red country is glimpsed at s = 1 |
| `PULL`, `PULL_CURVE`, `PULL_FRINGE`, `PULL_ARRIVE` | 0.45, 1.3, 0.06, 0.35 | the world's fall inward, its fringe, and its throw outward arriving |
| `TWIST`, `TWIST_CURVE` | 1.6, 1.5 | the world's twist |
| `RING_STRENGTH`, `RING_WIDTH`, `RING` | 0.5, 0.06, the portal's | the heartbeat's ring |
| `SWELL` | 0.35 | the heartbeat's swell with Hide Lightning Flashes |
| `BOLT_COLOURS` | five and the heartbeat's | the bolts' colours (light, before fitting to the screen) |
| `BOLT_PIECES`, `BOLT_JAG`, `BOLT_WANDER`, `BOLT_WANDER_SCALE` | 14, 0.18, 0.6, 3 | how jagged a bolt is |
| `BOLT_CORE_PX`, `BOLT_EDGE_PX`, `BOLT_CORE`, `BOLT_EDGE` | 1.3, 5, 3, 0.9 | its core and coloured edge, in window pixels, and their brightness |
| `BOLT_FORKS`, `FORK_LENGTH`, `FORK_TURN` | 2, 0.38, 0.7 | its forks |
| `BOLT_LIGHT_REACH`, `BOLT_LIGHT` | 0.18, 0.25 | how far and how much it lights the skin round it |
| `FLASH_LIFT`, `FLASH_EVERYWHERE`, `FLASH_REACH` | 0.30, 0.35, 0.6 | how much a flash lifts the picture, and how it falls off from where it came from |

What happens over time is in `crossing/CrossingTimeline.java`, also each with a comment: the heartbeat (`BEAT_RATE` the
portal's, `BEAT_QUICKENS` 2, so three times at s = 1), the turning (`TURN_SLOWEST` the portal's, `TURN_FASTEST` 3.2 rad/s,
`TURN_CURVE` 1.5), the rush (`RUSH_FASTEST` 1.6, `RUSH_CURVE` 2), the bolts (`BOLT_STEP` 1/40 s, `BOLTS_FROM` 0.15,
`BOLTS_A_SECOND` 14, `BOLT_CURVE` 1.5, `FINALE_FROM` 0.875, `FINALE_BOLTS` 1.5, `ARRIVING_BOLTS` 0.35, `ARRIVAL_BURST` 3,
`BOLT_SHORTEST`/`BOLT_LONGEST` 0.07/0.18 s, `RESTRIKE` 1/60 s, `BETWEEN_WHIRLPOOLS` 0.3, `COLOUR_ODDS`), and the flashes
(`FLASH_GAP` 0.34, `FLASH_LENGTH` 0.22, `BEAT_FLASH` 0.45, `BEAT_FLASH_FROM` 0.2, `BOLT_FLASH` 0.5, `FINALE_FLASH` 0.7,
`ARRIVAL_FLASH` 1.0, `STRONGEST_FLASH` 2). `FLASH_GAP` and `FLASH_LENGTH` are the accessibility promise: do not shorten the
gap below a third of a second.

## Properties, read each frame

Set with the dev remote's `prop name value` (or `-D` at start). Not set, empty or not a number is as if not set.

| Property | Default | What it does |
|---|---|---|
| `aetheris.crossing` | not set | holds s at this number, 0 to 1, whatever the player is doing (0 shows nothing) |
| `aetheris.crossingArriving` | false | `true`: the held moment is shown as arriving |
| `aetheris.crossingBolts` | 1 | multiplies how many bolts come (0 to 10) |
| `aetheris.crossingFlash` | 1 | multiplies how strong the flashes are, not how often (0 to 10; a flash is held to twice the strongest designed) |
| `aetheris.crossingTurn` | 1 | multiplies how fast everything turns (0 to 10) |
| `aetheris.crossingPull` | 1 | multiplies how far the world falls inward and is twisted (0 to 10) |

The Distortion Effects option multiplies on top of the turn and pull multipliers, and Hide Lightning Flashes still takes
away every bolt and flash whatever the multipliers say. A held s still needs the setting, the look and the engine on. With
s held, time goes on (the tear turns, bolts come); pause the game (Esc) to freeze it.

The dev remote has a new instruction for clean stills: `gui off` hides the interface as F1 does (the hotbar, the crosshair,
the overlays; Aetheris's own overlay only shows when switched on), `gui on` shows it again. `shot name` then saves the
picture alone.

## Settings

`portalCrossing` in the client config, on by default; "Portal Crossing" on the video settings screen beside Fantasy
Colour, with its tooltip. Off, or the look at 0, or the engine off (F10): the game's own wobble, purple overlay and purple
loading screen, exactly as before, and the pass does not exist (nothing made, nothing read, nothing drawn).

## Verified, and not

Verified by unit tests (`crossing/CrossingStrengthTest`, `CrossingTimelineTest`, `CrossingOverridesTest`,
`CrossingPassTest`, `integration/PortalCrossingSettingsTest`: 40 tests; the whole suite after merging main, 932 tests,
14 skipped as before, none failing):

- the strength is the game's interpolation to the last bit; rising, held, backing out and arriving are told apart;
  across the dimension change with the fields as the game leaves them (frozen copies behind the loading screen, the
  copied "rising" numbers on the first frames after it), held still behind the screen and never rising on the way out; a
  creative player's arrival still takes its second; going back in after arriving is going in;
- on the fake device: with no crossing, the setting off, the look off, the engine off, a debug layer, no player, or the
  Confusion effect, nothing is made, imported (read) or drawn and the graphics state is not touched, and the game's hooks
  are not replaced; three draws a frame in one preserved state while there is a crossing; the copy and the tear's picture
  let go of when it ends, everything after 30 seconds of game time without one; everything let go of at once when switched
  off; the window's colour imported again only when its identifier changes;
- what the shader is told: the strength, the phase, the window's shape and height, the tear's picture's size, Distortion
  Effects in the pull and the breathing, Hide Lightning Flashes as no bolts and no flash, bolts and flashes at the full
  crossing, the properties (held s, arriving, pull, turn);
- the flash ration, as above; bolts by the clock and not the frame rate; the turning added up; the heartbeat starting in
  step with the portal's and quickening to three times; the arrival's flash and burst; a jump in the game's clock not taken
  for time passing;
- both programs compile for OpenGL (shaderc); the uniform block's layout is where the pass writes each member; the
  numbers the CPU and the shader share agree; `lib/rift.glsl` is unchanged to the byte (as of 4db9cc8) and the crossing
  defines none of its functions again;
- the setting's default, words and place on the screen; the mixins in the config, each `require = 0`, none required by
  the engine; the pass after motion blur and before frame generation.

Not verified:

- **Nothing has been seen in the game.** The stills were rendered from the shader outside it, with made-up timeline
  numbers and a screenshot as the world. How it looks moving, at the real speeds, is for the card.
- The hooks have not run: their targets and signatures are checked against the decompiled sources only. If the wobble
  hook did not apply, the game's wobble would be seen under the crossing; if the overlay's did not, its purple over it.
- The loading screen with its background left out: what the frame beneath looks like there (the new world, possibly
  empty, under an opaque tear) is reasoned, not seen; the hotbar shows over it.
- Frame generation's treatment of the crossing (above), DLSS, Vulkan presenting: reasoned from where the pass sits.
- The cost in the game (only the offline 4K timing above).
- Whether the tear's brightness sits well against the portal itself seen at the moment of stepping in (the crossing fits
  the rift's light to the screen at a fixed exposure without the look's grade; the portal in the world is fitted at the
  frame's exposure, which by day in the overworld is 0.62).

## Card check list

Stand anywhere with the engine on, the look on and Portal Crossing on (no portal needed). With the dev remote:

```
gui off
prop aetheris.crossing 0.1
wait 1
shot crossing-in-010
prop aetheris.crossing 0.3
wait 1
shot crossing-in-030
prop aetheris.crossing 0.5
wait 1
shot crossing-in-050
prop aetheris.crossing 0.7
wait 1
shot crossing-in-070
prop aetheris.crossing 0.9
wait 1
shot crossing-in-090
prop aetheris.crossing 1.0
wait 1
shot crossing-in-100
prop aetheris.crossingArriving true
prop aetheris.crossing 0.8
wait 1
shot crossing-out-080
prop aetheris.crossing 0.4
wait 1
shot crossing-out-040
prop aetheris.crossing 0.1
wait 1
shot crossing-out-010
prop aetheris.crossingArriving false
prop aetheris.crossing
gui on
```

(`prop aetheris.crossing` with no value sets it empty, which is "not set".) What to look for at each:

- [ ] **0.1 in**: only the corners touched: dark fingers, a faint burning in the rim; the world as it was, barely drawn in.
- [ ] **0.3 in**: the tear in from every edge, ragged; the world drawn a little inward, edges fringing; the first bolts.
- [ ] **0.5 in**: an opening of about half the screen, its rim burning red-orange in its cracks with violet outside; the
      depth (stars, violet stain) showing in a ring outside the rim; the skin turning, faster by the rim; whirlpools.
- [ ] **0.7 in**: the world small and twisting; bolts in several colours; flashes coming with bolts and heartbeats.
- [ ] **0.9 in**: the opening a small ragged hole; the heartbeat fast; flashes at their limit (about three a second).
- [ ] **1.0 in**: all tear; the depth through the worn middle rushing outward; no world.
- [ ] **0.8 arriving**: the opening burnt open from the middle, its rim brighter and the skin by it burning; the world
      thrown outward.
- [ ] **0.4 arriving**: mostly world, burning edges.
- [ ] **0.1 arriving**: only the corners, going.
- [ ] Then for real: through a portal and back, survival: four seconds in, the tear between the worlds instead of the
      purple loading screen, a second's arrival; no wobble, no purple at any moment.
- [ ] With the Confusion effect (`/effect give @s nausea 20`): the game's own wobble, nothing of the crossing.
- [ ] Hide Lightning Flashes on (Accessibility settings): no bolt, no flash, a gentle swell; the rest as before.
- [ ] Distortion Effects at 0: the tear closes without turning or pulling; the world in the opening unmoved.
- [ ] Portal Crossing off, Fantasy Colour off, F10: the game's own wobble, overlay and purple loading screen.
- [ ] With DLSS, the temporal upscaler, motion blur, automatic exposure and frame generation each on: nothing smeared,
      ghosted or flickering; through Vulkan and OpenGL presenting.
- [ ] The overlay's full report (F9) shows "Portal crossing: ..." with its GPU time while one is drawn.
