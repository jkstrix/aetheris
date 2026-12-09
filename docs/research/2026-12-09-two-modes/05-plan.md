# 5. The plan

Part of the [two modes research](README.md), 2026-12-09. A plan only: nothing here is built, and nothing should be
until the owner says so. The decisions marked D1 to D6 are the owner's; each has a recommendation.

## 5.1 What the two modes are

| | Aetheris - Vulkan | Aetheris - OpenGL |
|---|---|---|
| What it is | Today's engine, whole: OpenGL 4.6 draws the frame, Vulkan beside it traces rays and runs DLSS and frame generation | The same frame with no Vulkan device at all |
| Runs on | Windows, a card with hardware ray tracing for the rays, an NVIDIA RTX for DLSS | Windows and Linux on OpenGL 4.6; **macOS on OpenGL 4.1** |
| Shadows | Traced, soft, from everything | Drawn shadow maps |
| Lamps | All 63 shadowed, coloured through glass | All 63 lit and coloured; the nearest 4 to 8 shadowed |
| Bounced light, light through stained glass, true mob shadows | Yes | No, unless rebuilt without rays (stage 5) |
| Reflections | Traced, with what is off screen | Screen-space |
| Upscaling | DLSS, Ray Reconstruction, frame generation, or the engine's own | The engine's own temporal upscaler |
| PBR, emissives, bloom, water, sky, clouds, the Nether, the End, far terrain, motion blur, exposure, the look | Yes | Yes, the same |

The OpenGL mode has two devices beneath it, which the player never sees: today's 4.6 device where the card has it, and
a new 4.1 device on a Mac.

## 5.2 The rules the plan keeps

From the owner's standing instructions:

- **The Vulkan mode's picture does not change.** Every approved look stays as approved. Nothing in this plan touches
  the traced path.
- **The 4.1 path must draw what the 4.6 path draws with rays off**, texel for texel where it can. Its substitutions
  (a fragment pass for a compute step, a uniform for a storage block) are changes for compatibility, of the kind that
  must change nothing seen. Where one cannot be exact (2.8's `dFdxFine`, culling that draws a few more sections), it
  is named and looked at.
- **Anything rebuilt without rays is a new look** and goes to the owner's eye before it is on by default (stage 5).
- **Vanilla stays one switch away** in both modes.
- **No Sodium, no Iris, no shaderpacks.** Unchanged.
- Work goes in batches, tested once a batch at 12 chunks, and each large step ends with the game launched for the
  owner's verdict.

## 5.3 The stages

Sizes are against each other: S is days of work, M a week or two, L several weeks. They are estimates from reading
code, with nothing yet measured.

### Stage 0. Look at what is already there (S, no code)

Ray tracing off is the OpenGL mode's picture on Windows today. Before anything is built, the owner looks at it, in
the six places the checks use, beside the traced picture. This has not been done since the newer looks were approved
([01](01-features.md), 1.9). It settles what stage 5 is for, and costs an afternoon.

Outcome: a list, in the owner's words, of what the ray-free picture lacks that matters.

### Stage 1. The mode, on Windows (S to M)

Makes "Aetheris - OpenGL" a thing a player can choose. No new renderer.

1. A `backend` field on `EngineSettings` and in the config; Rendering mode on the settings screen becomes a choice of
   three (Vulkan, OpenGL, Vanilla).
2. One predicate, "may this mode use Vulkan", asked at the four places in [03](03-vulkan-side-and-platform.md), 3.7.
   In OpenGL mode the probe and the cross-API check do not run at all.
3. The settings screen in OpenGL mode hides (not greys) the Ray Tracing section, the traced choice of Reflections, the
   Ray traced preset, DLSS, Frame Generation, Ray Reconstruction and Mob Shadows; Lamp Shadows becomes a first-class
   row. Whether a row can be hidden today was not read (`Setting.java`).
4. The card's name and memory come from OpenGL when there is no Vulkan, so the first-launch suggestion stops
   answering Vanilla.
5. The shaders that serve only the rays, and `dlss_pack.frag`, are made when first wanted and not at start.
6. The reason the engine cannot run is shown on the settings screen, not only in the log.

Tests: the settings model's (which rows show in which mode); a whole frame on `FakeDevice` in OpenGL mode that proves
no Vulkan class is touched. One test session, then the owner's look: OpenGL mode must be exactly ray tracing off.

Outcome: two modes on Windows. Linux gets the OpenGL mode for nothing (D6).

### Stage 2. The ground for 4.1 (M, no Mac needed)

Everything that can be proven on Windows before a Mac is touched.

1. Requirements per device; the two self-checks that use compute and persistent mapping get 4.1 forms.
2. A "like 4.1" profile of `FakeDevice`: no compute, no persistent mapping, no storage blocks, no GPU-counted draws.
   Any engine path that calls one fails the test. This is the net that catches every missed dependency.
3. The preprocessor makes a 4.10 variant: version line, a `GL41` define, bindings stripped into a table.
4. A trial of compiling the 4.10 variants in tests (shaderc may not do it; find what does), and the 12 copies of the
   compile options gathered into one.
5. A written sampler budget for `resolve.frag`, `forward.frag` and `foreign/light.frag`, held by `TextureUnitsTest`:
   16 to a stage, the rays' samplers compiled out.
6. `gfx.gl41` added to the layering tests.

Outcome: a list, made by tests and not by reading, of every place the engine still needs something a Mac has not got.

### Stage 3. The 4.1 device and the first picture (L)

The owner's three priorities arrive here.

1. `gfx.gl41`: the device, bind-to-edit, with the driver asked before each bind outside a scope.
2. Uploads without persistent mapping.
3. Solid terrain drawn from lists the CPU writes, an origin per draw; culling on the CPU (frustum, rings, facing),
   with no occlusion culling at first.
4. The G-buffer, the resolve, **PBR** (the atlases, relief and its shadow).
5. **Lamps**: the 63 chosen, far lamps, held, item, creature and glow-texture lights, Veil's lights through the
   bridge. All coloured. No lamp shadows yet.
6. **Emissives**: glowing textures and their light, glowing items and armour, bloom.
7. Sky, the look, and the relight of entities and the hand.

A dev switch runs this path on Windows on the owner's card, so the owner can look at it there: `-Pdev` property,
OpenGL mode forced onto the 4.1 device. The picture must match stage 1's OpenGL mode, less what is not yet ported.
Then the first run on a Mac (D3).

Outcome: a lit, textured, glowing world on a Mac, without shadows or water's finer parts.

### Stage 4. The rest, by rote (several M)

In batches, each ending in the same comparison against the 4.6 path:

| Batch | What |
|---|---|
| A | The sun's shadow maps, far terrain's shadow map, the lamps' shadow pictures (the CPU culling's other passes) |
| B | Blended terrain, water's surface, the ripple and foam simulations as fragment passes, living water |
| C | Far terrain (its mesh from a buffer texture or instanced quads), far lamps on it |
| D | Clouds, light in the air, the Nether (heat as a fragment pass), the End |
| E | Moving structures, signs' text, the Flywheel backend at GLSL 4.10 |
| F | Exposure, motion blur, the temporal upscaler, the portal crossing, the 11 places that read their own target |

