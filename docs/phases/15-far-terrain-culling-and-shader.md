# Far terrain: where its time goes, faces turned away, nearest first, an occlusion test and a shader without discard

Date: 2026-11-30. Open items FR1 ("Hi-Z occlusion culling of patches") and FR5 ("A cheaper patch shader without
discard"), `docs/open-items.md`, on branch `opt-d`, merged with `main` at `a989bc3` (which added the "structures" stage
and the whole-frame ledger) and reconciled. Built, unit-tested, every far shader compiled in the tests with shaderc in
every form it is built in. **Nothing here has run on a graphics card or in the game.** Counts below are counted on the
CPU, on the made-up world (`DevFarSource`); times are estimated. See "Counted, and estimated", "Not verified, plainly"
and "To check on the card".

The target: on the card, at 3840×2160 with DLSS at quality (2560×1440 drawn), over a lake at midday, 12 chunks of the
game's terrain, the "far" stage read 0.075 ms CPU and 0.49 ms GPU every frame, drawing about 176 patches in 19 to 23
calls, about 3.2 million triangles, of 501 wanted.

## Where the time went

Before choosing what to build I counted where the work goes. `FarCullMeasurements` (below) draws far terrain through the
fake device exactly as the renderer draws it, reads back every command, quad and patch it sent, and draws them again with
a small rasteriser on the CPU at 2560×1440, with far/terrain.frag's own rules for what it leaves out; the game's terrain
is stood in for by the made-up world's ground at level 0 in the 12 chunks round the camera. From a camera 6.6 blocks
over the deepest lake within 600 blocks of the middle, four directions of view (yaw 20, 110, 200 and 290 degrees), on
the code as it was (`0e603b4`):

| View | Patches | Calls | Triangles | Quads turned away | Off the screen | Cover no pixel's centre | Wholly in the game's chunks |
|---|---|---|---|---|---|---|---|
| 20° | 166 | 14 | 1,279,276 | 41.6% | 14.2% | 10.6% | 1.5% |
| 110° | 162 | 14 | 1,153,008 | 29.2% | 14.3% | 10.5% | 2.4% |
| 200° | 169 | 14 | 1,484,736 | 35.9% | 11.3% | 13.7% | 1.5% |
| 290° | 164 | 14 | 1,510,216 | 42.5% | 9.2% | 12.0% | 1.2% |

| View | Far terrain's pixels | Fragments rasterised | 2×2 blocks rasterised | Passing the depth test when drawn | 2×2 blocks passing |
|---|---|---|---|---|---|
| 20° | 1,487,688 (40%) | 33,480,821 | 9,210,781 | 7,741,938 | 2,041,371 |
| 110° | 1,478,320 (40%) | 33,123,012 | 9,173,984 | 9,269,511 | 2,441,389 |
| 200° | 563,017 (15%) | 34,820,074 | 9,647,348 | 2,174,663 | 573,797 |
| 290° | 1,611,965 (44%) | 41,512,867 | 11,374,770 | 10,776,787 | 2,837,580 |

What the counts say:

- **Geometry.** A third and more of the triangles sent face away from the camera: from an eye a few blocks over a lake,
  the tops of every hill higher than the eye, and the far sides of everything in the patches straight ahead. The test
  of a patch's faces as a whole (`facesSeen`) cannot leave them out. Another tenth or more are on the screen but cover
  no pixel's centre (the tops of far hills seen almost edge on are slivers). The real world sent 3.2 million triangles to
  the made-up world's 1.2 to 1.5 million, so it has more of all of these.
- **Fragments.** Where far terrain is, the line of sight passes over many hills before it meets one: about 22 fragments
  are rasterised for each pixel far terrain shows. Drawn in the order the renderer drew them, 2.2 to 10.8 million of them
  still pass the depth test when they arrive; drawn strictly nearest first, 2.2 to 7.4 million. Each passing fragment runs
  the whole shader and writes five layers of the G-buffer.
- **Discard.** far/terrain.frag may discard (the game's chunks, curtains, the bands between levels, the dissolve at the
  end). A shader that may discard cannot have its depth written before it has run, and the driver may then test depth
  after it too. Where that happens every rasterised fragment is shaded, about 9 to 11 million blocks of 2×2 here against
  0.6 to 2.8 million with the test before the shader: four to six times the fragment work. Whether NVIDIA's driver does
  this for this shader is not documented and cannot be found without the card.
