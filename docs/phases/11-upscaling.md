# Upscaling groundwork: jitter, motion vectors, render size

Date: 2026-11-30. Stages U1 to U4 of `docs/architecture/13-upscaling-and-frame-generation.md` (items RT16 and E6 in
`docs/open-items.md`). Built and unit-tested on branch `u-upscaling`; **nothing here has been run in the game**. Every
setting is off by default, and with all of them off the frame is the frame of `main`.

## U1. Jitter

### Where the game makes the projection

`GameRenderer.renderLevel` (1.21.1, decompiled) makes the world's projection in one local, `matrix4f`:

1. `getProjectionMatrix(fov)`: the perspective, with the window's aspect, 0.05 to `getDepthFar()` (which Aetheris already
   moves out for far terrain);
2. `bobHurt` and, with the option on, `bobView` are applied to a fresh `PoseStack`, and that pose is multiplied into the
   projection (`matrix4f.mul(posestack.last().pose())`): in 1.21.1 view bobbing is part of the projection, not of the
   view;
3. the nausea and portal warp, when there is any, is rotated and scaled into it;
4. `resetProjectionMatrix(matrix4f)` makes it the frame's projection (`RenderSystem.setProjectionMatrix`), and the same
   object is handed to `LevelRenderer.renderLevel` and to the `AFTER_LEVEL` stage event.

Three other projections are made separately and are not this object: the game's own culling frustum
(`prepareCullFrustum`, from a fresh `getProjectionMatrix` with the wider of the two fields of view), the hand
(`renderItemInHand` calls `getProjectionMatrix` again and `resetProjectionMatrix` with it), and the interface (its own
flat projection, set in `GameRenderer.render`).

### What was built

- `upscale.Jitter`: the Halton (2, 3) sequence, shifts from -0.5 to 0.5 of a pixel, 8 phases at the native size and
  8 × (output ÷ render)² when upscaling, rounded up (the number DLSS's programming guide asks for, as the plan cites
  it; the guide itself was not read for this work).
- `GameRendererMixin.aetheris$jitter`: an `@Inject` at the call of `resetProjectionMatrix` inside `renderLevel`, which
  takes the local projection (MixinExtras `@Local`) and shifts it in place, so the very object the game goes on to use
  carries the shift. The shift is a translation in clip space put in front of the whole projection
  (`Matrix4f.translateLocal(x, y, 0)`): every point moves by the same fraction of a pixel whatever its depth, depth is
  untouched, and bobbing and the warp stay folded in as the game made them. Nothing is redirected or overwritten; the
  call proceeds with the same argument. No other installed mod targets that call (Veil, Flywheel, Sable, Create,
  Aeronautics, Simulated were searched); Veil's `GameRenderer` mixins are at `renderLevel` HEAD, at the
  `RenderSystem.clear` before the hand (a redirect), after `renderItemInHand`, and on `bobView`'s translate.
- The hand, the interface and the game's own culling are not shifted, because each is drawn or culled with a
  projection made afresh (above).