Outcome: every feature marked "Same" or "Fallback" in [01](01-features.md) running on a Mac.

### Stage 5. What the rays did, rebuilt without them (each S to L, each the owner's call)

New looks, for the OpenGL mode. Each is a setting, each is looked at by the owner, none is on by default until
approved. In the order this research would try them:

| What | How, without rays | Size | Note |
|---|---|---|---|
| **Light coloured by stained glass** | Draw the blended quads into a second, coloured layer of the sun's shadow maps; the light takes the colour where it passes through. The same for the lamps' shadow pictures | M | Best value: it is the missing part of "coloured lights", and a well-known technique |
| Shadows of chests, signs, beds, Create's parts | Draw them into the shadow maps. Recorded as not done for Flywheel (`docs/phases/13-create-and-sub-levels.md:161`) | M | |
| Shadows of mobs and players | The drawn entity shadow map was taken out because it broke under Veil (`AetherisClient.java:381-387`). Find why first; or a soft shape shadow from each entity's box | M | The reason it was removed must be read before this is sized |
| More lamps shadowed | Raise the 8; or share shadow pictures among lamps that stand still | S to M | Costs draw calls, which a Mac is short of |
| **Bounced light** | No ray-free form exists. Two candidates: gather it from last frame's picture in screen space (cheap, fails off screen), or a coarse light volume kept on the CPU and laid on a 2D texture as the Nether's heat is | L | The largest gap in the picture, and the hardest to make look as the rays do. Try the screen-space form first |
| Glass and ice mirrors | The screen search is known to be weak. A simple sky-and-fog answer where the search fails may look better than the wrong pieces | S | |

Nothing here is promised to look like the traced picture. The aim is the nearest picture a Mac can draw.

### Stage 6. A Mac's speed, and release (M)

1. Measure on a Mac. The suspect is the number of draw calls ([02](02-opengl-4.1-census.md), 2.6).
2. If it is that: sections grouped under a shared origin so many are drawn in one call; harder culling; shadow passes
   drawn less often.
3. Quality presets and card suggestions for Apple's chips.
4. The release build made able to leave the DLSS bridge out, so a build is not tied to Windows; or the one Windows
   build shipped to all, which already works.