- **Patches hidden whole** (the occlusion test's reach, at patch size): against the game's terrain alone 0.0 to 1.7% of
  the triangles; against the whole frame 0.5 to 7.2%. Over a lake little is hidden whole. From the ground in a valley
  (below) it is 10 to 62%.
- **Under the game's terrain:** quads wholly in the game's chunks are 1.2 to 2.4%. Not worth a test of its own.
- **Calls:** 14 here, 19 to 23 on the card: multi-draw calls, each a few microseconds of CPU and nothing to speak of on the
  GPU.

How I split the 0.49 ms, estimated and not measured: **about two fifths geometry** (some 6.4 million vertices at the real
world's 1.6 million quads, each writing about thirty numbers for the fragment shader, and 3.2 million triangles put
together and set up, mostly small, a third of them turned away); **about three fifths fragments** (shading and five
layers written for the fragments that pass the depth test, and possibly for every fragment rasterised if the discard
puts the test after the shader, which would make it the larger part by far); **draw calls under 2%** on the GPU. The
split between the two big parts is the least certain figure here: the card's own answer is the switches below.

## What was built

| Part | Where | What it does |
|---|---|---|
| Faces turned away left out | `far/render/FarFaces.java`, `FarTerrainRenderer.commands` | Within each face of a patch the mesher writes the quads in the order of their planes (tops and undersides by height, sides line by line). A table made on the meshing worker keeps where each plane begins; each frame, for each face, the quads that may face the camera are a run at the start or the end of the face's quads, found by halving. A quad is left out only if it is turned away by more than a block (water's top is drawn a ninth lower; view bobbing moves the eye a little). The GPU would have dropped every one of them: the picture is the same. |
| Nearest first, a call for each shader | `far/quad.glsl` (`farQuad`), `FarTerrainRenderer` (`NEAREST_FIRST`, `drawList`) | Up to four of the arena's 32 MB buffers are bound to one call (storage blocks 3, 6, 7, 8); each patch says which holds its quads (`FarPatch.cells.w`). So the view is drawn strictly nearest first in one call for each shader (those that may leave fragments out first), where it was a call for each buffer in each 192 blocks of distance. With more than four buffers, a group of four at a time. |
| FR5: a shader without discard | `far/terrain.frag` built with `FAR_WHOLE`; `FarTerrainRenderer.mayDiscard` | For a patch none of whose fragments can be left out, by a margin (no curtains drawn, wholly beyond the reach of the cover, wholly arrived and nearer than where a coarser patch takes over, clear of the band where finer patches take over or with none, nearer than the dissolve): the same shader with no discard and `layout(early_fragment_tests)`, so its depth test is made before it runs. Every fragment it keeps is written as the other would write it. |
| FR1: occlusion test in two passes | `far/cull.comp`, `FarTerrainRenderer.drawFirst` / `drawSecond`, `TerrainRenderer.drawFarFirst` | As the game's terrain is culled (cull/sections.comp): the first pass, just after the game's terrain's first pass and before the depth pyramid is built, draws the patches seen last frame; the pyramid then holds them too; the second pass, after the game's terrain's second, tests every patch in view against the pyramid, draws those seen that the first did not, and records what was seen. Each patch is tested as two parts, its own faces in its box and its curtains in theirs (they hang to the bottom of the world). One compute invocation a patch writes all its commands, each to be drawn or not (instance count 1 or 0); the draws read them. A patch has a place of its own in what was seen last frame, given when it is first drawn and freed when it is let go of. |
| The occlusion test's arithmetic | `far/cull.comp` `hidden` | cull/sections.comp's, with the box grown by a block and 0.4% of its farthest distance (quads are drawn a fifth of a pixel larger, water's top is lower, and far out depth and this sum are a block or two uncertain), and its outline a texel of the pyramid's largest level wider all round. |
| Overlay | `FarTerrainRenderer.describe` | The far terrain line now says `N drawn in C calls, T triangles (W patches with nothing left out of them; X triangles turned away not sent); occlusion test: P patches hidden, L triangles left out, D drawn (F patches, G triangles by the first pass)`. The occlusion figures come back from the GPU a frame or more late. |
| Timing | `TerrainRenderer` | A stage of its own, **"far first"**, for the first pass; "far" is now the second pass (and the whole of far terrain when there is no pyramid). |
| Switches, to compare on the card | `-Daetheris.farNoOcclusion`, `-Daetheris.farAllFaces`, `-Daetheris.farNeverWhole` (or the dev remote's `prop`) | Each puts one saving back: no occlusion test (the second pass draws everything in view), every face sent, every patch drawn with the shader that may discard. |
| Arena | `terrain/GeometryArena.java` | `bufferOrNull`, `numberLimit`: the buffer of a number, for binding a group. |

Far terrain off: none of it runs (the far renderer's `drawing()` is false; nothing is chosen, dispatched or drawn). The far
shadow map is drawn as before (the same faces, whole, now grouped by buffers rather than by distance); far terrain in the
ray scene, water, the fade between levels and the join with the game's terrain are untouched.

## Counted, and estimated

**Counted** (made-up world, `FarCullMeasurements`, the same lake and views, after against before):

| View | Triangles sent | Calls (no pyramid) | Passing the depth test when drawn | 2×2 blocks passing | Hidden whole: game's terrain / whole frame (triangles) |
|---|---|---|---|---|---|
| 20° | 1,279,276 → 768,526 (−40%) | 14 → 2 | 7,741,938 → 5,701,303 (−26%) | 2,041,371 → 1,518,962 | 0.6% / 6.6% |
| 110° | 1,153,008 → 830,652 (−28%) | 14 → 2 | 9,269,511 → 6,026,386 (−35%) | 2,441,389 → 1,621,217 | 0.1% / 0.7% |
| 200° | 1,484,736 → 978,886 (−34%) | 14 → 2 | 2,174,663 → 2,179,167 (0%) | 573,797 → 575,758 | 1.8% / 1.8% |
| 290° | 1,510,216 → 891,472 (−41%) | 14 → 2 | 10,776,787 → 5,744,733 (−47%) | 2,837,580 → 1,531,411 | 0.8% / 1.2% |

- The pixels far terrain shows, and the fragments rasterised, are the same before and after (1,487,688 and 33,480,821 at
  20°, and so on): only triangles turned away were left out.
- Patches drawn with the shader without discard: 19 to 23 of 162 to 169, 9.5 to 14% of the triangles, but **only 1.2 to
  1.9% of the fragments rasterised**. Almost every fragment is in a patch near a band, the cover or the dissolve. FR5 is
  built as asked, and over a lake it does little.
- From the ground in a valley (the ground 200 blocks round standing 43 blocks higher on average), after: 0.96 to 1.09
  million triangles sent while far terrain shows in 146 to 141,933 pixels (0.0 to 3.9% of the screen), and the occlusion
  test leaves out 21.7%, 62.4%, 26.6% and 9.6% of the triangles in the four views (24 to 93 patches). Before is not
  counted for the valley (the harness gained it after the change; `aetheris.farAllFaces` gives the triangles as they were).
- With the pyramid: 2 to 4 calls (a call a pass for each shader in use) where there were 19 to 23, and two compute dispatches of about 170 invocations.
- The occlusion counts are those of the Java copy of the test (`PyramidMirror`) on the CPU's depth, not of the GPU.

**Estimated** (not measured): turned-away triangles −28 to −41% of the geometry part, so about 0.05 to 0.08 ms if that
part is two fifths of 0.49 ms; nearest first −26 to −47% of the fragments passing in three views of four, about 0.03 to
0.06 ms if the depth test is made before the shader; the occlusion test 0.01 to 0.02 ms over a lake and much more in hilly
ground; the shader without discard close to nothing over a lake. Over the lake that is 0.49 ms to **about 0.35 to 0.40 ms**,
to be read on the card. The two compute dispatches and their barriers cost a few microseconds each; the first pass costs
a timer pair of its own. CPU: choosing is as before plus the halving (a few steps a face); 19 to 23 calls become 4.

## Not built, and why

- **Quads covering no pixel's centre left out in the vertex shader** (14 to 29% of what is sent now). Each vertex would
  have to work out all four corners of its quad to know, four times the vertex shader's arithmetic, against saving the
  setup of triangles that make no fragment. Whether that wins depends on where the card's time goes; the first card
  reading decides. Left as the next candidate.
- **A depth pre-pass** for the patches that may discard: it would make the fragments shaded exactly those that show, but
  doubles the geometry, which is a large part already. Worth building only if the card shows the depth test is made
  after the discarding shader: the check list says how to see it.
- **Quads under the game's terrain left out** (1.2 to 3% of the quads): too few.
- **Finer boxes than a patch** for the occlusion test: patches are 64 to 256 blocks wide and their boxes reach their
  highest point; sub-patch boxes would need the quads of each face sorted again by place. In the valley the test already
  leaves out up to 62%; over the lake the boxes cross the sky line.
- **Off the screen within a patch** (15 to 24% of what is sent now): the clipper drops them after the vertex shader.

## Tests

- `far/render/FarFacesTest` (3): on made-up patches at levels 0 to 3 every face's quads are in the order of their planes;
  from 360 cameras round and inside patches, low and high, on and off blocks' edges, every quad left out is turned away by
  more than the block to spare, and a good share is left out; a table of nothing keeps faces whole; the curtains' top.
- `far/render/FarOcclusionTest` (3): every texel of every level of the pyramid (odd and even sizes) is as far as every
  pixel it stands for; over 18,000 random boxes, views and made-up frames, a box called hidden never has a pixel under
  its outline (a fifth of a pixel wider) showing anything as far as its nearest point; boxes behind a wall are hidden, and
  boxes in front of it, within its margin, over the sky or reaching behind the camera are not.
- `far/render/FarShadersTest` (4): the game's culling shaders, and every far shader in every form (far/terrain.frag with
  and without `FAR_WHOLE`, far/cull.comp in both passes, the vertex shaders, the shadow map's), compile for OpenGL with
  shaderc; the whole form has no discard and asks for its depth test first, the other keeps all six; the occlusion
  test's numbers and layouts are the Java side's (`PyramidMirror`, `CULL_BYTES`, the buffers' bindings).
- `far/render/FarDrawingTest` (4), over the fake device with the made-up world and the game's chunks round the camera:
  without a pyramid a call for each shader, the discarding first, each patch's commands together and its curtains apart,
  nearest first, and the triangles said are those sent; every patch given the shader without discard has nothing left out
  of it by the shader's own rules (`FarCullMeasurements.kept`) at thousands of places and pixels; with one, both passes
  choose from the same commands into lists of their own, the boxes hold every quad of their part, each patch has a place
  of its own, the second pass reads the pyramid; a second pass with no first draws everything; the far shadow map is drawn;
  far terrain off draws and tests nothing; nothing far terrain made is left behind; each switch puts its saving back.
- `testing/FakeDevice`: draws record their program and storage buffers; compute dispatches are recorded.
- `far/render/FarCullMeasurements` (measurement, on request): `AETHERIS_MEASURE=1 ./gradlew test --tests
  "com.comedymonkey.aetheris.far.render.FarCullMeasurements"`.

Whole suite after merging `main`: 773 tests, 0 failed, 8 skipped (the measurements, which run on request).

## Risks

1. **Order with the game's terrain.** Far terrain's first pass is now drawn before the game's terrain's second pass. The
   two lie over one another only in a chunk the game drew in the last 0.3 s (the cover's rule), where both are drawn; at
   exactly equal depth a section newly in view now wins over far terrain where far terrain won before. Nowhere else.
2. **The game's terrain's second pass tests against far terrain's depth too.** Exact (depth only ever comes nearer), and
   it leaves out sections hidden behind far terrain in chunks still loading; what the game's terrain recorded as seen
   changes with it.
3. **Storage blocks.** Far terrain's vertex shaders read five storage blocks (four of quads, one of patches). OpenGL
   promises none in the vertex stage; NVIDIA gives 16. Not checked at start.
4. **Two forms of one shader.** GLSL does not promise that two programs work out the same sums to the bit. The outputs are
   eight-bit; a patch changing form as the camera moves could at most change a pixel's colour by a step, and is not
   expected to.
5. **What was seen, for patches leaving the view.** Their record stays as it was; coming back into view such a patch is
   drawn by the first pass for a frame without the test. Cost only.
6. **The test's margins** were reasoned and tried on the CPU with made-up pyramids, not on the card.
7. **The timings' meaning changed.** "far" is the second pass when there is a pyramid; compare the old "far" with
   "far first" plus "far".
8. **More than four arena buffers** (a reach much beyond 96 chunks): a call per group of four, nearest first within each.

## Not verified, plainly

- Nothing has run on a card. The compute shader and the new vertex fetch have been compiled, not run. In particular: that
  the draws read the instance counts the compute pass wrote (the device's barrier after a dispatch is all bits, as for the
  game's terrain's culling); that `early_fragment_tests` takes; that five storage blocks bind in the vertex stage.
- The split of the 0.49 ms and every time in this note are estimates. The counts are of the made-up world, which sends
  fewer triangles than the owner's world.
- The picture being unchanged rests on reasoning and on the tests: faces left out are turned away by more than a block;
  a patch left out is behind depth drawn this frame over the whole of its grown outline; the form without discard is
  given only patches the shader's own rules leave nothing out of. Not compared on the card.

## To check on the card

1. **Start.** Far terrain on, 3840×2160, DLSS at quality, 12 chunks, over a lake at midday. No OpenGL error in the log.
   The far terrain line (`report` in the dev remote, or the overlay) reads `N drawn in C calls, T triangles (W patches
   with nothing left out of them; X triangles turned away not sent); occlusion test: P patches hidden, L triangles left
   out, D drawn (F patches, G triangles by the first pass)`. Expect C to be 2 to 4 where there were 19 to 23, T well under 3.2
   million (about two thirds of it), X about a third of what T was, P small over a lake.
2. **The same picture.** `/tick freeze`; Ray Tracing, DLSS, Temporal Upscaler, Jitter, Motion Blur and Auto Exposure off
   (each makes frames differ by itself). Two screenshots in a row (`shot a1`, `shot a2`): the same. Then in the dev remote
   `prop aetheris.farNoOcclusion true`, `prop aetheris.farAllFaces true`, `prop aetheris.farNeverWhole true`, and
   `shot b`: the same as `a1`, pixel for pixel (a difference picture all black), over the lake, at the bands between levels
   (384 and 768 blocks), at the dissolve near the reach, and where far terrain meets the game's.
3. **Nothing pops.** Turn quickly, fly fast along a valley and over a crest, look up and down: no patch missing for a
   frame on the horizon, at the screen's edges, or appearing late behind a hill crest.
4. **Frame time over the lake.** The stages "far first" and "far" in ms CPU / GPU, against "far" 0.075 / 0.49 before. Then
   each switch alone, set and cleared in the same place, to attribute the savings: `aetheris.farAllFaces` (faces turned
   away), `aetheris.farNoOcclusion` (the occlusion test, and its passes' own cost), `aetheris.farNeverWhole` (the shader
   without discard).
5. **The depth test and discard.** From the ground in a valley looking at a near hillside that hides almost all far
   terrain: the far stages' GPU time, with `aetheris.farNoOcclusion true`. If it stays near the lake's figure while far
   terrain shows in almost no pixels, its fragments are being shaded before the depth test throws them out (the discarding
   shader tests late), and a depth pre-pass for the discarding patches is the next thing to build; if it falls to a small
   part of it, the depth test is made first and geometry is what is left. With the test on, the line should show many
   patches hidden there.
6. **Untouched.** The far shadow map (Traced Far Terrain off: far terrain's shadows as before), Traced Far Terrain on
   (mountains' shadows and their reflection in the lake), water far and near, the fade where far meets near.
7. **Switching.** Far terrain off and on, F10 off and on, render distance changed: no error, and no "left GPU memory
   allocated" at close.

## Addendum, the same day: the card said none of it saved anything; curtains

On the card (RTX 5090), native 3840×2160 over the lake, three alternations: new "far first" + "far" 0.526, 0.505, 0.501
ms GPU against the old path (all three switches set) 0.514, 0.505, 0.507; CPU 0.19 against 0.11 to 0.13; in a valley 0.376
against 0.339; at DLSS quality 0.393 against 0.388. Picture the same (stills agree, no holes turning at 120°/s or after a
teleport). Old path: horizon 0.486, straight up 0.001, **straight down from 125 blocks 0.456**, 45° down from 300 blocks
0.967; the horizon at DLSS quality about the same as native. So the time is in none of what was cut (triangles turned
away, calls, hidden patches), and barely follows the number of pixels. My split above (two fifths geometry, three fifths
fragments) was wrong for this card.

**What the code says about straight down.** A patch near the game's terrain (nearer than the cover reaches, 240 blocks
at 12 chunks) was tested against the view with its box reaching to y −4096, because its curtains hang that far: the
whole cut face of the ground "down to the bottom of the world" (FarMesher.CURTAIN_FOOT, 4,095 blocks down). Looking
straight down, the view reaches 1,600 blocks below the camera and some 2,000 across at that depth, so every such patch
not wholly under the game's chunks is drawn, whole: on the made-up world 47 patches, 334,390 triangles, of which 93% are
off the screen; and about 10,000 curtains, walls 4,100 blocks high along every chunk edge of those patches, each crossing
the far plane. Counted (`FarCullMeasurements`, now also from 125 and 300 blocks up, and curtains, water and the rest
apart): curtains are 1.5 to 2% of the quads but **86 to 99.7% of far terrain's fragments**: 29 to 36 million of 33 to
42 million over the lake, **54.6 million of 54.75 million looking straight down**, where far terrain shows in no pixel at
all. None of the savings above touched them: they are never turned away, and their box to y −4096 is never hidden. The
shader throws almost all of them away fragment by fragment: a curtain shows only where its chunk is far terrain's and the
chunk it faces is the game's.

Why the time barely follows the pixels I cannot say from the code. The counts make curtains the suspect. Things about
them that cost by the triangle and not by the pixel: each crosses the far plane (clipped), and each spans thousands of
the rasteriser's tiles. The switches below are to find out on the card.

**Built.**
- **Curtains only along lines where a chunk is cut** (on by default; `aetheris.farAllCurtains` sends them all as before).
  The mesher writes curtains face by face and line by line; `FarFaces.table` keeps where each line begins; each frame a
  line is sent only if somewhere along it (a chunk more at each end) the chunk it stands in is not the game's and the
  chunk it faces is, the shader's own test of the same bits (`FarTerrainRenderer.cutAlong`). Exact: a line left out
  could show no fragment. Counted over the lake: curtain quads 6,675 → 695; **far fragments rasterised 33.5 → 12.8
  million** (view 20°), 33.1 → 13.7, 34.8 → 12.6, 41.5 → 13.3; straight down 54.75 → 14.3 million; the pixels far
  terrain shows identical in every view.
- **Switches, one cause each, each changing nothing unless set** (`prop aetheris.<name> true` in the dev remote): see the
  list under `FarTerrainRenderer.switches`. `farNoCurtains`, `farShortCurtains` (curtains and their boxes end at the
  world's floor, given from the game; with it as well, straight down 14.3 → 7.2 million fragments, the horizon hardly
  changes; picture unchanged from above a solid floor, so a switch for now), `farVerticesOnly`, `farEmptyCommands`,
  `farPlainFragments`, `farSkipNear`, `farNoWater`, `farHalf`, `farOneCommand`, `farAllCurtains`, and the three of before.
- **A report line of its own**: `far drawn: P patches, C commands in K calls, T triangles sent, X turned away not sent,
  Y of curtains not cut not sent, H patches hidden by the occlusion test (L triangles left out)[; switches set: ...]`.

Tests: `FarFacesTest` checks every curtain lies on the line the table gives it; `FarDrawingTest` (+2) checks that every
curtain left out would have shown nothing by the shader's test (at random places, a fiftieth past each end) and that
those along the cut are sent, and that each switch does its one thing and nothing reaches the shaders unless set;
`FarShadersTest` checks `FarPatch` (now 64 bytes, a fourth member for the switches and the curtains' foot) and the
switches' numbers in the shaders. Whole suite after merging main at c336c18: 813 tests, 0 failed, 10 skipped (the measurements).

**A crash on the card, and its cure.** That version crashed twelve seconds after the world loaded (NullPointerException:
`list.cullBytes` is null, in `choose`, from `drawFirst`). The first frame with far terrain to draw had chosen no patch:
the first patches to arrive lay under the game's chunks, or none was in view. `DrawList.reserve(0, 0)` returned before
making anything, so the list's buffers did not exist when its header was written. The first version had the same flaw and
was lucky. `reserve` now always makes the buffers the first time. Found while reading for it: since curtains are sent only
along lines that are cut, a patch's curtains can be a command for each run of lines; the list made room for seven
commands a patch, which a patch of a coarse level near the camera can pass. It now makes room for six and one a line of
curtains. `FarRealOrderTest` plays the game's order: frames with no patches; tiles arriving a few a frame; the first
frames with far terrain looking where none is; the first and second passes, and frames without a pyramid; the game's
chunks in stripes, arriving, going and coming back; the far shadow map; the switches flipped in turn. On the code before
the cure it fails with the card's exception, and with the overflow (an IndexOutOfBoundsException). Whole suite after
merging `main` at `b1fba70`: 850 tests, 0 failed, 14 skipped (the measurements).

## Third round: what the card said, what was kept, what was removed

Measured by the coordinator at 079aaf4, native 3840×2160, GPU ms of "far first" + "far":

| View | Default (then) | Old path | Notes |
|---|---|---|---|
| Straight down from 125 blocks | 0.332 | 0.460 | farAllCurtains 0.661, farNoCurtains 0.269, farShortCurtains 0.255 |
| Horizon over the lake | 0.678 to 0.713 | 0.527 | farVerticesOnly 0.423, farPlainFragments 0.571, farEmptyCommands 0.008, farHalf 0.465 |
| Valley at ground level | 0.486 | 0.351 | |

CPU was 0.18 to 0.21 against the old 0.11 to 0.13.

What I read from it:
- **Curtains** were the cost looking down; sending only the cut lines is a real gain.
- **At the horizon** the cost is vertex work: every vertex thrown outside the view still costs 0.42. Fragments are the
  other 0.15 to 0.3. Commands cost nothing (0.008 with every command drawn no times).
- **The second version drew slower than the old one** for fewer triangles. Faces turned away were 14% of the real
  world's triangles, not the 29 to 42% of the made-up world.
- **`farOneCommand`'s 4.19 ms** was my switch's fault. It sent every patch's curtains, 4,100 blocks tall, at every
  distance, where they had only ever been sent near the game's terrain. It was not a measure of commands.

**Kept, on by default:**
- curtains only along cut lines (`farAllCurtains` undoes it);
- faces turned away not sent (`farAllFaces`); it costs nothing on the GPU;
- the shader without discard for patches that can leave nothing out (`farNeverWhole`);
- nearest first within each buffer;
- the `far drawn:` line, the tests, the crash fixes.

**Removed or turned off:**
- **Up to four buffers of quads bound to one call, chosen in the vertex shader by each patch.** This was the one change
  that touched every vertex. A choice among four storage buffers is likely compiled as four loads, or off the driver's
  fast path. A call binds one buffer again, as before. With three buffers in use: three calls for each shader, where
  there had been 19 to 23.
- **The occlusion test** is off unless `farOcclusion` is set. Over the lake it hid nothing. In the valley the branch was
  slower than the old path. That figure includes the slower vertex fetch above, so it does not say what the test itself
  costs or saves there. It has its compute passes, its split into two passes and its CPU. With it off, its code runs not
  at all; turned on, it works as before (tested).
- **The 64-byte FarPatch** is 48 bytes again: the switches ride in the level's word (`origin.w` from bit 8), and the
  curtains' foot in `fade.w`.

**New, on by default: the lean hand-over** (`far/terrain.vert` and `.frag` with FAR_LEAN; `farFullVertices` gives the full
form of before).
- The vertex shader hands over the place, where on the quad, where in the patch, the quad's four words unchanged, and the
  patch's number: 12 numbers a vertex where there were 32. It reads only the patch's origin.
- The fragment shader takes the quad apart and reads the patch's fading numbers itself, with the very same sums: a test
  checks that every line of the vertex shader's taking apart is in the fragment shader's `takeApart`. So the picture is
  the same.
- Fragments pay a few unpackings and one read of the patch (32 bytes, the same for the whole quad).

**Level of detail.** At 2560×1440 with a 70° view, a pixel is 0.00097 blocks per block of distance. A level-0 column (one
block) is 2.7 pixels wide at 384 blocks, a level-1 column 5.3 to 2.7 pixels from 384 to 768, a level-2 column 5.3 to 2.7
from 768 to 1,536. Choosing each patch's level by its size on the screen (a column a pixel or more) would make far terrain
finer, not coarser: the bands are already coarser than the pixels. What is small on the screen is the tops of hills seen
almost edge on (14 to 21% of the quads sent cover no pixel's centre), and no level chooses those away.

A coarser picture is a quality choice: `prop aetheris.farDetail 256` or `192`, now read every frame (default 384). Counted
on the made-up world over the lake:
- 256: 7 to 17% fewer triangles; 192: 17 to 35% fewer.
- But the fragments rasterised are two to three times as many. Coarser patches lie near the game's chunks and carry more,
  and taller, curtains.
- It changes the approved look. If wanted, it is a step of the quality slider; its worth is to be read on the card.

**Not built:** leaving out in the vertex shader the quads that cover no pixel's centre (each vertex would work out its
quad's four corners). It is the next candidate if the lean form is not enough.

Whole suite after merging `main` at `7a25d95`: 855 tests, 0 failed, 14 skipped (the measurements).