- `AetherisClient.jitterProjection` applies the shift only while the engine draws, a world is loaded and the setting is
  on; otherwise it leaves the projection exactly as it is and starts the sequence again. It keeps the shifted matrix,
  and a projection later handed to the engine counts as shifted only if it equals that one: a world drawn again from
  another view inside the frame (Veil's perspective renderer) is not taken to carry a shift it does not have.
- `TerrainRenderer.View` carries the shift (`jitterX`, `jitterY` in clip space for each unit of w, the phase and the
  number of phases); its old constructor remains and means "no shift". `TerrainRenderer.steady(view)` takes the shift
  out again (the same translation the other way); with no shift it returns the view's own matrix object, so nothing
  is recomputed and every number is as before.
- The uniform block (`lib/terrain_frame.glsl`) gains `uJitter` (xy the shift, z the phase, w the number of phases),
  16 bytes at the end: 3184 bytes. `SKY_TERMS_AT` and `LOOK_AT` are now written as numbers, no longer counted back
  from the block's end.
- Setting `jitter` (off), shown as "Jitter" under ray tracing and upscaling on the video screen, with its tooltip.
- The dev report (`DevScreenshots.report`) has a line `upscaling: render WxH, output WxH; jitter phase p of n
  (x, y px)` or `jitter off`.

### Which matrix each consumer gets, and why

The rule: whatever draws into the frame, or finds a surface again from the depth it was drawn at, uses the view as
drawn, shift and all, because that is how the depth was made; whatever must hold still while the shift moves, or
measures against another frame, uses the view without the shift.

| Consumer | Matrix | Why |
|---|---|---|
| The game's and every other mod's world drawing (`RenderSystem` projection, `renderLevel`'s argument, `AFTER_LEVEL`) | shifted | One shift for everyone, or the engine's terrain and the rest would be drawn half a pixel apart |
| Engine terrain, water, glass, far terrain (vertex shaders: `uViewProjection`) | shifted | Drawn into the game's depth buffer beside the game's own drawing |
| The engine's sky (`AetherisClient.sky` gets `renderSky`'s projection) | shifted | Drawn into the frame |
| Positions found again from depth: lighting (`terrain/resolve.frag`), the relight of others' pixels (`foreign/light.frag`), light in the air, sky and clouds, `distanceAhead`, water's look through itself | shifted (`uInverseViewProjection`) | The depth at a pixel was written by the shifted projection at that pixel's centre; its inverse gives exactly the surface that pixel shows. The unshifted inverse would put the point up to half a pixel to the side of the surface |
| Ray starts (`trace/depth.comp`, `trace/mirror.comp`) | shifted | As above. The plan listed ray starts among the unshifted; done that way, a start would be off the surface by up to half a pixel's width at that distance, in front of or behind it at every edge, which is self-shadowing speckle. The start is the surface the pixel shows, which is what a ray should leave from |
| Hi-Z occlusion test (`cull/sections.comp`, `hidden`) | shifted | Tests boxes against the depth pyramid built from this frame's (shifted) depth: the two must agree |
| Culling by the view's bounds: `uFrustum` (GPU), blended sections (CPU), far terrain (CPU) | unshifted | Holds still as the shift moves, as the game's own culling does; a section can only be missed if all of it lies in a sliver half a pixel wide at the screen's edge, and sections are tested with two blocks to spare |
| `uPreviousViewProjection`: screen reflections' look into last frame's picture, the traced sun's and bounced light's steadying over time | unshifted | Finds where a point was, not where that frame's shift put it; the kept pictures carry last frame's shift, which is at most half a pixel and is what the upscaler is for |
| Shadow maps, light sources' shadow pictures, the entity shadow map | neither | Made from the sun's direction or the light's place and the camera's position, never from the view's projection |
| Motion vectors (U2) | unshifted, both frames | DLSS and the engine's upscaler want motion without the shift |
| The hand, the interface | not shifted | Their projections are made afresh by the game (above) |

### Risks of U1 (research item R-11.2)

Shifting the projection changes a value every other mod reads, which is the risk R-11.2 names. What was done about it:
the change is a translation in clip space and nothing else (no change of aspect, depth, planes or bobbing), made once
in the one place the game makes the projection, and only while the setting is on; the setting is off by default.
What could still break: a mod that keeps last frame's projection and compares it with this frame's to decide whether to
redo work (it would redo it every frame), or one that draws a screen-aligned thing from its own unshifted projection
into the shifted world (it would sit half a pixel off). None was found in the sources read, but nothing was run.

## U2. Motion vectors

### What was built

- `upscale/motion.frag`: one full-screen pass at the frame's size, once the world is drawn (at the return of
  `LevelRenderer.renderLevel`, `Engine.endLevel` → `TerrainRenderer.levelDrawn`), before the game clears depth for the
  hand. For each pixel: the point it shows, from the frame's depth with the view as drawn (`uInverseViewProjection`,
  jitter and all, since that wrote the depth); that point moved to last frame's camera (`uMotionFrame.xyz`) and put
  through last frame's view without its jitter (`uMotionPrevious`); and where the point is this frame without its
  jitter (the pixel's middle less `uJitter.xy / 2`). The image (`RGBA16F`, frame size) holds:
  - red, green: last frame's place less this frame's, as a share of the frame's width and height (the convention DLSS
    takes with a scale; neither place has its frame's jitter in it);
  - blue, the mask: 1 where the engine drew the surface itself (the frame's depth equals the engine's terrain depth,
    the test `foreign/light.frag` already makes) or nothing at all was drawn (sky); 0 for what the game and other mods
    drew (creatures, block entities, Flywheel, Sable's sub-levels, particles), which get the camera's motion only, and
    also for the engine's own water and glass, which are not in the G-buffer (water's surface moves of itself, so
    trusting its history less is apt; glass loses a little);
  - alpha: 1 where the surface was on the screen last frame and there was a last frame, else 0 (and no motion).
- `TerrainRenderer` keeps, from the first solid pass after each game frame starts (`frameStarted`, called from
  `Engine.beginFrame`), the main view without its jitter and the camera's place, which become next frame's
  `uMotionPrevious` and the base of `uMotionFrame`. Only the first solid pass of a frame counts, so a world drawn again
  from another view later in the frame (Veil's perspective renderer) does not take its place. A frame in which the world
  was not drawn breaks the chain (`uMotionFrame.w` 0 next frame). The motion vectors are made once a frame for that view.
  Motion vectors are not tied to the picture kept for reflections, whose view is kept only while reflections are on.
- The uniform block gains `uMotionPrevious` and `uMotionFrame`: 3264 bytes.
- Setting `motionVectors` (off), "Motion Vectors" on the video screen. The texture exists only while they are wanted
  and is let go of when they are not; with them off there is no pass and no texture.
- Debug view: the last debug layer (F8 steps to it), "motion vectors", draws them in place of the world after it is
  drawn (the hand and the interface come over it as usual): grey for no motion, red up or down with motion across,
  green with motion up (16 pixels of motion is half the range), darker where the game or another mod drew, magenta where
  the surface was not on the screen last frame. While it is shown the vectors are made whatever the setting says. To
  the shaders no G-buffer layer is shown, so the finished picture, its relight, clouds and bloom are drawn as usual
  under it (`TerrainRenderer.layerShown`).
- The pass is timed as the terrain stage "motion"; the dev report's upscaling line says whether motion vectors were made
  and their GPU time.
- `TerrainRenderer.motionVectors()` hands the image to whatever will read it (U4, or DLSS in N2), null in a frame
  without them.

### What is not in it

- The hand: it is drawn after the world, at output size and without jitter (plan, section 2), so it needs no motion.
- True motion of anything that moves by itself. The engine draws no moving structures yet (E5); the mask and the free
  room in the format are where they would go.

## Not verified, plainly

Nothing in this note has been seen running. In particular for U1: that the world shimmers by under a pixel and nothing
else moves; that Create, Sable's sub-levels, Aeronautics, Veil's lights and Flight Goggles Compat are drawn with the
same shift as the terrain; that the hand and the interface are steady; that `@Local` finds the projection in the game
as it does in the dev build's compile.

For U2: that the debug view shows grey standing still, the same colour along a row when turning, more near than far
when walking; that the mask is dark on creatures and Create's parts; that the two new shaders compile on the card (they
were put through the preprocessor by `ShaderFilesTest`, not through a GLSL compiler); and the pass's GPU time.
