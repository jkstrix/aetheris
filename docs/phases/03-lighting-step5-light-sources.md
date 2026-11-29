# Phase 3, step 5: light sources and their shadows

Status: built and run on an RTX 5090 with the reference pack, overnight, at the project owner's instruction to keep going without input. Judged from developer captures (854×480) and one measurement against vanilla. **Not yet seen by the project owner.**

Before this step torches, lanterns and the like were not lights to the engine: it used the game's block-light level, a brightness for each block with no direction.

## How it works

The game's block-light level stays the measure of **how much** light arrives at a place. The game has already worked out how light spreads round corners and is stopped by walls, and the picture's levels were balanced to it and approved by the owner as the baseline. What the game does not have is **where the light comes from**, and that is what this step adds.

| Area | Where | Notes |
|---|---|---|
| Finding lights | `integration.terrain.McTerrainSource` | While a section is meshed, every block that gives light is recorded: its place, its light level (how far it reaches, 1 to 15 blocks) and a colour. Fluids are left out (a lava lake is thousands of lights). At most 64 a section |
| Colour | `McTerrainSource.lightColour` | The game has no colour for a light, so it goes by the block's name: soul fire blue, redstone red, sea lanterns and end rods cool, amethyst and portals purple, fire warm; anything else plain |
| Keeping them | `SectionMesh.lights`, `TerrainStreamer.forEachLightNear` | By section, replaced with the section's mesh |
| Choosing | `TerrainRenderer.gatherLights` | The 63 nearest within 48 blocks, chosen again when a section's lights change or the camera moves two blocks. Sent in the frame's uniforms (2,672 bytes now) |
| Lighting | `lib/lighting.glsl`, `directBlockLight` | Each light the game's light level agrees could be lighting a place is weighed by nearness; the surface is lit by how it faces them (0.35 turned away to 1.45 facing, the same as vanilla on average), tinted by their colours, and given their highlights. Where no light source accounts for the game's light, it stays undirected |
| Carried lights | `WorldRenderClient.heldLight`, `TerrainRenderer.setHeldLight` | A light-giving block in either hand lights what is round the camera. It is not in the game's light levels, so it is simply added. Seen only |
| Shadows | `TerrainRenderer.drawLightShadows`, `lightShadow` in `lib/lighting.glsl` | The nearest lights (4 by default, 0 to 8) each have six square shadow pictures, one along each axis, 512 texels across, all in one 3072×4096 depth texture (50 MB). A light keeps its place in the texture while it stays among the nearest. Pictures are drawn again when any terrain changes, one light a frame at most. A shadow takes a light's direct part and highlight and leaves the part the game's light level measures as having bounced about |
| Device | `GfxDevice.setRegion` | Drawing and depth clears can be limited to a rectangle of a framebuffer; texture unit 8 joined the saved units |
| Settings | `lightSources`, `heldLights`, `lightShadows` (0 to 8) | On the video settings screen under Lighting |
| Layer viewer | F8, "light sources' shadows" | White where the nearest shadowed light reaches, black in its shadow, grey out of its reach |
| Dev capture | `-PdevLights` | A torch, a soul lantern, a redstone torch and a post on the showcase's floor |

## Decisions by the project owner

- Light-source shadows use shadow maps on the OpenGL path whenever ray tracing is off.
- "If ray tracing is on we give it the full beans": with ray tracing on, the limits here (63 lights, 8 shadowed, terrain only) are not to apply. Nothing of that is built; it belongs to the Vulkan track.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None |
| Lights are found and used | Log at the capture | 4 in use with three placed and one in the hand |
| Levels are kept | `tools/levels.ps1`, showcase at midnight with the lights placed | Engine 1.04 to 1.05 of vanilla's mean; darkest tenth 1.09 to 1.13; brightest tenth 0.97 to 0.99 |
| Shadows fall where they should | The layer viewer, torch beside a two-block post | The floor towards the torch and the post's near face are lit; the post's far face and what lies behind it from the torch are dark |

**Not verified:**

- **How it looks in play.** In the one finished-picture capture the effect on the floor is subtle and the post's shadow could not be picked out by eye; only the layer viewer shows it. Whether the directed light and its shadows are strong enough to be worth having is for the owner to judge.
- Colours of lights (the soul lantern and redstone torch were out of the capture's view).
- The carried light: that it follows the hand, its strength, its look on walls.
- Many lights (a torch-lit base), lights coming and going as the camera moves, and the hitch, if any, when shadow pictures are redrawn.
- Cost with many lights at 3840×2160: every lit pixel goes through up to 64 lights. Measured only with 4 (resolve stage 0.014 ms GPU at 854×480).
- Seams between a light's six pictures; shadow acne or detached shadows at other distances.

## Known gaps

- **Lava and other fluids are not light sources**; they light by the game's light levels as before.
- **Entities and the hand are not lit by light sources' direction** (their relighting pass does not use them) and cast no shadows.
- **Flight Goggles Compat's coloured lamps are not read yet.** They are Veil lights, and Veil is not in the development environment; the design is in `docs/architecture/07-flight-goggles-compat-lighting.md`.
- **A carried light casts no shadows**, and changes nothing in the game (mobs spawn, crops grow as if it were not there). The half that changes real light levels needs the server helper (research item R-L.1).
- **The 64-light limit is a loop over every light for every pixel.** Sorting lights into a grid, so a pixel looks only at those near it, is the way to lift the limit.
- A shadow never makes a place darker than 0.35 of the game's light there: shadows from lights are soft in depth, not black.