5. The mod's page says what each mode needs.

## 5.4 The order, and what can run side by side

```
Stage 0 (look)  ──►  Stage 1 (the mode, Windows)  ──►  release: two modes on Windows
                          │
                          └─►  Stage 2 (ground)  ──►  Stage 3 (4.1, first picture)  ──►  Stage 4 (the rest)  ──►  Stage 6
                                                                                  
Stage 5 (rebuilt without rays) needs only stage 1. It can start beside stage 2 and helps Windows players at once.
```

Stage 1 is worth doing alone, even if the Mac work never follows. Stage 5 is worth doing alone too: every Windows
player without ray tracing gains from it.

## 5.5 The risks

| Risk | How bad | What is done about it |
|---|---|---|
| **Draw calls on a Mac.** Thousands of sections, two calls each, up to five passes, through a layer over Metal | Could make the mode too slow to be worth having | Measure early (the end of stage 3, before the rest is ported). Stage 6's remedies |
| **Apple's OpenGL is deprecated** (since 2018) and could be removed in a later macOS | Would end the mode on new Macs | Nothing to be done from here. Minecraft 1.21.1 itself needs it, so the game would go first |
| **Apple's shader compiler is strict** where NVIDIA's is lenient | Shaders that pass on Windows fail on a Mac | Stage 2's 4.10 compile in tests; a Mac early |
| **Sixteen samplers** | `resolve.frag` and `forward.frag` do not link | Stage 2's budget, before any porting |
| **Two paths that drift** (4.6 and 4.1) | A feature added to one is wrong or missing in the other | The "like 4.1" `FakeDevice` runs every frame test on both; each new feature is built on both or marked |
| **No Mac in the tests** | Faults found late | D3. A run on a Mac ends every batch of stage 4 |
| **Uploads without persistent mapping hitch differently** | Stutter as terrain streams | Measure; the unsynchronised map is the second way |
| **Other mods on a Mac** (Flywheel, Veil, Sable, Create) | Faults that are not Aetheris's | Test with and without them; one public report of trouble with Veil and Sable on an M1 |
| **A Mac's water today** | With the mod installed and the engine refused, vanilla water is plain grey | Fix at stage 1: the plain textures apply only while the engine draws, or the reason is shown |

## 5.6 The decisions

**D1. The names.** "Aetheris - Vulkan" names the smaller part of what that mode is ([03](03-vulkan-side-and-platform.md), 3.8).
*Recommendation*: keep the owner's two names if the Vulkan choice is offered only on a machine whose card can make
the Vulkan device, so that choosing it always gives something. On any other machine, show OpenGL and Vanilla only.

**D2. Which device the OpenGL mode uses on Windows.** The 4.6 device (GPU culling, faster) or the 4.1 device (what a
Mac runs).
*Recommendation*: the 4.6 device where the card has it, and the 4.1 device on a Mac and by a dev switch. The cost is
two ray-free paths to keep the same, which the tests of stage 2 are for. One path everywhere would be simpler and
slower on every Windows machine.

**D3. A Mac to test on.** From the end of stage 3, the work cannot go on without one. An Apple silicon Mac is the one
that matters (every Mac sold since 2020).
*Recommendation*: settle this before stage 3 starts. A rented Mac in the cloud would do for compiling and for stills;
judging the look and the frame rate wants a real one.

**D4. What is rebuilt without rays, and for whom.** Stage 5's list. And: do the rebuilt features also apply in Vulkan
mode with ray tracing switched off? Today "rays off" is a fixed, approved picture.
*Recommendation*: start with light through stained glass. Keep each rebuilt feature a setting of its own, on in
OpenGL mode once approved, and leave Vulkan mode with rays off exactly as it is.

**D5. A Mac's target.** 3840 by 2160 at 200 fps is the budget for the owner's card and cannot be a Mac's.
*Recommendation*: decide after the first measurement at stage 3. A fair first aim is the game's own frame rate at the
same render distance, at a render scale the upscaler makes good.

**D6. Linux.** Stage 1 gives Linux the OpenGL mode with no further work, untested.
*Recommendation*: let it be, and say "untested" on the mod's page until someone runs it.

## 5.7 What this plan does not cover

- Moving the drawing itself to Vulkan. Not possible in Minecraft 1.21.1, where the game and every other mod in the
  frame are OpenGL.
- Ray tracing on a Mac. MoltenVK has none, and a Mac's OpenGL cannot share memory with it
  ([03](03-vulkan-side-and-platform.md), 3.5).
- A port to a later version of the game, where the game has a Vulkan renderer of its own. That would change the whole
  question, for both modes.
- OpenGL below 4.1.
