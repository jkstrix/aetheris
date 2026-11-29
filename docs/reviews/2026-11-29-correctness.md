# Correctness review, 2026-11-29

Read-only review of the working tree by reading the code, the shaders and the decompiled Minecraft 1.21.1 / NeoForge 21.1.248 sources. Nothing was run in the game. The unit tests were run once: 83 tests, all pass.

**The source was being edited while this review was written.** Line numbers are those of a copy of the tree taken at 10:47. Files that changed after that (`TerrainRenderer.java`, `WorldRenderClient.java`, `WorldRenderConfig.java`, `WorldRenderVideoScreen.java`, `en_us.json`, `terrain_frame.glsl`) will have moved by tens of lines; each finding also names the method, so it can be found. Far terrain (`terrain/Far*.java`, `compat/dh/`, `shaders/far/`) arrived during the review and was not reviewed, apart from its two new members of the uniform block.

Confidence is one of: **confirmed** (both sides read and they disagree), **likely** (the code path is confirmed; whether it shows depends on something only a run can tell), **suspicion**.

## Findings, ranked

No finding is ranked Critical. Nothing found crashes the game or corrupts another mod's state on a path that was confirmed end to end.

| # | Rank | Finding | Where | Confidence |
|---|---|---|---|---|
| 1 | Major | With Fabulous graphics, everything the engine draws at the translucent stage goes into the window's own framebuffer and is lost: no water, glass, clouds, shafts or entity relighting | `WorldRenderClient.terrainLayer` :131; `Gl46Device.bind` :465 | confirmed |
| 2 | Major | A mesh built from older blocks can replace a newer one: a finished mesh's version is recorded and never compared | `TerrainStreamer` :85, :311, :511 | confirmed (the code); likely (the race) |
| 3 | Major | After a meshing job throws, the next section meshed on that thread gets the failed section's leftover vertices | `McTerrainSource.mesh` :74; `QuadWriter.take` :120 | confirmed |
| 4 | Major | The hand's relighting pass relights the whole screen when a screen overlay has written depth (F1 under water, or with the head in a block) | `foreign/copy.frag` :24; `TerrainRenderer.relightHand` :1251 | likely |
| 5 | Major | Every fluid face is stored with the normal (0, 1, 0) and with the game's shade removed, so the sides of water and lava are lit as if they faced up, and vanilla shading is not vanilla's | `McTerrainSource` :115; `UnshadedRegion` :30; `forward.vert` :52 | confirmed |
| 6 | Major | The entity shadow map is no longer cleared each frame: after a failure, or when the "nothing changed" check matches on a newly made map, a stale or never-written picture is read as shadow | `EntityShadows` :54, :89, :131; `TerrainRenderer.beginEntityShadows` :772 | confirmed (after a failure); likely (new map) |
| 7 | Major | Four effects do not repeat where time or place is wrapped, and jump: haze drifts and aurora patches every 180 s, the whole cloud field every 114 minutes and at every 4096 blocks, water's wind, lanes and caustics at every 1024 blocks | `volumetric.frag` :37; `sky.glsl` :188; `WorldRenderClient` :211; `clouds.glsl` :27; `water.glsl` :61, :74; `forward.frag` :165 | confirmed (arithmetic) |
| 8 | Major | The clouds pass samples the game's depth texture while that texture is the depth attachment of the framebuffer being drawn into: a feedback loop, undefined in OpenGL | `TerrainRenderer.drawClouds` :1165; `clouds.frag` :11, :24 | confirmed |
| 9 | Major | The PBR atlas images are built and kept in memory at every resource reload whether or not the engine is on or even allowed to run; 5.3 bytes a pixel of the block atlas, twice | `McPbrAtlases.onStitched` :45; `AtlasImage` :36 | confirmed (the code); likely (running out of memory) |
| 10 | Minor | Several bindings are set to zero, not put back; restoring a unit that had no 2D texture unbinds its other targets; draws rely on state the device never sets | `Gl46Device` :293, :289, :291, :419, :503, :595 | confirmed (the code); suspicion (that a mod is hurt) |
| 11 | Minor | Four ways into the engine are outside the controller's guard, so an exception there reaches the game instead of switching to vanilla | `WorldRenderClient` :150, :152, :258, :322 | confirmed (the code); no throwing case found |
| 12 | Minor | If the renderer's constructor throws (a shader that will not compile), the streamer made just before it is never closed: 64 MB of mapped buffer and the programs already built are left, each time the player tries again | `Engine` :49–50; `EngineController.activate` :146 | confirmed |
| 13 | Minor | Three faults in what the mesher takes from the game: other mods' extra geometry in sections with no blocks is dropped; one sink shared by three layers can stamp the wrong flags; waterlogged light blocks are never light sources | `McTerrainSource` :61, :92, :170 | confirmed |
| 14 | Minor | A change to the shadow map size arriving between two passes of one frame (the config file reloaded from another thread) leaves the passes binding a closed shadow map | `TerrainRenderer.setShadows` :729; `WorldRenderClient.view` :182 | suspicion |
| 15 | Minor | Entity shadows restore "the main target", not what was bound | `EntityShadows` :139 | confirmed (the code); suspicion (that it matters) |
| 16 | Minor | With a LabPBR pack loaded, "shaded exactly as vanilla" is not: the pack's occlusion and normal map are still applied | `resolve.frag` :112–113; `gbuffer.frag` :135–150 | confirmed |
| 17 | Minor | The foreign copy's depth layer is never cleared, so the relighting pass takes screen derivatives across stale values at outlines | `TerrainRenderer.relightForeign` :1278; `foreign/light.frag` :40, :48 | confirmed (the code); suspicion (visible) |
| 18 | Minor | Changing Shadowed Lights does nothing until the lights are next chosen (the camera moves two blocks or a light changes) | `TerrainRenderer.setShadowedLights` :491 | confirmed |
| 19 | Minor | The video memory budget is counted and shown and never enforced | `MemoryBudget.isOver` :61 (no caller) | confirmed |
| 20 | Minor | The upload ring can refuse an upload for ever although it is empty, when the upload is larger than half the ring | `RingAllocator.allocate` :42–51 | confirmed (unreachable with real section sizes) |
| 21 | Minor | Any injection that fails to apply stops the game from starting, engine on or off; the soft check the design describes is not built | `worldrender.mixins.json` :2, :16 | confirmed |
| 22 | Minor | Comments and texts that say what the code no longer does | listed in the section | confirmed |
| 23 | Minor | The tests would pass with the uniform block, the shader files, or the lifetime of GPU objects wrong | `src/test` | confirmed |
| 24 | Minor | Three places where a shader normalises or divides by what can be exactly zero | `sky.glsl` :62, :391; `lighting.glsl` :212 | suspicion |

