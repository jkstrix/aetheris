# Phase 3, step 4: entities and the hand relit, water ripples, and exposure that follows the light

Status: built and run on an RTX 5090 with the reference pack while the project owner was away, at the owner's instruction to continue without input. Judged only from developer captures (854×480); **nothing in this step has been seen by the project owner.**

## What exists

| Area | Where | Notes |
|---|---|---|
| Relighting what the game draws | `foreign/copy.frag`, `foreign/light.frag`, `TerrainRenderer.relightForeign` | Entities, block entities and anything a mod draws over the terrain are left to be drawn exactly as they are. Just before the blended terrain, their pixels are found by depth (nearer than the engine's terrain), copied aside, and rewritten: the game's lighting divided out as nearly as it can be estimated, the engine's put in (sun by the face's direction from depth, shadow maps, sky fill), and the same fitting to the screen. Two full-screen passes |
| The hand | `mixin.GameRendererMixin`, `TerrainRenderer.relightHand` | The same, run when the game has drawn the hand. Lit by the block and sky light where the player stands, and shadowed if that place is |
| Water ripples | `terrain/forward.frag`, `rippleNormal` | Four crossing wave trains tilt still water's surface direction, moving its highlight and sky reflection. Timed by the game's clock (`View.seconds`), not the wall clock, so a paused game or a frame-by-frame recording shows them where they should be (Dailies requirement D10). Flattened beyond 24 to 96 blocks |
| Exposure and sky fill | `TerrainRenderer.writeUniforms`, `lib/lighting.glsl` | Both now follow the strength of the sun or moon: exposure 0.35 under full sun to 0.65 with none; sky fill a half to all |
| Settings | `relightEntities`, `waterRipples` | Both on the video settings screen |
| Dev capture | `-PdevEntities` | Stands three armour stands before the player |

This is the "lane A" of the architecture (00, section 5.3) taken one step further: those pixels were to pass through unlit; here they are relit. It is not the planned "lane B" (the game's entity shaders writing into the G-buffer), which remains the way to give entities real materials and shadows of their own, and remains blocked on research item R-9.1 where Veil is present.

## The fault found by looking at night

The first night capture with the engine on was nearly black, where vanilla's was readable. The exposure chosen by eye for one sunny scene, and the halving of sky light, were both being applied to light levels the game had already made dark. Two overcorrections followed (night brighter and bluer than vanilla) before the values above. Moonlight is now 0.15 of the scale on which the sun is 3, and less blue.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None |
| Entities are relit | Capture with armour stands against vanilla | Their tops are brighter than their sides and they sit in the scene's exposure. They look darker and more contrasted than vanilla's |
| Shadows fall on water and glass | Afternoon capture | The pool lies in the wall's shadow and is dark there |
| Midnight, dusk, noon | Captures | All readable. Night is moody but clear; dusk is close to vanilla; noon as before |
| Cost | Stage timings | Relighting: 0.03 ms CPU, 0.012 to 0.014 ms GPU. Not measured at 3840×2160, where two full-screen passes cost more |

**Not verified:**

- **The hand.** The capture shows no fault, but a torch in sunlight looks much the same either way; whether the hand is right in shade, in caves and at night was not looked at.
- **Ripples in motion.** Captures are still frames, and in the one capture with the sun ahead the pool was in shadow.
- Living entities, block entities other than furnaces, particles; Create or any other mod's geometry; entities seen against the sky or through glass.
- Caves by day: exposure follows the sun, not what is on screen, so a cave at noon is exposed for sunlight and is darker than vanilla.
- Rain; the Nether and the End.

## Known gaps and stand-ins

- **The estimate of an entity's light comes from the terrain behind it.** A creature in a lit doorway seen against a dark room, or flying, is estimated wrongly.
- **Glowing parts are dimmed with the rest** (spider eyes, glowing signs), since they cannot be told from lit surface.
- **Entities and the hand cast no shadows.**
- **The outline around a block being looked at, and block-breaking cracks, are relit too.** Harmless so far as seen.
- **Exposure is a rule, not a measurement.** Proper automatic exposure (measuring the picture) is still to do.
- **Ripples are a tilt of the surface direction only**: no change of shape, no refraction, and the reflection is still the horizon's colour.

## After the project owner's first look

The owner looked at this step and found four things. Fixes were made the same session; only the gold fix and the general picture were re-checked in captures, and none of the fixes has yet had the owner's verdict.

| What the owner saw | Cause | Change |
|---|---|---|
| Short grass and other plants very dark | Plants are upright cards: most faces point away from a high sun, and they shadow themselves in the shadow map | Surfaces the game does not shade by direction are lit as if facing up, take the sun whichever way they face, and look up their shadow from a little way towards the sun (`gbuffer.frag`, `resolve.frag`, `shadowNudge`) |
| A face in daylight shade nearly black; "there should be enough light bouncing around" | Shade got half the sky's share of light and nothing for bounced sunlight, and the entity pass split lit from unlit hard | `SKY_FILL_DAY` is 1.5 (it stands for sky and bounce together; sunlit to shaded about three to one), day exposure 0.30, and entities keep some sun on sides turned from it |
| Gold "way off", then "should be shiny and reflective" (with a path-traced reference) | Metals were lit with a reference reflectance colour that washed out; nothing is reflected | Metals keep their texture's colour, and smooth and metal surfaces mirror a stand-in for the surroundings: sky overhead (the game's sky colour, new in the frame uniforms, 544 bytes), horizon, ground (`surroundings` in `lib/lighting.glsl`) |
| Animals and the player cast no shadows | Known gap | Not done. The owner chose true-shape shadows over bounding-box shadows; see the phase plan |

