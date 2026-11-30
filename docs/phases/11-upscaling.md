# Upscaling groundwork: jitter, motion vectors, render size

Date: 2026-11-30. Stages U1 to U4 of `docs/architecture/13-upscaling-and-frame-generation.md` (items RT16 and E6 in
`docs/open-items.md`), built and unit-tested on branch `u-upscaling` in two rounds: **U1 (jitter) and U2 (motion
vectors)** first; U3 then stopped at its research (R-U.1). In the second round, at the owner's word, **U3 (render size
apart from the window's)** was built the "smaller targets" way with Veil's own resizing path driven by the mod, the
jitter's phase count was corrected from NVIDIA's guide, and **U4 (the engine's own temporal upscaler)** was built,
working at a render scale of 100 (temporal anti-aliasing) and below. Nothing here has been run in the game. Every
setting is off by default (render scale 100), and with them so the frame is the frame of `main`.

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

- `upscale.Jitter`: the Halton (2, 3) sequence, shifts from -0.5 to 0.5 of a pixel, 8 × (output ÷ render)² phases
  rounded up and never fewer than 16 (first built with 8 at the native size from the plan's unread citation; corrected
  after reading the guide, see "What NVIDIA's guide says" below).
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

## U3. Render size apart from output size

U3 began, as the plan asks, with research written down before any code: how the game sizes its main target, what each
installed mod does with that size, and which of the plan's two ways is sound. Read from the decompiled sources of
Minecraft 1.21.1 with NeoForge, Veil 4.3.2 (as shipped in Sable 2.0.6), Flywheel, Sable, Aeronautics, Simulated and
Create. The first round of it (this section down to "Decision") found **neither way sound as it stood**, and the work
stopped there. The owner then asked for the first option it named, made by the mod and not by a change to Veil: that
second round, Veil's own resizing path, and what was built on it follow under "R-U.1 continued".

### How the game sizes and uses its main target

- `Minecraft.mainRenderTarget` is a `private final` field (`Minecraft.java:309`). It is resized only in
  `resizeDisplay` (`:1331`), to the window's size, followed by `gameRenderer.resize` (`:1333`), which resizes the post
  chains and `LevelRenderer`'s targets. It is presented with `mainRenderTarget.blitToScreen(window width, height)`
  (`:1210`), through the field, not the getter.
- `RenderTarget.bindWrite(true)` sets the viewport to `viewWidth` by `viewHeight` (`RenderTarget.java:198`);
  `clear()` calls `bindWrite(true)` (`:250-252`); `RenderStateShard`'s output targets bind with `bindWrite(false)`,
  which leaves the viewport as it was. `LevelRenderer.renderLevel` clears the outline, item-entity and weather targets
  (each `bindWrite(true)` at its own size) and then binds main with `bindWrite(false)`.
- Vanilla's `PostChain`s (entity outlines, the transparency chain, `GameRenderer`'s post effect) keep the main target
  object they were made with and size their own targets from its `viewWidth` when made; `PostPass` sets the viewport
  from its output target and clears it.
- `GameRenderer.renderLevel` sets the viewport to the window's size before the world, and the world's projection has
  the window's aspect.

### What each mod does with it

**Veil** (the one that decides it):

- Its *dynamic buffers* (albedo, normal and the rest that its lights read) are textures sized from the window when
  Veil starts (`VeilRenderer.java:62`) and resized only in `GameRenderer.resize` (its `PipelineGameRendererMixin`,
  TAIL). While any is active, every render type that draws into the main target carries `DynamicBufferShard`, which
  binds a framebuffer `DynamicBufferManager.setupRenderState` made **once per name, wrapping the main target's colour
  and depth texture identifiers as they were when it was made**, sized `renderTarget.width` by `height`, and binds it
  with `bind(true)`, which sets the viewport to that size (`DynamicBufferManager.java:221-253`, `DynamicBufferShard`,
  `AdvancedFboImpl.java:85-90`). The cache is dropped only on a resize or when the set of active buffers changes.
  They are active whenever Veil has a light to draw (`LightRenderer`), and in the owner's pack they are held on by
  Flight Goggles Compat while any of its lamps is lit, and by Aetheris itself (`aetheris:veil_lights`, phase 10).
- Its light pass draws light volumes into its own `veil:light` framebuffer (screen-sized from the window) and finds each
  pixel's place on the screen as `gl_FragCoord.xy / ScreenSize` (`light/point.fsh:21`, `area.fsh:49`), where
  `ScreenSize` is the window's size (vanilla `ShaderInstance.setDefaultUniforms`).