Counts: Critical 0, Major 9, Minor 15.

## The findings

### 1. Fabulous graphics: the translucent stage is drawn into framebuffer 0

`LevelRendererMixin` hooks `renderSectionLayer` at HEAD. In the Fabulous branch of `LevelRenderer.renderLevel` (decompiled lines 1171–1177) the call for the translucent layer is preceded by `translucentTarget.copyDepthFrom(main)`, and `RenderTarget.copyDepthFrom` ends with `GlStateManager._glBindFramebuffer(36160, 0)` (decompiled line 86). The layer's own `setupRenderState()`, which binds the translucent target, is the first statement of `renderSectionLayer`, after the HEAD hook. So when `WorldRenderClient.terrainLayer` (:131) runs for `RenderType.translucent()`, the bound draw framebuffer is 0.

`Gl46Device.preserveState` records that binding, and every draw with a null target binds "the framebuffer bound when the scope began" (`Gl46Device.bind`, :465–468). `TerrainRenderer.drawTranslucent` (:1299) therefore draws the relit entities, the clouds, the light shafts and all blended terrain into the window's back buffer, which the game overwrites when it presents the main target. The game's own sections are hollow, so nothing draws water or glass at all.

Scenario: the player chooses Fabulous in the game's own video settings (one button from the engine's screen). Water, glass and clouds vanish and entities are no longer relit.

`docs/architecture/00` §3 says the engine sets Fancy on activation. `docs/phases/01a` lists this as "not built; nothing conflicts with it until 1C". It is past 1C and it now conflicts; no code mentions graphics modes.

### 2. A stale mesh can replace a newer one

`TerrainStreamer.schedule` records the section's version with each job (:499, :511) in `Finished(section, version, mesh)` (:85). `upload` and `store` never read it: the only test is whether the section is still known (:311).

