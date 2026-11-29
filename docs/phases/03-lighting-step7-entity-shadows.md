# Phase 3, step 7: entities cast shadows of their true shapes

Status: built and run on an RTX 5090 with the reference pack, overnight, at the project owner's instruction to keep going without input. Judged from one developer capture (854×480, armour stands, afternoon sun). **Not yet seen by the project owner.**

The owner was offered bounding-box shadows as a quick answer and chose true shapes.

## How it works

The plan had been to patch the game's entity shaders so entities could be drawn into the engine's buffers, which collides with Veil rewriting the same shaders (research item R-9.1). Reading the game's sources showed that is not needed for shadows: the game's entity render types draw into whatever framebuffer is bound (`RenderStateShard.MAIN_TARGET` binds nothing). So the entities are simply drawn a second time by the game's own renderers and shaders, from the sun's point of view, into a depth map of the engine's.

| Area | Where | Notes |
|---|---|---|
| The map | `TerrainRenderer.entityMap`, `beginEntityShadows` | A third shadow map, the same size as the terrain's, covering 32 blocks round the camera. Cleared and redrawn every frame: entities move, which is why they are not in the terrain's maps, which are drawn only when terrain changes |
| Drawing into it | `integration.EntityShadows` | Before the engine's own passes: the game's projection is set to the map's view, the map's framebuffer bound, and every entity within reach drawn through `EntityRenderDispatcher.render`, the player included (so the player has a shadow in first person). The game's round patch is switched off for this drawing. The view, framebuffer and viewport are put back after. At most 256 entities |
| If it fails | same | If any entity throws while being drawn this way, entity shadows are switched off for the session and it is logged once |
| Reading it | `sunArrives` in `lib/lighting.glsl` | Terrain, water and glass multiply the sun's light by what the entity map lets through, with the same filter as the terrain's maps. The pass that relights entities does not read it: an entity read against its own depth would shade itself in patches |
| Device | `GfxDevice.nativeHandle` | A framebuffer's identifier, for the game's code to bind; texture unit 10 joined the saved units |
| Setting | `entityShadows` | On the video settings screen. Frame uniforms are 2,832 bytes |

R-9.1 is therefore not in the way of entity shadows. It still stands for giving entities real materials.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| No GL errors, nothing thrown | Dev client log | None; entity shadows stayed on |
| Shadows have the entities' shapes | The sunlight layer, armour stands in afternoon sun | The stands' poles and arms are cast on the floor beside the wall's shadow |
| The game's picture is undisturbed | Finished picture and the vanilla picture after it | Both normal |

**Not verified:**

- **Cost.** In the capture the engine's world pass took 1.20 ms and vanilla's 1.14 ms in the same scene, so entity shadows cost little there; but that scene is slow for both (it has gathered test entities over many runs), the map is cleared at 4096² every frame, and nothing was measured with many animals or at 3840×2160.
- Living, moving entities; the player's own shadow; mods' entities; entities with see-through or glowing layers; name tags (which are drawn with the entity and will cast a shadow too).
- The edge of the map at 32 blocks; entity shadows on water and glass.
- Whether the game's graphics state is left exactly as found in every case. The capture shows no fault, which is not the same.

## Known gaps

- **The game's round patches are still drawn** under entities as well, unless the game's own Entity Shadows setting is turned off.
- **Entities do not shade one another or themselves**, and block entities (chests, signs) cast nothing.
- **Light sources' shadows do not include entities**; only the sun's and moon's do.
- With the game's Fabulous graphics some entity layers draw into targets of their own and would not reach the map.