- Its own way of drawing the world at another size, `VeilLevelPerspectiveRenderer`, is exactly the plan's "smaller
  targets": it overwrites the main target's framebuffer, size and view size with a framebuffer of its own
  (`veil$setWrapper`), sets the window's width and height to that size (`:104-105`), draws the level, and puts both
  back. It works for Veil because `DynamicBufferShard` does nothing while a perspective is being drawn
  (`!VeilLevelPerspectiveRenderer.isRenderingPerspective()`): Veil switches its own buffers off for it.

**Flywheel**: the depth pyramid for its culling is sized from the main target's width and height every frame
(`DepthPyramid.java:25-28`) and reads the main depth across the whole texture (`downsample_first.glsl:11`,
`uv = (texel + 0.5) / size`); its order-independent transparency is sized from the main target each frame and reads
pixels by `gl_FragCoord`. No mixin into any resize or into `RenderTarget`.

**Sable**: its water occlusion buffers are sized from the main target every frame, drawn with `bind(true)` (their whole
size as the viewport) (`WaterOcclusionRenderer.java:68-75, 86, 101`), and read in the translucent shader at
`gl_FragCoord.xy / ScreenSize` with `ScreenSize` the window's size (`:125-128`).

**Aeronautics**: the balloon overlay is a framebuffer sized from the window, compared every frame
(`ClientBalloonEffectRenderer.java:48-50`), drawn with `bind(false)` (the viewport as it was), then put over the frame
by a Veil post pipeline that samples it, the main colour and the main depth at the same 0-to-1 place; levitite reads
main depth at `gl_FragCoord.xy / ScreenSize`.

**Simulated**: fixed-size framebuffers (1024 square) and sub-level drawing through Veil's dynamic framebuffer with
`bind(true)`. **Create**: reads the window's size only in screens; nothing that touches the frame.

### The two ways, measured against that