A section can have two jobs in flight. It is marked dirty again while its first job runs, `schedule` takes a second snapshot the next frame, and the two run on different worker threads. If the second finishes first, its mesh is stored, and then the first job's older mesh replaces it. The section is not dirty any more, so the old blocks or old light stay until something else changes there.

Scenario: light or blocks changing over several consecutive frames in one section (an explosion, a piston, a door, light spreading tick by tick) with the workers busy or uneven. The same hole lets a mesh from the previous world land in the new one when the same section key is announced again before the old job's result is taken (`clear`, :193).

No test covers two results for one section arriving out of order.

### 3. A failed meshing job corrupts the next section on the same thread

`McTerrainSource` keeps one pair of `QuadWriter`s per worker thread (:47) and reuses them from section to section. A writer is emptied only by `take()` (`QuadWriter` :120), which `mesh()` calls on its last line (:139). If anything inside `mesh()` throws (the game wraps a failing block model in a `ReportedException`; a mod's fluid renderer or section geometry can throw too), `TerrainStreamer` catches it and stores an empty mesh (:507–509), but the writers still hold what the failed section had written.

The next section meshed on that thread appends to them. Its mesh begins with the failed section's quads, placed in the new section; and if the failure fell in the middle of a quad, every later vertex is grouped into the wrong fours, so the whole section is garbage triangles. It stays so until that section is next meshed.

### 4. The hand pass can relight the whole screen

`GameRenderer.renderLevel` clears depth and calls `renderItemInHand` (decompiled :1276–1277). `GameRendererMixin` calls `relightHand` at its RETURN. With `uPyramid.w` set, `foreign/copy.frag` (:24–28) takes every pixel whose depth is below 1 to be the hand, and `foreign/light.frag` rewrites it.

`renderItemInHand` also draws the screen overlays (`ScreenEffectRenderer.renderScreenEffect`, decompiled :959–961): the under-water overlay and the inside-a-block overlay are full-screen quads at z = -0.5 drawn with whatever depth state is current (`renderFluid`, `renderTex`; neither touches the depth test or mask). When the hand has just been drawn its render type has switched the depth test off (`DepthTestStateShard`'s clear state), so the overlay writes no depth. When the hand is **not** drawn, which is the case with the interface hidden (F1) or in spectator mode, the state is what the world pass left. `ParticleEngine.render` switches the depth test on (decompiled :457) and never off; with the engine's clouds on, the game's own cloud pass, whose render type would have switched it off, is skipped by the mixin. The overlay then writes depth over the whole screen.

Scenario: F1, first person, eyes under water, not raining. Every pixel is taken for the hand: the finished picture is put through `toLinear`, multiplied by a ratio of up to 6 worked out from the light where the player stands, and fitted to the screen a second time. Not run; the depth state at that point is read from the sources, which is why this is "likely".

### 5. Fluid faces all point up

`LiquidBlockRenderer` gives every vertex of every face the normal (0, 1, 0) (decompiled :361, :389) and puts each face's shade into its colour with `level.getShade(direction, true)` (decompiled :113–116). The mesher hands it an `UnshadedRegion`, whose `getShade` returns 1 (:30), and `QuadSink` stores the normal it is given. So the engine's fluid vertices carry no shade and no direction.

Consequences, both read from the shaders:

- Vanilla shading (engine lighting off): `forward.vert` :52 and `resolve.frag` :112 work the shade out again from the normal. For (0, 1, 0) that is 1.0, where the game gives the sides of water and lava 0.6 or 0.8 and the underside 0.5. The sides of every waterfall, of water against glass, and of lava (which goes through the G-buffer) are brighter than vanilla's.
- Engine lighting: the sun's facing term, `lightData.w` and the mirrored direction all use (0, 1, 0) for vertical fluid faces. `forward.frag` works round part of it for water (the `vStill` test at :91 and the fixed roughness at :108); lava's sides are simply lit as level ground.

`docs/phases/03-lighting-step3` lists "flowing water and lava" as not verified; it does not say the normals are wrong.

### 6. The entity shadow map is read when it holds the wrong picture

This is this morning's change (the map is now 2048², kept from frame to frame, and cleared only by `EntityShadows` when it decides to draw again).

- **After a failure.** When an entity cannot be drawn, `EntityShadows` sets `failed` (:131) and from then on returns at once (:54). `TerrainRenderer.beginEntityShadows` still sets `entityMapReady` (:774, just after the "Not cleared here" comment at :772), so the lighting keeps reading the map, which holds the half-drawn picture of the failing frame for the rest of the session. The picture belongs to one position of the map's grid; as the camera moves the map's matrix moves on and the frozen shadows slide over the ground. `WorldRenderClient.shadowsEntity` (:224) does not know about `failed`, so the game's round patches stay removed as well. Before the change the map was cleared every frame, and a failure left no shadows, not wrong ones.
- **A newly made map.** `drawnPicture` is static (:43) and outlives the engine; `entityMapMade`, which is meant to make a new map's number differ, starts again at 1 in a new `TerrainRenderer`. Switch the engine off and on (F10) with the daylight cycle stopped and nothing within reach moving, and the number matches (:89): the new texture is never cleared or drawn, and its undefined contents are read as shadow until something moves.
- The number does not include the map's radius; and creatures whose only motion is not among the things hashed (a shulker's lid, a blaze's rods, an armour stand's pose) keep a frozen shadow until something else in reach changes.

### 7. Effects that jump where time or place is wrapped

`uTime.x` is `(gameTime % 3600 + partial) / 20`, so it runs 0 to 180 and starts again. Checked term by term:

| Effect | Term | Cycles in 180 s | At the wrap |
|---|---|---|---|
| Water swell, six trains | beats 17, 21, 26, 34, 43, 53 | whole | continuous |
| Water ripples, seven trains | beats 97 … 367 | whole | continuous |
| Water wind and lanes, in time | `sin(time · 2π/180 · 3)`, `· 2` | 3, 2 | continuous |
| Stars' twinkle | `2π/180 · (40 + floor(tint · 60))` | 40 to 99 | continuous |
| Shooting stars | windows of 6 s | 30 | continuous |
| Seeing (`skyBoil`) | rates 9, 5, 2, 1 a second, taken modulo `180 · rate` | 1620, 900, 360, 180 | continuous |
| Aurora ribbons and rays | `time · 2`, `· 3`, `sin(time · 4)` | 2, 3, 4 | continuous |
| **Aurora patches** (`sky.glsl` :188) | `skyNoise(… + time · 1.5)`: the argument runs 0 to 3π ≈ 9.42 and noise does not repeat | none | **jumps every 180 s** |
| **Haze drifts** (`volumetric.frag` :37) | `skyNoise3((world.x + uTime.x · 0.5) / 37)`: 90 blocks, 2.43 cells of noise | none | **jumps every 180 s** |

The comment at `sky.glsl` :173 ("everything that moves does so a whole number of times") and the one in `terrain_frame.glsl` on `uTime` are both broken by the last two rows. The haze drift is the more visible: it scales the light shafts by 0.45 to 2.65.

Place is wrapped as well, and three patterns are not periodic over the wrap:

- **Clouds, drift.** `cloudDrift` is `(gameTime + partial) · 0.03 % 4096` (`WorldRenderClient` :211): it wraps every 136 533 ticks, 114 minutes. The pattern is `cloudNoise(cell / 7.0)` and `/ 2.6`, `/ 11.0`, `/ 3.7` (`clouds.glsl` :36, :43); 4096 blocks is 256 cells and 256/7 is not whole. The whole cloud field, and its shadows on the ground, change in one frame.
- **Clouds, camera.** `cloudPlace` (:27) adds `uCameraBlock.xz & 4095`. For a fixed point of the world that is "its position less 4096 times the camera's cell", so there is no seam in space, as the comment has it: when the camera crosses a multiple of 4096 blocks in x or z, every cloud changes at once.
- **Water and haze, camera.** `waterPlace` and `hazeAt` do the same with 1023. The wave trains repeat exactly over 1024 blocks, as `water.glsl`'s header says. `waterWind` (:61), `waterLanes` (:74) and the haze drifts are noise and do not; the caustics read the ripples at `bottom · 1.7` and `bottom.yx · 1.1` (`forward.frag` :165), where a shift of 1024 is no longer a whole number of waves (96 · 1.7 = 163.2). All of them change in one frame when the camera crosses a multiple of 1024 blocks.

### 8. Feedback loop in the clouds pass

`drawClouds` (:1165) calls `drawFullscreenBlended(cloudsProgram, null, [unit 0: sharedDepth])`. The target is the game's main framebuffer, and `sharedDepth` is that framebuffer's depth attachment (imported in `ensureGbuffer` from `main.getDepthTextureId()`). `clouds.frag` :24 reads it with `texelFetch`.

OpenGL 4.6 §9.3.1 makes the fetched values undefined whenever a texture level is both sampled and attached to the draw framebuffer; switching the depth test and depth writes off (which `drawFullscreen` does) is not an exemption in OpenGL as it is in Vulkan. It works on the driver it has been run on. Every other pass was checked and reads a copy: `resolve` and `forward` read `depthCopy`, `foreign/copy` and `volumetric` draw into the engine's own targets, `foreign/light` reads `foreignDepth`.

### 9. PBR atlas images are built and kept whatever the engine's state

`McPbrAtlases.onStitched` (:45) is registered on the mod bus and has no condition: with the engine switched off, or blocked for the session by Sodium or an unsupported card, it still reads every `_n` and `_s` file and builds two images the size of the block atlas with their mip levels, in direct memory (`AtlasImage` :36), and `latest` (:35) keeps them for the life of the game. That is 2 × 4 × 1.33 bytes a pixel: 179 MB for a 4096² atlas, 716 MB for 8192², 2.9 GB for 16384².

`EngineMode.VANILLA` is documented as "exactly as without this mod". On a large pack this is the mod's largest cost and it is paid in vanilla mode. An `OutOfMemoryError` here is an `Error`, not caught by `place`'s handler (:82), and is thrown inside the game's resource reload. At 32768 pixels wide `w * h * 4` overflows `int`.

### 10. GL state: what is zeroed, not restored, and what is assumed

`SavedState` saves and restores correctly everything it covers: program, vertex array, active unit, the 2D texture and sampler of units 0 to 12, the indirect buffer, blend and its four factors, depth test, mask and function, cull, and the draw framebuffer and viewport. `SCOPE_UNITS` (:348) reaches unit 12, the highest any pass binds (`uBehind`). Outside that:

- Set to zero, not put back: uniform buffer binding 0, both the indexed point and the general one (:293, :570, :627); shader storage bindings 1 to 5 (:271, :291, :629); image unit 0 (:289); `GL_PARAMETER_BUFFER` (:595). Flywheel binds its uniform and storage buffers before each of its draws (`docs/analysis/02`), so it is safe. Whether Veil rebinds its uniform blocks before each use was not determined; without Flywheel installed it uses binding 0.
- `restore` calls `glBindTextureUnit(unit, saved2D)` (:419). When the saved 2D binding was 0, that call resets **every** target of the unit, so a cube, array, 3D or buffer texture another mod had on units 0 to 12 is unbound (Flywheel's instancing path keeps buffer textures on units 5 and 6).
- Never set, so inherited from whoever drew last: colour mask, scissor test, stencil test, polygon offset, front face, cull face mode, blend equation, depth range. `docs/architecture/05` §6 lists polygon offset, scissor and colour mask among what is handled. `clearColor` (:503) obeys the scissor box and the colour mask, unlike `clearDepth` just below it, which deals with both of its own.

### 11. Entry points outside the controller's guard

`EngineController.guarded` turns an exception into "the engine is off, for this reason". These calls do not go through it: `renderer.beginEntityShadows` and `EntityShadows.draw` (`WorldRenderClient` :150, :152; the latter's own `try` covers only the loop, not the `endBatch` at :102), `view()` itself (:163, which uploads the PBR atlases), `renderer.drawSky` (:258) and `relightHand` (:322). `beginEntityShadows` throws `IllegalStateException` by design when its framebuffer is incomplete. No case that throws today was found; the point is that the promise in `EngineController`'s header does not cover them.

A related point for whoever runs it: a failure inside `drawTerrain` calls `deactivate`, and so `LevelRenderer.allChanged()`, from inside `renderSectionLayer`, in the middle of the game's frame (`EngineController` :179, `McHost` :73). By reading, the game survives it (the section list is cleared before it is iterated). It has not been tried.

### 12. A failed start leaks

`Engine`'s constructor makes the `TerrainStreamer` (:49), which allocates the 64 MB upload ring at once, and then the `TerrainRenderer` (:50), whose constructor compiles thirteen programs. If any of them fails, the constructor throws, `EngineController.activate` closes only the device (:150), and the streamer, its mapped buffer and the programs already linked are never closed. The failure is cleared by switching off and on, so each F10 on a driver that rejects a shader leaks the same again. The budget's "left GPU memory allocated" check is not made on this path.

### 13. What the mesher takes from the game

- `RenderRegionCache.createRegion(level, pos)` (:61) is the two-argument form, which returns null for a section with no blocks. The game passes `additionalRenderers.isEmpty()` as a third argument (`SectionRenderDispatcher`, decompiled :445) so that a section with only a mod's extra geometry is still built. The engine reports such a section EMPTY, and the mixin has switched off the game's own call, so that geometry is drawn by nobody.
- `sinkFor` (:170) returns the same `opaque` sink for solid, cutout and cutout-mipped, setting its flags as it is asked. A mod's section renderer that takes two of those consumers and then writes to the first writes with the second's flags. The game's own blocks are not affected: the flags are set immediately before each `renderBatched`.
- :92 means to keep only the surface of a light-giving fluid and one block in four of that. Its test is "the block has a fluid state", so any waterlogged light-giving block (sea pickles, a lantern or glow lichen under water) is dropped whenever there is water above it, and three times in four otherwise.

### 14. Shadow map size changing inside a frame

`view()` is called for the sky, the solid pass and the blended pass, and each call applies the settings (`setShadows`, :182). A size change closes the maps (`TerrainRenderer` :729–741) and leaves `shadowActive` as it was. The solid pass makes them again; the blended pass and the hand do not, and bind `shadowMaps[0].depth` (:1024 and the same lines in `relightForeign` and `drawTranslucentSections`). From the settings screen the change always falls between frames. NeoForge reloads an edited config file on another thread, and the value can change between the solid and the blended pass: a null texture is bound, which throws, and the guard switches the engine off.

### 15. Entity shadows put back the main target

`EntityShadows.draw` ends with `mc.getMainRenderTarget().bindWrite(true)` (:139). `Gl46Device` reads what was really bound and restores that; this path assumes. If another mod has its own framebuffer bound at `renderSectionLayer` HEAD for the solid layer, the rest of the frame goes to the wrong place. `docs/phases/03-lighting-step7` lists "whether the game's graphics state is left exactly as found" as not verified.

### 16. Vanilla shading with a pack loaded

With engine lighting off, `resolve.frag` :113 multiplies by `material.z`, which `gbuffer.frag` :150 wrote as the vertex's occlusion times the normal map's blue channel, and :112 shades by the normal after the normal map has tilted it. Without a pack both are neutral. With one, "shaded exactly as vanilla" (the tooltip, the config comment and the shader's header) is darker and bumpier than vanilla.

### 17. The foreign copy's depth is never cleared

`relightForeign` clears colour attachment 0 of the foreign target (:1278) and not attachment 1. `foreign/light.frag` computes `dFdx`/`dFdy` of position and of depth (:40, :48) before it discards, so at an outline one of the two samples is whatever an earlier frame left there. If that happens to be close to the entity's depth the outline test fails and the pixel is lit by a face direction made from two frames.

### 18. Shadowed Lights takes effect late

`setShadowedLights` (:491) stores the number. Places in the shadow texture are given out only in `gatherLights`, which runs again when a section's lights change or the camera has moved two blocks. Until then the old places stand: set to 0, lights go on reading their last pictures; raised, the new lights have none.

### 19. The video memory budget

`MemoryBudget.isOver` has no caller. The setting is read once, at activation, to size limits that are only displayed. The tooltip says "how much video memory WorldRender may use".

### 20. Upload ring

When an allocation does not fit before the end of the ring, its cost is the skipped tail plus its size (`RingAllocator` :44–51). With the ring empty and the head past the middle, an allocation larger than both the head and the tail costs more than the capacity and is refused, and nothing ever moves the head. `TerrainStreamer.upload` stops at the first refusal, so everything behind it waits too. It needs one mesh of more than 32 MB, which no real section has; the oversize check (`store`, :327) only excludes meshes over 64 MB.

### 21. Mixins

`"required": true` with `"defaultRequire": 1` means a single target that has moved (a NeoForge build that changes `ClientHooks.addAdditionalGeometry`, another mod that overwrites a call site) fails the class transform and the game does not start, with the engine on or off. `docs/architecture/05` §7 describes a registry of applied mixins checked at activation; it does not exist. The declared range `[21.1.228,)` is open-ended.

All targets were checked against the decompiled sources and match (see below). The cancelling injection in `renderSky` returns before the game's sun, moon and stars, so another mod's injection points later in that method are not reached while the engine draws the sky; that is inherent and is described in `docs/architecture/11`. Wrapping `renderClouds` also skips a modded dimension's own cloud renderer, which is called from inside it.

### 22. Comments and texts that no longer hold

- `en_us.json`, `worldrender.options.relightEntities.tooltip`: "They do not cast shadows yet." They do.
- `TerrainRenderer.beginEntityShadows` javadoc: "clears the map". It no longer does.
- `TerrainVertex` header: decoding "lives in `lib/packing.glsl`". There is no such file; it is in `terrain_frame.glsl` and `terrain_vertex.glsl`.
- `TerrainRenderer` :225, `resolve.frag` and `forward.frag` on `uHistory`: "as it stood when the last frame's solid world was finished". `keepHistory` runs after the blended pass and its own javadoc says so.
- `volumetric.frag` :42: "ten steps"; `STEPS` is 18. Its header and `drawVolumetric`'s javadoc say entities block the shafts; the shader does not read the entity map.
- `EntityShadows` `MOST`: "the farthest loaded are left out"; the loop stops at the first 256 in the game's own order.
- `clouds.glsl` :26: "the pattern has a seam there" (see finding 7).

### 23. Tests

- Nothing compares `TerrainFrame` in GLSL with `writeUniforms`. `LightChoosingTest` reads the bytes back at the same offsets the Java wrote them to.
- No test loads a real shader file. `GlslPreprocessorTest` uses strings of its own, so a wrong `#include` path or a missing file in `assets/worldrender/shaders` is found only in the game.
- `FakeDevice`'s textures and buffers record `closed` but using one afterwards does not fail; its framebuffers, programs, samplers and fences do not record it at all. A leak or a use after close in `TerrainRenderer` (resize, a setting changing) passes.
- `TerrainTest` has no case of two results for one section (finding 2) or of a job that throws (finding 3).
- `EngineControllerTest.aFailureWhileRunningSwitchesToVanilla` calls `fail` directly; no test makes a guarded call throw.

### 24. Zero vectors

- `sky.glsl` :62: `normalize(vec3(x, max(y, 0), z))` is of the zero vector for a line of sight straight down.
- `sky.glsl` :391: `normalize(direction - sun * dot(direction, sun))` at the sun's exact middle, during an eclipse of the sun; the `atan` two lines on is then of (0, 0).
- `lighting.glsl` :212: `/ along` when the point lit is exactly where the light is.

Each needs an exact value at a pixel, and would show as one wrong pixel.

## Checked and found correct

**The uniform block.** Every member's std140 offset worked out by hand against every write in `writeUniforms`:

| Member | Offset | Member | Offset |
|---|---|---|---|
| `uViewProjection` | 0 | `uLightPlace[64]` | 560 |
| `uInverseViewProjection` | 64 | `uLightColor[64]` | 1584 |
| `uFogColor`, `uFogParams`, `uDebug` | 128, 144, 160 | `uLightFace` | 2608 |
| `uCameraBlock`, `uCameraFraction` | 176, 192 | `uPreviousViewProjection` | 2672 |
| `uFrustum[6]` | 208 | `uReflection` | 2736 |
| `uCull`, `uPyramid` | 304, 320 | `uEntityShadowMatrix`, `uEntityShadow` | 2752, 2816 |
| `uSunDirection`, `uSunColor` | 336, 352 | `uDepthScale`, `uLightGrid` | 2832, 2848 |
| `uShadowViewProjection[2]` | 368 | `uSky`, `uSkyMore`, `uClouds` | 2864, 2880, 2896 |
| `uShadow`, `uTime`, `uSkyColor`, `uLightInfo` | 496, 512, 528, 544 | `uFarOrigin`, `uFar` (added during the review) | 2912, 2928 |

Total 2944, equal to `UNIFORM_BYTES` in the live file. No mismatch, no overlap, nothing written that is not declared or declared and not written. Integers are written as integers (`uCameraBlock`, `uCull`, `uFarOrigin`). The carried light is written at index `lightCount` ≤ 63.

**Samplers.** Each program's `layout(binding = N)` against the lists it is drawn with: `gbuffer` 0–2; `shadow` 0; `resolve` 0–5, 6, 7, 8, 9, 10, 11; `forward` 0–3, 4, 5, 6, 7, 8, 9, 10, 11, 12; `foreign/copy` 0–3; `foreign/light` 0–3, 5, 6, 7, 8, 11; `volumetric` 0, 6, 7; `clouds`, `copy`, `blit`, both compute shaders 0. All agree. Units 6, 7, 8 and 10 are `sampler2DShadow` everywhere and always bound with the comparison sampler; depth read as plain numbers (the game's depth, the pyramid) always goes through the plain sampler, which overrides the texture's own compare mode. The pyramid is read only with `texelFetch`, so its sampler having no mip filter does not matter.

Declared and not always bound: units 6 and 7 (no shadows), 8 (no light has pictures), 10 (no entity map), 11 (no light grid), and in `foreign/light` unit 10 always. In every case the uniform that guards the read (`uShadow.z`, `uLightColor[i].w`, `uEntityShadow.x`, `uLightGrid.w`, `entityShadowsFall`) is written from the same condition as the binding, in the same call. These are unused, not undefined. `uHistory` and `uBehind` are always bound to textures that exist; `uHistory` is read only when `uReflection.w` says it was written. A light's place in the shadow texture is given to the shader only after its six pictures have been drawn (`placeTerrain >= 0`).

**Resources.** Every texture, framebuffer, buffer, program, sampler and fence `TerrainRenderer` creates is closed once in `close`, `closeGbuffer`, `closeShadowMaps`, `closeCullBuffers` or `closePbrAtlases`, including on resize and on a change of shadow size. Imported textures do not own their GL object and need no closing. Nothing is used before it is first made on any path found.

**Threading.** Meshing jobs touch only the region snapshot, thread-local writers, and per-job sinks and shore maps; they hand over through a concurrent queue. `drawsTerrain` is volatile and is changed before the game is told to rebuild, in both directions. Section changes, chunk events and the mesh listener all run on the render thread.

**Geometry of the shadow passes.** The sun maps' matrix keeps winding (across × up = towards the sun, depth growing away). The six views of a light in `drawLightFaces` and the face choice, axes and depth in `lightShadow` agree. The light grid's texture layout agrees between `sortLightsIntoCells` and `directBlockLight`. Draw-command list offsets and counts agree between `sections.comp`, `drawCulled` and the buffers' sizes. Distance from depth uses `m22` and `m32` correctly.

**Mixins.** Method names, descriptors and call sites of all seven mixins match the decompiled game: `renderLevel`, `renderSectionLayer`, `allChanged`, `setLevel`, `renderSky` (first `skyType()`), the one `renderClouds` call, `renderItemInHand`, the static `renderShadow` call, `createBuffers`, `ViewArea.setDirty`, the three calls in the five-argument `SectionCompiler.compile`, and the three private fields of `TextureAtlas`.

**Settings.** Every key in `WorldRenderConfig` has a control on the screen and is read each frame, or once at activation where its tooltip says so. Every language key the code uses exists.

**GLSL.** No reserved word is used as a name. `discard` in the two passes with several outputs comes before any output is written.

## Not reviewed

- Far terrain: `terrain/FarTerrain.java`, `FarMesher.java`, `FarTerrainSource.java`, `compat/dh/`, `shaders/far/`, the `fogDistance` handler and the Far Terrain setting. They appeared between 10:47 and 10:56.
- `gfx/vk/` (the Vulkan device, probe and shader compiler) and `CrossApiCheck`, beyond confirming that `Gl46Sharing` leaves no texture or buffer bound.
- `DevScreenshots`, `DevDhProbe` (development only, behind system properties), `graph/`, `diag/`, `EngineReport`.
- Anything that needs the game running: how the picture looks, other mods beside the engine (Create, Flywheel, Sable, Veil, Distant Horizons), other drivers than the one it has been run on, performance.
- Whether Veil rebinds its uniform blocks before each use (finding 10) and what graphics state other mods leave at the engine's hooks.