The stand-in reflection is not what the owner's reference shows: that has real reflections of nearby blocks and grass. Screen-space reflections are the next piece of this.

## Levels measured against vanilla

The owner then found daylight "starts too bright" and shadows too harsh, and asked for the levels to be checked against vanilla. Until then every brightness in the lighting had been chosen by eye.

Method (`tools/levels.ps1`): the dev capture takes the engine's picture and vanilla's from the same spot; the script compares the brightness (0 to 255) of the lower two thirds of each, leaving out the sky, as a mean and as the 10th, 50th and 90th percentiles. Figures below are the engine's as a ratio of vanilla's. The owner's guidance on reading them: the engine should have more dark than vanilla, because relief and cast shadows are real in it, so the aim is the same overall level, not the same picture.

| Showcase view | Mean | Darkest tenth | Middle | Brightest tenth |
|---|---|---|---|---|
| Before, just after sunrise (time 500) | 1.23 | 0.88 | 1.35 | 1.24 |
| Before, morning (3500) | 1.22 | 0.77 | 1.38 | 1.19 |
| Before, noon (6000) | 1.09 | 0.62 | 1.19 | 1.15 |
| Before, afternoon (9000) | 0.97 | 0.53 | 1.00 | 1.08 |
| After, just after sunrise | 1.13 | 1.17 | 1.22 | 1.04 |
| After, noon | 1.08 | 0.95 | 1.16 | 1.04 |
| After, afternoon (measured one change earlier) | 0.98 | 0.85 | 1.00 | 1.01 |
| After, midnight (18000) | 1.13 | 1.08 | 1.18 | 1.14 |

Over open terrain in the morning, one change before the last: mean 1.08, darkest tenth 1.26, middle 1.16, brightest tenth 1.00.

What was wrong, in the order found:

1. **The film-like tone curve** deepens darks and lifts mid-tones. It is replaced by one that leaves dim values alone and eases bright ones to white (`toScreen`).
2. **Sun and fill were too far apart.** The sun's full strength is 1.6 (it was 3, then 2.2), the fill by day 0.8, exposure by day 0.72 and by night 1.
3. **Exposure followed the sun's strength**, which lags the game's own daylight at dawn. It follows the game's sky brightness now (`View.daylight`).
4. **Moonlight was several times the game's whole night light.** It is 0.03.
5. **The sun came up to strength too fast**: full at 37 degrees above the horizon now, eased.
6. Light from all round now depends on which way a face points, about as vanilla's face shading does. Measured, this changed little; an explanation given for the night figures before measuring (that its absence was the cause) was wrong, and the moon was the cause.

**Not verified:** these are two views in one place. The afternoon and terrain rows were not re-measured after the last change. Nothing here has had the owner's verdict.

## Second round against vanilla: terrain "really harsh"

The owner compared a terraced hillside with vanilla's and found the engine's harsh, and said the aim for now is "a good starting point before we start on the cinematic effects": a picture at vanilla's levels, to build on.

Cause: faces not turned to the sun got too little light. Sideways faces had been cut to half the light from all round in the previous round, so every step of a terraced slope showed as a bright top over a dark side.

Changes: sideways faces get 0.78 of the light from all round and downward ones 0.55; the fill by day is 1.0; the sun's full strength 1.3; exposure by day 0.62.

| View | Mean | Darkest tenth | Middle | Brightest tenth |
|---|---|---|---|---|
| Showcase, noon | 0.98 | 0.96 | 0.99 | 0.98 |
| Showcase, midnight | 0.99 | 0.98 | 1.00 | 0.99 |
| Open terrain, noon | 0.98 | 0.98 | 0.99 | 1.00 |

A terrain measurement just after sunrise came out at 0.80, but the two pictures it compared were not of the same view (the camera had moved between them), so it says nothing; by eye the hill in the two is close. Sunrise over terrain is therefore **not measured**. Not yet seen by the owner.