**Smaller targets** (the main target is render size during the world, output size for the hand and interface). Done as
Veil does it, by overwriting the main target's fields for the world and putting them back after: every mod that asks
the main target for its size each frame (Flywheel, Sable's buffers, Veil's wrapper of `minecraft:main`) would see a
smaller, consistent frame, and faking the window's size as Veil does would mend `ScreenSize`. What it cannot mend
is Veil's dynamic-buffer framebuffer: made once and kept, wrapping the main target's textures as they were when made,
sized at output size, and bound with its own viewport for every entity, block entity and particle drawn while Veil's
buffers are on (which in the owner's pack is whenever a lamp is lit). Either the world's creatures would be drawn into
the output-size textures at output size while the terrain is in the render-size ones, or, if the cache were made during
the world pass, the hand and the interface's items would be drawn into the render-size textures afterwards. Keeping the
main target at render size for good instead puts the hand, the interface, screenshots and presenting the frame at the
wrong size, and presenting is the other work's to change, not this one's. Veil gets away with this only by switching its
buffers off for its own perspectives, which for the main view would switch off Veil's lights and Flight Goggles
Compat's lamps.

**Smaller viewport** (targets stay output size; the world is drawn into a corner). Every `bind(true)` resets the
viewport to a whole framebuffer: Veil's dynamic-buffer framebuffer for every entity draw while its buffers are on,
Sable's water occlusion, vanilla's `clear()` of the outline and weather targets followed by `bindWrite(false)` on main.
Flywheel's culling reads the whole depth texture as the picture, so it would cull against a quarter-filled depth
(Create's contraptions vanishing or flickering). Veil's lights would reconstruct places with `gl_FragCoord / ScreenSize`
over the whole window while the picture is in a corner. Each of these is another mod's shader or code.

### Decision (first round)

Neither way can be made sound with what this work may change (additive mixins; nothing of another mod's redirected,
overwritten or patched). The deciding fact is Veil's cached dynamic-buffer framebuffer, which is in play in the owner's
pack whenever a lamp is lit; Flywheel's whole-texture depth pyramid and Sable's window-sized `ScreenSize` close off the
viewport way independently. So, as the brief said, the first round stopped at the end of U2.

What would open U3, as offered to the owner then (the owner chose the first, made by the mod; see "R-U.1 continued"):

1. **Smaller targets, with Veil's cooperation**: Veil dropping or rebuilding its per-name dynamic-buffer framebuffers when
   the main target's textures change (a change in Veil, or an API of Veil's to ask for it). With that, the Veil-style
   swap of the main target's fields plus the window's size during the world pass looks sound against everything else
   read here. To be raised with Veil's authors.
2. **Render scale inside the engine only**: the game's frame stays output size; the engine's own costly passes (the
   lighting resolve, rays, light in the air) run at a lower internal size and are brought up in the engine's own
   passes. It needs no other mod to change, but it does not lower the cost of what the game and other mods draw, and it
   is not the input DLSS wants (the whole frame at render size). It would change the plan.
3. **Temporal anti-aliasing at the native size** (U4 at scale 1.0, item E6) needs no render size apart from the output
   size and builds only on U1 and U2. It was not built, the brief saying to stop at the end of U2 when U3 cannot be
   built; it is the natural next step if the owner wants it.

A finding for U4 and N2 whichever way is chosen: the engine has no colour before tone mapping to hand an upscaler.
Each of its passes fits its light to the screen (`toScreen`, `lib/lighting.glsl`) and grades it (`lookGrade`) as it
writes into the game's main colour, which is RGBA8 (constraint C6), and the game and other mods draw into the same
texture in screen colour. "Tone mapping and the look's grading moved after the upscaler" (plan, section 2) needs an
HDR main target, which changes what Flywheel, Veil and Aeronautics read: the same kind of change as U3, and to be
researched with it. Bloom alone could move (it is composited over the frame in one pass). Whether DLSS's path for
screen-colour input is good enough is for N2 to find out. (The owner has since decided: no HDR main target; see "What
NVIDIA's guide says".)

### R-U.1 continued: Veil's own resizing path, and the smaller-targets way checked again

**What Veil does when the window is resized** (Veil 4.3.2). Its `PipelineGameRendererMixin` injects at the tail of
`GameRenderer.resize` and calls `VeilRenderSystem.resize(main.width, main.height)` (marked `@Internal`), which is
`VeilRenderer.resize` (`VeilRenderer.java:193-198`):

1. `FramebufferManager.resizeFramebuffers`: every framebuffer whose definition has no fixed size is made again from its
   definition at the new size, and the old one freed (`initFramebuffer`). In the installed mods that is `veil:light`
   (RGB16F with a depth renderbuffer) and `veil:post` (RGB16F); Simulated's is fixed at 1024, and no other mod defines
   one.
2. `DynamicBufferManager.resizeFramebuffers`: `deleteFramebuffers()` frees every framebuffer it had made, both the
   cached one per render type (the one that wrapped the main target's textures as they were when made, the fact that
   stopped the first round) and the per-frame pool from `getDynamicFbo`, and removes them from the framebuffer manager;
   then each of the five dynamic buffers (albedo RGBA8, normal RGB8 snorm, light UV RG8, light colour RGB8, debug
   RGBA16F) is given storage of the new size in place (`glTexImage2D` on the same texture name).
3. `VeilFirstPersonRenderer.free()` and `VeilBloomRenderer.free()`: both framebuffers are freed; each is made again from
   the main target the next time it is wanted (both also remake themselves whenever the main target's size differs from
   theirs).

So Veil already has, in one call, everything needed to make all of its screen-sized state agree with the main target
as it is at that moment: the cache that stopped the first round is dropped by it. Nothing listens for anything; it is
called, and it can be called by the mod. It costs, each call: two framebuffers and three textures made anew (the
`veil:light` colour and depth, `veil:post`), five textures given new storage, every cached framebuffer freed (made
again lazily, framebuffer objects only), and the first-person framebuffer and its depth texture made again at the hand.

**Keeping two sets and swapping which is current** was weighed and not taken. Veil keeps its framebuffers in a private
map, its dynamic buffers in a private map of a private nested record type in an internal class, and its first-person
and bloom framebuffers in private statics; swapping them would mean reaching into all of those by reflection, and its
caches would still need dropping at every swap. Driving Veil's own resize is one call into a path Veil runs itself.

**The way built**: smaller targets, done as Veil's own perspective renderer does it, with Veil's resize driven at each
change of size:

- At the call of `resetProjectionMatrix` in `GameRenderer.renderLevel` (the jitter's hook), before the game culls and
  draws: the main target lends itself the framebuffer, colour and depth textures, width, height and view size of a
  render-size `TextureTarget` of the mod's own (`RenderSize.lend`); the window's width and height are set to the render
  size (as Veil's `VeilLevelPerspectiveRenderer` does for its views); `VeilRenderSystem.resize(render size)` is called
  (`compat.veil.VeilSizes`, only when Veil is installed); the game's entity-outline post chain is resized to the render
  size, with the main target lent, whenever that size or the window has changed (`LevelRenderer.resize`, which
  `PostChain.resize` reads the main target's size in); and the main target is bound with its (now render-size) viewport.
- At the profiler's "hand" section in `GameRenderer.renderLevel` (after the `AFTER_LEVEL` stage, before the depth clear
  Veil redirects and before Veil's first-person pass binds): the main target gets its own textures and size back, the
  window its own size, Veil `resize(window size)`, and the world is brought up to the window's size into the main
  target's own colour (`upscale.Upscaler`: a smooth stretch; U4's temporal upscaler when that is on).
- Safety: should the frame be cut short between the two, the main target is given back at the frame's end; and before
  the main target's textures are destroyed (`RenderTarget.destroyBuffers`, a window resize) it is given back first.
- At a render scale of 100, with the engine off, in panoramic screenshots, or after Veil could not be driven, nothing is
  lent, made or resized; going back to 100 gives the outline chain the window's size again and frees the target.

**The other things the first round named, checked against truly smaller targets:**

| Who | What it does | With the main target and window lent at render size |
|---|---|---|
| Flywheel | Depth pyramid sized from `main.width/height` every frame and read over the whole depth texture; OIT buffers sized from the main target every frame, the main depth attached every frame, pixels read by `gl_FragCoord` | Consistent: the whole texture is the picture again. `flw_viewportSize` (line width) is the window's, now the render size, which is right for lines drawn into it |
| Sable | Water occlusion buffers sized from the main target every frame, drawn with their own full viewport, read at `gl_FragCoord / ScreenSize`, `ScreenSize` the window's | Consistent, the window being the render size during the world |
| Aeronautics | Balloon overlay sized from the window, compared every frame; Veil post pipeline over `minecraft:main` and `veil:post`; levitite reads main depth at `gl_FragCoord / ScreenSize` | Consistent: the overlay follows the (lent) window, `veil:post` is resized with Veil, and the main target is the render size |
| Simulated | Fixed-size framebuffers; sub-levels through Veil's `getDynamicFbo` and `AdvancedFbo.unbind` (main `bindWrite(true)`) | Consistent: unbind binds the lent main target at the render size |
| Veil, world | Light pass into `veil:light`, a full-rect depth blit from main, lights at `gl_FragCoord / ScreenSize`; composite at the tail of `renderLevel`; post at each stage | Consistent: all render size |
| Veil, nested views | `VeilLevelPerspectiveRenderer` saves the main target's fields and the window's size and puts them back | It saves and restores the lent values, so the world goes on lent after it |
| Veil, after the hand | First-person framebuffer made from the main target's size; lights into `veil:light`; `renderPost(null)` after the outlines | Consistent: Veil has been resized back to the window, the main target is its own |
| Vanilla | Entity outlines: `entityTarget.clear()` sets its own viewport and main is then bound with `bindWrite(false)`; `doEntityOutline` after the hand stretches `entityTarget` over the window | Consistent with the chain at the render size: the viewport it leaves is the render size, and the stretch to the window is what an upscale is. The transparency chain exists only under Fabulous, which the engine sets to Fancy. `GameRenderer`'s post effect (a spectator's mob view) runs after the hand on the window-size main target |
| Vanilla, resize | `Minecraft.resizeDisplay` resizes the main target and calls `GameRenderer.resize`, which resizes the outline chain and Veil to the window | Happens between frames, with nothing lent; the mod's hook at `GameRenderer.resize` marks the outline chain to be sized again at the next frame, and Veil is resized at each frame anyway |
| The engine | G-buffer, motion vectors and every pass sized from the view, which is made from the main target | Render size, as the plan wants; its hand relight is left out while scaled (below) |

**Decision (second round): sound on the evidence, at a cost, and built behind the render scale setting (default 100).**
The cost is Veil's resize twice a frame while scaled with Veil installed: about ten texture allocations or
re-allocations and a dozen framebuffer objects a frame at the render and window sizes. Not measured; it is to be
measured on the card before render scale is recommended, and if it is too dear, the two-sets way above is what would
replace it.

**What is not right at a render scale below 100:**

- The engine's own relighting of the hand, and the glow of a carried light, are left out: the hand is drawn at the
  window's size over the upscaled world, and the engine's pictures of the frame are the render size's. The hand keeps
  the game's own light, and Veil's first-person light as before.
- Anything another mod sizes once from the window outside a resize and keeps (none was found) would be wrong.
- The window's width and height are the render size for the length of the world pass, which anything reading them for
  another purpose then sees.

## U4. Aetheris's own temporal upscaler

### What was built

- `upscale/temporal.frag`, one pass at the window's size, run at the profiler's "hand" mark (after the world, the
  `AFTER_LEVEL` stage and the main target being given back, before the hand), into a history of two RGBA16F pictures
  at the window's size that turn about, followed by a copy of the result into the main target's own colour. For each
  pixel of the window:
  1. this frame's samples in the 3 × 3 render pixels round the pixel's middle, found at its place plus the jitter in
     render pixels (a sample at render pixel i shows the unshifted point i + ½ less the jitter; tested in
     `MotionArithmeticTest`), weighed by `exp(-2.29 d²)` of their distance in render pixels, give this frame's
     estimate; their mean and spread (in YCoCg) give a box of the colours this frame has there (mean ± 1.25 spread,
     within their least and most);
  2. the motion vector of the nearest surface of the nine (least depth) says where the pixel was last frame, so an edge
     takes its own motion and not the background's; the history is read there with a five-reading Catmull-Rom curve,
     which keeps it from softening frame by frame;
  3. the history is pulled straight towards the box's middle until it is inside it, so what is no longer there does not
     trail;
  4. the estimate is mixed in by how much this frame says about this very pixel: `exp(-2.29 d²)` of the nearest
     sample's distance in window pixels (at a render scale of 100 at least 0.32, at 50 as little as 0.02 when no sample
     fell near), against the weight the history holds, which is capped at 12 frames' worth for the engine's own surfaces
     and 3 for what the game and other mods drew (the motion mask), and falls towards 1 for motion of 64 window pixels or
     more in a frame. The weight is kept in the history's alpha.
  Where there is nothing to build on (the first frame, a pixel not on the screen last frame, a reset), the estimate is
  taken alone with only its own weight.
- `upscale.Upscaler.temporal`: the two pictures, made at the window's size when first wanted and again when that
  changes, freed while the setting is off. The history is read only when it was written in the frame just before, at
  this size, and no reset was asked for; a reset is asked for when the world changes or the camera moves more than 8
  blocks (summed over the axes) in a frame. A frame that was only stretched, a gap, or the game remaking its targets
  starts it again.
- It stands aside while a debug layer is shown (F8), and in a frame without motion vectors; the plain stretch is then
  used when the world is drawn smaller, and nothing at a render scale of 100.
- Setting `temporalUpscaler` (off), "Temporal Upscaler" beside Render Scale. While it is on, jitter and motion vectors
  are made whatever their own settings say.
- The dev report's upscaling line says whether this frame was `temporal`, `temporal (history started again)`,
  `stretched` or `none`, with the GPU time of the stretch and of the temporal upscaler (both its passes).

### What is not in it

- No sharpening after it, and no lowering of texture detail bias at render scales below 100 (DLSS's guide, section 2.2,
  asks an engine for a negative bias; the game's and other mods' textures are sampled as they are, so they look
  softer at lower scales).
- No test of depth against last frame's: there is no depth history. Uncovered surfaces rely on the colour box.
- The hand is drawn after it, at the window's size, and is not in it.

## What NVIDIA's guide says (read 2026-11-30)

Read in `E:\SDKs\NVIDIA-DLSS\doc\DLSS_Programming_Guide_Release.pdf`, the release dated 31 March 2026 (text taken out
with a PDF library in a scratch folder; nothing of NVIDIA's is in the repository). The owner's decision for this work
is that the upscaler is given the colour as it is today: after tone mapping, in the game's RGBA8 main colour, with no
HDR main target.

- **Colour that is not HDR: section 3.1.2, "Color Ranges for LDR and HDR".** DLSS takes LDR (SDR) colour when
  `NVSDK_NGX_DLSS_Feature_Flags_IsHDR` is 0 (section 5.3 for the flag), on three conditions: values from 0 to 1; a
  perceptually even encoding such as sRGB, since DLSS then works at 8 bits ("this is often the case after tone mapping");
  and never linear values, which band and shift colour. The engine's frame meets all three: an RGBA8 texture (0 to 1),
  written after `toScreen`, which raises the fitted light to the power 1/2.2, and the game and other mods write their
  usual screen colour into it. LDR mode is also the faster one, the guide says. Its section 3.1 still asks for DLSS
  before tone mapping "for best image quality"; LDR mode is its sanctioned exception, not its preference. No exposure
  value is needed in LDR mode (section 3.9 is for HDR).
- **Jitter phases: section 3.7.1.1, "Pattern Phases"** (the plan's "8.3" is now the debugging section). Total phases =
  8 × (target ÷ render)², with a table of the least for each mode: ultra performance (3.0) 72, performance (2.0) 32,
  balanced (1.724) 24, quality (1.5) 18, DLAA (1.0) 8. Section 2.2, the summary of what an engine must do, asks for "at
  least 16 jitter phases (32 or more is preferred)". `upscale.Jitter` had 8 × factor² with at least 8; it now has at
  least 16, which meets both (16 at native, 18, 24, 32, 72 above it). Section 3.7.1 recommends Halton, which the DLSS
  network was trained on; that is what `Jitter` uses.
- **For N2, read but not used yet.** Jitter is given in pixels at the render size, between -0.5 and 0.5, in the same
  co-ordinates as the motion vectors (section 3.7.3). Motion vectors are RG16F or RG32F, in pixels at the render size,
  with [0, 0] the upper left, pointing to where the pixel was in the previous frame (sections 3.6.1, 3.6.3); the
  engine's are a share of the screen with y up, so N2 passes them with `InMVScaleX` = render width and `InMVScaleY` =
  minus render height (section 3.6.3 allows any scale but zero), and the jitter's y with its sign turned. The engine's
  motion vectors carry no jitter, so `MVJittered` stays 0 (section 3.6.2). These signs are to be checked on the card with
  the SDK's debug overlay (section 8).

**What leaving bloom and the look's grading before the upscaler costs.** Both stay where they are (in the frame before
it is upscaled). Bloom is drawn at a quarter of the render size and is smooth, so upscaling it loses nothing; the
upscaler's history settles the small shimmer jitter gives the bright-pass, and its neighbourhood clamp treats a glow as
part of the picture. Grading is a gentle curve per pixel, so averaging samples after it rather than before differs only
at hard edges, by little. The real cost is that the upscaler (Aetheris's, or DLSS in LDR mode) works on 8-bit,
already-fitted colour: highlights above white were folded into the top of the range by `toScreen` and cannot be
told apart again, so a bright sub-pixel highlight is averaged in screen colour and comes out a little dimmer and softer
than an HDR resolve would leave it, and dark gradients keep the 8-bit steps the input had (history kept at 16 bits
does not add precision the input never had). With DLSS this is NVIDIA's own LDR caveat; NVIDIA says HDR mode gives the
better picture.

## Design decisions

- **The jitter goes in front of the projection, in the one place the game makes it**, so the game and every mod share
  it and nothing has to be told; the engine reads it back by equality, not by being called in order.
- **Ray starts and every position found from depth use the shifted inverse**, contrary to the plan's list; see the table
  in U1. Culling, the kept view and motion use the unshifted.
- **The jitter mixin is in `GameRendererMixin`, which the engine requires** (`AetherisMixinPlugin.TARGETS`), as the
  project's rule for mixins has it; if a later game version moved the call, the engine would refuse to start (and say
  which mixin is missing) rather than run without it.
- **Motion vectors are measured from the frame's first solid pass**, and made once a frame, so other mods' extra views
  of the world neither take their place nor make them twice.
- **Motion vectors are in shares of the screen**, last frame's place less this frame's; DLSS takes them with a scale
  factor, and the engine's upscaler would read them the same way.

## Risks

- **R-11.2, jitter in every mod's drawing**, as in U1: a mod that compares projections between frames, or draws a
  screen-aligned overlay from a projection of its own, can misbehave with jitter on. Off by default.
- **The motion mask counts the engine's water and glass with other mods' drawing**, so an upscaler trusts them less than
  the terrain. Deliberate (water moves), but glass will be softer under an upscaler than terrain.
- **Motion of things that move by themselves** (creatures, Create's contraptions, Sable's ships) is the camera's only, as
  the plan says; they will smear under any temporal upscaler until the engine draws them (E5).
- **A world drawn again inside the frame before the main view** (no mod read does this; Veil's perspectives come after)
  would be taken as the main view for motion.
- **Render scale changes what every mod sees** of the main target and the window during the world, and calls an
  internal Veil method twice a frame. Everything read agrees with it (U3's table), but nothing has run. A Veil release
  that changes `VeilRenderSystem.resize` is caught (render scale is then not used for the session, and the log says so);
  one that changes what it does is not.
- **The temporal upscaler works on 8-bit, tone-mapped colour**, so bright sub-pixel highlights come out dimmer and
  softer than an HDR resolve would leave them (see "What NVIDIA's guide says").
- **Ghosting** where the colour box does not catch a change (a surface uncovered whose colour is close to what covered
  it), and on creatures and other mods' moving parts, which have the camera's motion only: held to three frames' worth.

## Debt

- The greyed-out "Upscaling (DLSS)" button stays greyed out until N2.
- At render scales below 100 the engine's hand relight is left out (U3, "What is not right").
- Veil's resize twice a frame while scaled is not measured.
- `uJitter.zw` (phase, number of phases) is read by no shader; it is there for a frame capture to show.
- The temporal upscaler has no sharpening and no texture detail bias for lower render scales (U4, "What is not in it").
- Its constants (12 and 3 frames' worth, the box at 1.25 spreads, motion of 64 pixels) are starting values, not tuned
  on the card.

## Not verified, plainly

Nothing in this note has been seen running. In particular for U1: that the world shimmers by under a pixel and nothing
else moves; that Create, Sable's sub-levels, Aeronautics, Veil's lights and Flight Goggles Compat are drawn with the
same shift as the terrain; that the hand and the interface are steady; that `@Local` finds the projection in the game
as it does in the dev build's compile.

For U2: that the debug view shows grey standing still, the same colour along a row when turning, more near than far
when walking; that the mask is dark on creatures and Create's parts; and the pass's GPU time. The two new shaders, and
the programs that include the grown uniform block (`terrain/resolve.frag` with `FAR_SHADOWS`, `terrain/gbuffer.vert`,
`cull/sections.comp`, `terrain/forward.frag`, `foreign/light.frag`, `sky/sky.frag`, `far/terrain.vert`,
`trace/denoise.frag`), were compiled outside the game with the shaderc the mod ships, for OpenGL 4.5, by a throwaway
program that is not committed: all compile. Compiling is not running.

For U3: everything in its table, and the cost of Veil's resize twice a frame. That `INVOKE_STRING` finds the profiler's
"hand" mark, and that the game's own `RenderTarget` fields can be lent as they are written to be (both compile; neither
has run).

For U4: the plan's acceptance in full (steady when still, converging within a quarter of a second after a turn, no
trails worse than a frame or two behind what the game and other mods draw, under 1 ms at 4K and a scale of 0.5); and
that `upscale/temporal.frag` (compiled with shaderc for OpenGL 4.5 by the same throwaway program) does on the card what
`MotionArithmeticTest` and `UpscalerTest` say its inputs are.

## To be looked at in game

With the full mod set (Create, Sable, Aeronautics, Veil, Flight Goggles Compat), engine on, settings on the Aetheris
video screen under "Ray tracing and upscaling". The overlay's report, or `-Daetheris.devScreenshots=true`, writes the
line `upscaling: render WxH, output WxH; jitter ...; motion vectors ...; upscaler ...` to the log.

1. **Everything off** (as installed): the frame is as on `main`; the log line says `jitter off; motion vectors not made`.
2. **Jitter on**, standing still: the world shimmers by under a pixel (edges crawl, fine detail flickers); the hand,
   the crosshair and the interface are steady; no culling pops at the screen's edges; shadows do not crawl more than
   without it; the log says `jitter phase p of 16`. Then, still with jitter on, look at what other mods draw against the
   terrain: Create's contraptions and belts, a Sable ship, an Aeronautics balloon (its overlay), Flight Goggles Compat's
   lamps and their light, block outlines, entity shadows. None should sit or flicker half a pixel apart from the terrain
   behind it. F10 to vanilla and back works with jitter on.
3. **Motion vectors**: F8 to the last layer, "motion vectors". Standing still: all grey (darker grey on creatures and
   other mods' parts). Turning on the spot: one colour across the whole picture along a row, near and far alike, and
   magenta along the edge that has just come into view. Walking forward: colours grow from the middle outwards, strong
   near and faint far. Creatures and Create's moving parts show the camera's motion only and are darker. With Motion
   Vectors switched on (and the debug layer back to the picture) the log gives their GPU time.
4. **Render scale (U3)**, Temporal Upscaler off: set Render Scale to Performance (50%). The game is whole and playable;
   the world is softer (stretched), the hand, crosshair, hotbar and chat sharp at the window's size. The log line says
   `render 1920x1080, output 3840x2160` (at 4K) and the log has `The world is drawn at ... for a window of ...`. Look at,
   with jitter off, each of: Create's contraptions and belts (Flywheel), a Sable ship and its water occlusion, an
   Aeronautics balloon's overlay and levitite, Flight Goggles Compat's lamps lit at night (Veil's lights on entities and
   blocks), a glowing entity (spectral arrow: the outline), block outlines, F3. Nothing may be drawn in a corner, at the
   wrong scale or offset, or missing. Then compare the world pass's GPU time (overlay, "level (game)") at 100 and 50:
   it should fall roughly with the pixel count, less Veil's resize. Then back to Native: the frame is as on `main`, and
   the log says `The world is drawn at the window's size again`. Resize the window and toggle fullscreen while at 50.
5. **Temporal Upscaler (U4) at Native**: switch it on (it switches jitter and motion vectors on by itself). The log
   line says `upscaler temporal`. Standing still: edges smooth and steady, no shimmer, fine detail (leaves, fences,
   far terrain) steady; the hand and interface sharp. Turning: the picture keeps up, smearing for no longer than about a
   quarter of a second; walking past a creature or a moving Create contraption, no trail longer than a frame or two
   behind it. Teleport (`/tp` far): the log says `temporal (history started again)` for that frame and the picture is
   clean at once. F8 to any debug layer: the upscaler stands aside (the layers are as without it). Its GPU time in the
   log line, at 4K.
6. **Temporal Upscaler at Quality, Balanced, Performance**: the picture sharper than the plain stretch of step 4 at the
   same scale and close to Native when standing still; textures somewhat softer (no detail bias). Compare the frame time
   at Native without it and at Performance with it.

## Run on the card, and what it changed (2026-11-30)

Run in the test world on the RTX 5090 at a 1920 by 1080 window, after the branch was merged.

- **The render size as first built cost more than it saved.** Native: 339 frames a second, 3.2 ms a frame. Render
  scale 50: 123 frames a second, 8.1 ms. Timers round each size change showed 3.3 ms of CPU time a frame inside
  `VeilRenderSystem.resize`, called twice a frame, the same whether or not Veil's dynamic buffers were in use; the
  game's outline chain and the render-size target cost nothing to speak of.
- **Cured by sizing Veil once.** Veil's buffers are given the render size when the render scale comes into use or
  changes, and the window's size when it goes out of use, and never in a steady frame. For that to be sound the part
  of the frame drawn at the render size was lengthened: it now runs through the hand, Veil's first-person pass, the
  entity outlines and the post-processing Veil runs after them, and ends where the game binds the main target for the
  interface (`GameRenderer.render`), not at the hand. Veil's dynamic buffers are switched off there for a frame that
  had no hand, as Veil's own first-person pass leaves them. After: render scale 50 at 352 frames a second, 1.9 ms a
  frame, against native at 301 and 2.35 ms in the same run; world-pass GPU time 2.49 ms down to 1.73.
- **So the hand is drawn at the render size** and brought up with the world, and is as soft as the world is. The
  engine's own relight of the hand is still left out while scaled.
- **The temporal upscaler gathered nothing.** At half size it was no sharper than a plain stretch. It weighed each
  frame's samples by their distance in pixels of the render size, so every output pixel was a blur a render pixel
  wide before anything was gathered; distances are now in pixels of the window. Its clamp of the history to the
  neighbourhood's mean and spread also wore away detail a pixel wide, which this game's textures are made of; the
  history is now kept within the neighbourhood's whole range. The curve's exponent went from 2.29 to 5.
- **After that**, close ground at render scale 50 and 67 comes out with clean edges, much as at native with the
  upscaler on, and far better than the stretch. Texture grain is softer than native's: part of that is what any
  upscaler of this kind does, and part is that native's distant detail is aliasing, which gathering removes.

Not looked at: anything in motion (trails behind entities, the hand while turning), the full mod set at a render
scale below 100 (Create, Sable, Aeronautics, lamps), glowing outlines, resizing the window while scaled, 4K.
