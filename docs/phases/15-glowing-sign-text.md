# Glowing sign text: the engine draws the signs' text itself (E13)

Date: 2026-11-30. Open item E13 ("Wall signs with glowing text take most of the CPU in the street of lights, with
Aetheris off too"). Branch `opt-k`. **Nothing here has run in the game or on the graphics card.** Every figure below is
marked as counted (in a unit test with the game's own classes, or from the decompiled sources), or reasoned. "Card check
list" at the end says how to settle the rest.

## In short

- **What it was.** The game lays a sign's text out again every frame, letter by letter, and draws each line of a
  glowing sign within 16 blocks as **two draws of its own** (its outline of eight copies of each letter, then the
  letters), because its buffer source draws its open batch whenever the font asks it for another kind of text. Each of
  those draws pays for six questions to the driver, which a threaded driver answers only by catching up with its own
  thread: four from Veil (`FramebufferStack.push`, while Veil's dynamic buffers are in use) and two from the game
  (`ShaderInstance.apply` asking where its two samplers are). That was 21 of the 24 samples in the stack sampling.
- **The cure (the owner: "Can we throw the signs at the GPU entirely?").** While the engine is on, each sign face is
  laid out **once**, by the game's own font code, into a buffer of the engine's, and drawn from it every frame: all the
  signs of a frame in **one indirect draw for each page of glyphs** (in the street: one, or two with a second page),
  a command for each face. Per sign per frame: the game's own decision that it is drawn, its matrix and light copied
  into the frame's list; no letter is touched. The game's renderer still decides which signs are drawn, and makes the
  matrix; the board stays with the game.
- **The picture.** The same quads as the game's font draws, vertex for vertex (unit test), through a shader that is
  the game's text shader worked the same way (its fog word for word), with the game's blending, depth, culling and
  polygon offset, in the game's order. By the owner's word glowing text now casts no light and gives bloom nothing:
  it is drawn after the engine has relit what the game draws, exactly as bright as the game draws it.
- **The switch.** `-Daetheris.textAsTheGameDrawsIt=true` (read at the start of every block entity pass; `prop
  aetheris.textAsTheGameDrawsIt true` on the dev remote) gives the game's own sign text back at once. With the engine
  off (F10) the game draws the signs exactly as it always did: none of this runs.
- **What was built first and taken out again.** The text held in the game's buffer source over the block entity pass
  and drawn in a few batches (option (a) of the brief). It worked (tests passed), but with the signs' text drawn by the
  engine it had little left to win, it hooked every call into every buffer source of the game, and it could not keep
  the game's order among overlapping signs once the engine's mark of full brightness makes glowing text a shade
  see-through (below). It is not in the branch.

## The facts, from the decompiled sources

### Which render types sign text asks for, and in what order

`SignRenderer.renderSignText(BlockPos, SignText, PoseStack, MultiBufferSource, light, lineHeight, maxWidth, front)`:

- Turns the pose to the text (`translateSignText`: half a turn for the back, `getTextOffset()`, scale `1/64 *
  getSignTextRenderScale()`, y flipped). `HangingSignRenderer` extends `SignRenderer` and changes only the offset, the
  scale (1) and, through `HangingSignBlockEntity`, the line height (9) and width (60).
- Takes the four lines from `SignText.getRenderMessages(filtering, component -> font.split(component, maxWidth)[0])`.
  `SignText` keeps that array until filtering is switched; its text, colour and glow are changed by putting a new
  `SignText` in its place (`setMessage`, `setColor`, `setHasGlowingText` return new objects), whose array is new.
- Glowing: colour `k = dye.getTextColor()`, outline `isOutlineVisible(pos, k)`, light 15728880 (full brightness).
  Not glowing: `k = getDarkColor(text)` (0.4 of the dye's colour, or -988212 for black glowing text), no outline, the
  sign's light.
- `isOutlineVisible`: true for black text always, true when the player looks through a spyglass in first person,
  otherwise true within 16 blocks of the camera entity (`distanceToSqr < 16^2`). So in the street (white text) only
  the signs within 16 blocks are outlined.
- Each line at `x = -font.width(line) / 2` (integer division), `y = i * lineHeight - 4 * lineHeight / 2`: with the
  outline `Font.drawInBatch8xOutline(line, x, y, k, dark, pose, buffers, light)`, otherwise `Font.drawInBatch(line, x, y,
  k, false, pose, buffers, POLYGON_OFFSET, 0, light)`.
- A sign beyond 64 blocks is not drawn at all (`BlockEntityRenderer.getViewDistance()`, not overridden for signs).

`Font.drawInBatch8xOutline`: eight passes over the line (the offsets -1..1 by -1..1 but the centre, times the glyph's
shadow offset), each glyph in the outline colour (the style's colour overridden) with `DisplayMode.NORMAL`, then the
letters with `DisplayMode.POLYGON_OFFSET`. `StringRenderOutput.accept` asks the buffer source for
`bakedGlyph.renderType(mode)` for **every glyph**; `GlyphRenderTypes.select` gives `normal` (`RenderType.text(page)`
or `textIntensity(page)`) or `polygonOffset` (`textPolygonOffset(page)`, `textIntensityPolygonOffset(page)`), one set
for each page of glyphs. Those are NeoForge's (`NeoForgeRenderTypes.getText` and friends, named `neoforge_text`,
`neoforge_text_polygon_offset`, ...), memoised by the page's name, so the font's render types are the very objects
`RenderType.text(page)` gives (held by a test). Their state: quads, `sortOnUpload`, the text shaders, the page's texture
(nearest, unless NeoForge's `enableTextTextureLinearFiltering`), translucent blending (`SRC_ALPHA, ONE_MINUS_SRC_ALPHA,
ONE, ONE_MINUS_SRC_ALPHA`), the light texture, depth tested `LEQUAL` and written, back faces culled; the letters' kind
adds `POLYGON_OFFSET_LAYERING` (`glPolygonOffset(-1, -10)`).

Pages are made as glyphs are first used (`FontSet.stitch`: a new 256x256 `FontTexture` named `<font>/<n>` when the last
is full, registered with the texture manager), and at every reload or change of font options (the missing and white
glyphs are baked first, into `<font>/0`). So the render types cannot be named ahead of time beyond page 0.

### Why they are not batched, and the count

`MultiBufferSource.BufferSource.getBuffer(type)`: a type with a fixed buffer (`RenderBuffers`: the block sheets, the
sign sheets (the boards), chests, beds, shields, banners, glints, crumbling; no text) gets a builder of its own that is
kept until `endBatch`; any other goes into the one shared buffer, and asking for a different one first draws the batch
open there (`endBatch(lastSharedType)`). So, counted with the game's own buffer source in
`SignTextTest.theGameDrawsEachLineOfAGlowingSignAsTwoDrawsAndPlainSignsTogetherAsOne`:

- a glowing sign within its outline's reach: **2 draws for each non-empty line** (outline run, letters run; 2, 3 and
  4 lines gave 4, 6 and 8);
- glowing text beyond 16 blocks, and plain text: one kind only, so consecutive signs share **one draw** (5 signs, 1).

`RegisterRenderBuffersEvent` could make the text types fixed buffers, but the fixed buffers are the game's main buffer
source, which the interface (`GuiGraphics`), name tags and the debug screen use too; text would then be drawn at the next
`endBatch()` instead of in its place, changing their order (rejected; the event is also fired before any font exists).
`endBatch()` draws the fixed buffers in their map's insertion order.

### What each draw costs, and why

`RenderType.draw` = `setupRenderState`, `BufferUploader.drawWithShader`, `clearRenderState`:

- **Veil** adds a `DynamicBufferShard` to every render type that draws to the main target (`VeilClient`:
  `RenderTypeShardRegistry.addGenericShard`). Its setup, while `DynamicBufferManager.isEnabled()` (some buffers active
  and Veil's switch on, which Veil turns on before the terrain each frame), calls `FramebufferStack.push`, which asks
  the driver for the viewport and three framebuffer bindings (`glGetIntegerv(GL_VIEWPORT)`, `glGetInteger` x3), then
  binds Veil's framebuffer with its extra colour buffers; its clear binds back. Buffers are active while Veil's light
  renderer has lights to draw, and while the engine holds them on (`compat.veil.VeilLights.hold`, under
  `aetheris:veil_lights`, while it lights any of Veil's lights, so that Veil does not rebuild its shaders each time the
  engine takes or drops a light). Veil has no setting to skip the questions, and they cannot be answered from a record
  of state: other code (the engine's device among it) binds framebuffers without telling the game.
- **The game**: `VertexBuffer._drawWithShader` -> `ShaderInstance.apply`, which asks `glGetUniformLocation` for each
  sampler on every apply (the text shaders have two, `Sampler0` and `Sampler2`), though it found them when it linked.
- With the engine on, the block entities took 8.4 to 8.8 ms against 5.5 off. Reasoned, not measured: the engine holds
  Veil's buffers on, and each question waits for whatever the driver has queued, which is more with the engine's frame.

## The cure built

Files: `integration/SignTexts.java` (the frame's course), `integration/SignFaces.java` (faces laid out and kept),
`integration/SignLayout.java` (one face laid out by the game's font), `integration/TextKinds.java` (which render types
are the font's text, of which page), `terrain/PreparedText.java` (the engine's buffers and draws),
`shaders/text/prepared.{glsl,vert,frag}`, `mixin/SignRendererMixin.java`, `mixin/BlockEntityPassMixin.java`; a hook in
`TerrainRenderer.drawTranslucent` after the relighting; a line in the dev report; a part in the whole-frame report
("engine: signs' text").

**A frame.** At the start of the game's block entity pass (`BlockEntityPassMixin`, after the game names it to its
profiler) the engine starts the frame's list. When the game's own `SignRenderer` or `HangingSignRenderer` (exactly those
classes) reaches a face's text (`SignRendererMixin`, at the head of `renderSignText`), the engine: computes the
game's outline test (`isOutlineVisible`, for glowing text); makes the game's matrix (`translateSignText` on a pushed
pose, read, popped); takes the lines as the game would (the same `getRenderMessages` call); finds the face laid out for
those lines in that way, or lays it out now; adds the face's matrix and light to the list; and cancels the game's
drawing of that text. At the end of the pass (where the game checks its pose stack, before it draws the boards) the
engine draws the list's plain text; glowing text is drawn in the engine's blended pass just after it relights what the
game draws, and before water, glass and clouds. Each is one `drawIndexedIndirect` for each page of glyphs, a command for
each face (index count, base vertex where the face's run is, base instance the face's place in the list), with the
face's vertices and the list's matrices read from storage buffers.

**A face laid out** (`SignLayout.layOut`) is the game's own drawing of it: the four lines through
`Font.drawInBatch8xOutline` or `Font.drawInBatch` with the arguments `renderSignText` gives, into a buffer source of the
engine's that keeps every vertex (place, colour bytes, place on the page) in the order the font gives them, a run for
each page, the letters' vertices flagged; the matrix given the font is the identity (the face's matrix is multiplied in
on the GPU, as the game multiplies it in on the CPU); the light is left out (the frame's is used). Three layouts at most
for a face (outlined, glowing beyond the outline's reach, plain), each made when first wanted and kept. A face is laid
out again when its lines array is new (new text, colour or glow, or filtering switched), when its line height or colours
differ, and when the fonts are made anew (the texture object of `minecraft:default/0` is new: a reload or a change of
font options); faces undrawn for 1200 frames are let go. Not laid out, and left to the game: obfuscated text (a random
glyph every frame), anything drawn with a render type that is not the font's text, a page the texture manager does not
have. Also left to the game: a face drawn into another buffer source than the pass's (a sign being broken: the crumbling
wrapper), or while the model-view or projection matrix differs from the pass's (a mod drawing block entities of its
own world in the pass); and every face in a world drawn from inside a block entity (a nested pass).

**The shader** (`text/prepared.vert`, `.frag`) is `rendertype_text` (and `rendertype_text_intensity` for a page of one
channel): position `ProjMat * ModelViewMat * (matrix * vertex)`; colour `Color * texelFetch(Sampler2, UV2 / 16)`;
`texture(Sampler0, uv)` (`.rrrr` for one channel) times colour times `ColorModulator`, dropped below 0.1 alpha; the game's
`linear_fog` and `fog_distance` copied word for word, with the frame's `FogStart`, `FogEnd`, `FogColor`, `FogShape`.
The matrices, shader colour, fog, light texture and filtering are taken from `RenderSystem` at the end of the pass, where
the game would have drawn. Blending, depth test and write, back-face culling, front faces counter-clockwise: the
device's `DrawState.TRANSLUCENT`, which is the game's translucent blending. The letters' polygon offset is worked in the
fragment shader (`gl_FragDepth = z - max(|dz/dx|, |dz/dy|) - 10 * 2^-24`, the definition of `glPolygonOffset(-1, -10)`
for a 24-bit depth buffer, and for a float one beyond half the depth range), so that a face's outline and letters are
one command in the font's own order.

**Glowing text and the engine's light.** Before this, glowing text went through the engine's relighting of what the game
draws (`foreign/light.frag`) as anything drawn at full brightness does: the game's light texture carries the engine's
mark in the alpha of its full-brightness texel (239 of 255, `mixin.LightTextureMixin`), so the letters were left as
drawn and marked for bloom (`glows = smoothstep(0.3, 0.65, brightest channel)`: about 1 for white letters), and the dark
outline (0.4 grey) was mostly relit by the scene's light with a little bloom. By the owner's word ("it should glow but
cast no light", "no bloom either") it is now drawn after the relighting, so it is neither relit nor marked: it writes an
alpha of 1, which bloom reads as nothing glowing (`bloom/bright.frag`: `(1 - alpha) / 0.9`). And it is drawn with the
light texture's alpha taken as whole, as the game's own light texture has it: the engine's 239 would let a sixteenth of
what is behind show through the letters, which the game does not. A glowing sign was never one of the engine's lights,
rays or haze, and is not now. Plain text is drawn where the game drew it and relit as it always was (its light
texture's alpha as the game draws it with the engine on).

### Why the picture is the game's

- **The same quads.** `SignTextTest.aFaceLaidOutIsQuadForQuadWhatTheGamesFontDrawsForIt` draws a face with the game's
  font into a recording buffer source with a sign's matrix, lays it out, multiplies the matrix into the laid out
  vertices and compares them vertex by vertex, for all three ways, with two pages, a coloured bold underlined run and an
  empty line: the same count, colour bytes, places on the page, letters' flag; positions within 1e-5 of a block.
- **The same order.** Within a face, the font's order (line by line: eight copies of the outline, then the letters).
  Between faces, the order the game reached them (the list's order is the commands' order, and GL draws commands and
  their primitives in order). The game sorted each batch of text by distance before drawing (`sortOnUpload`); within one
  face's coplanar quads that changes nothing visible (the overlapping outline copies are one colour).
- **The same state and sums**, above. The glyphs come from the game's own page textures, so the text is exactly as sharp
  as the game's at any resolution (a texture per sign would not be, and would cost memory for each sign).
- **Differences, all small and listed:** (1) the matrix is multiplied in on the GPU instead of the CPU, so positions can
  differ in the last bit of a float (about a millionth of a block at 10 blocks); (2) the polygon offset is worked in the
  shader: depth within the GL specification's own latitude for it, nearer than the game's in the first few centimetres of
  the view with a float depth buffer; (3) glowing text: the owner's changes above (drawn over everything drawn in the
  block entity pass, not relit, no bloom, no show-through); (4) a face using more than one page of glyphs is drawn page by
  page (all faces' first page, then the second), not glyph by glyph; (5) plain text is drawn at the end of the pass, so a
  blended shape another block entity draws without writing depth (the floodlight's cone) and that the game happened to
  reach before the sign now lies over the text instead of under it, as it already did when the game reached it after the
  sign; (6) Veil's dynamic buffers do not get the signs' text (it is not drawn through the game's shaders), so a Veil
  light that the engine does not light itself (out of its reach or crowded out) lights the board behind the text there.

## Draws and quads, per sign

For a line of `n` visible glyphs (spaces draw nothing):

| | quads a line | draws |
|---|---|---|
| the game, glowing within 16 blocks | 9n (8n outline + n letters), laid out every frame | 2 a line |
| the game, glowing beyond 16 blocks, or plain | n, laid out every frame | 1 for a run of such signs |
| the engine, with the outline | 9n, laid out once | 0 of its own: 1 command a face in 1 draw a page for all signs |
| the engine, without it (beyond 16 blocks, or plain) | n, laid out once | the same |

The street's signs are "a name wrapped at 15 characters, and a note" (`LightTestSetup.sign`): "Cast Iron" / "Lamp Post",
16 glyphs, 144 quads outlined, 4 draws by the game; "Light Strip" / "Light Blue", 19 glyphs, 171 quads, 4 draws. Once the
per-frame CPU work is gone, the outline is the GPU's alone: a few thousand quads of a trivial shader for every outlined
sign in reach together (reasoned: 75 signs of 150 quads are 11,000 quads, 45,000 vertices, a few tens of microseconds),
so drawing glowing text without it would save nothing worth having. The owner's correction took that switch out of the
brief before it was built.

## What was rejected, and why

- **Fixed buffers for the text types** (`RegisterRenderBuffersEvent`): changes when the interface's text, name tags
  and the debug screen are drawn.
- **Holding the text in the game's buffer source over the pass** (built, tested, removed): little left to win once the
  signs are the engine's; a hook into every buffer source call of the game; and with the engine's mark of full
  brightness glowing text is 239/255 opaque, so merging the runs of overlapping signs could not be shown to leave their
  pixels as they were.
- **A mixin into Veil** (`FramebufferStack.push`): its questions cannot be answered from a record, and the engine now
  makes no draw that goes through it.
- **Caching sampler places in `ShaderInstance.apply`**: the game never reads the places it keeps (`samplerLocations`),
  so nothing keeps them true when a program is linked again (Veil keeps its own copy right, others need not); and with
  the signs drawn by the engine it is not needed here.
- **One pass in the shader for the outline**: the eight copies blend over one another as many times as they overlap, and
  reading neighbouring texels would read the next glyph on the page; not provably the same picture, and the outline costs
  nothing once laid out.
- **A texture for each sign**: less sharp close up at 3840x2160 than the game's own pages, memory for every sign, and
  made again whenever the resolution changes.
- **Distance (c)**: the game already stops outlining at 16 blocks and drawing at 64; the engine keeps both rules, as the
  game's renderer still applies them.

## Risks

- Not run. The shaders compile for OpenGL (shaderc, in a test), the draws and their commands are tested on the fake
  device, the layout against the game's font; nothing has been seen on screen.
- The polygon offset worked in the shader: should a driver's own `glPolygonOffset` be far from the specification's
  formula, the depth of the letters differs from the game's by that much; outline and letters are still in the same
  order.
- A mod that changes `SignRenderer.renderSignText` by mixin is bypassed for the faces the engine takes (none of the
  installed mods does: searched in the decompiled sources of Veil, Create, Flywheel, Sable, Ponder and the owner's mod).
- `turnOnLightLayer` is called at the end of the pass to find the light texture, as the engine's own passes do.
- Veil's dynamic buffers miss the signs' text (difference (6) above).

## Tests

892 tests, 14 skipped, none failing, after the merge with main at b08e80c (881 before it; counted from the test reports). New:
`integration.SignTextTest` (7: the game's draw counts; the layout equal to the game's font quad for quad in all three
ways; the outline's order; obfuscated and foreign render types left to the game; a face laid out once in a hundred
frames and again only on change, both outline layouts kept, faces let go when unseen, a refused face not tried again;
75 signs drawn as two draws, a command each, laid out once over three frames; the font's render types recognised),
`terrain.PreparedTextTest` (3: commands, base vertices, base instances and instance contents; compaction after release;
the shaders compile for OpenGL and pass what the other reads), `MixinListTest` (the mixin config and the plugin's lists
agree).

## Card check list

1. In the street of lights at night, Aetheris on, `report street`: **"game: block entities N / N"** (was 8.4 to 8.8 ms
   CPU). Expected well under 1 ms CPU; and the new line **"engine: signs' text"** well under 0.1 ms CPU and GPU.
2. The report's "signs' text:" line: faces drawn by the engine a pass (about the signs within 64 blocks, fronts and
   backs), none or few left to the game, laid out once and then 0 laid out a report; and the prepared text's "drawn ...
   in N calls" (1 or 2 a batch).
3. `prop aetheris.textAsTheGameDrawsIt true`, `report street-game`: the game's own sign text back at once; block entities
   back near 8.5 ms. `prop aetheris.textAsTheGameDrawsIt false` to return.
4. Look closely, at 3840x2160, at a glowing sign within 16 blocks and one beyond, a plain sign, a hanging sign, the back
   of a sign, black glowing text (outlined at any distance), and a sign seen through water or glass, with the switch on
   and off: the same letters, outline, colours and sharpness. Glowing text should look as the game draws it with the
   engine off (no bloom, its outline not relit); before this it bloomed.
5. Walk towards a glowing sign across 16 blocks: the outline appears exactly where it does with the switch on.
6. Edit a sign's text, dye it, apply a glow ink sac, while looking at it: it changes the same frame.
7. Reload resources (F3+T) and toggle "Force Unicode Font": the text is right afterwards (laid out anew).
8. Break a sign slowly (its text is the game's while it cracks), and switch F10 back and forth: nothing missing.
