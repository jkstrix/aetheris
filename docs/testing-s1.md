# Testing S1: the steps not yet seen by the owner

S1 in `docs/open-items.md` is six early steps that were built and checked by the assistant but never looked at by
the owner: materials step 1, and lighting steps 4 to 8. This page says how to look at each one. It takes about
fifteen minutes.

## Setting up

1. Start the game and open the world **Water Test**. The test site's data pack is already in that world
   (`saves/Water Test/datapacks/aetheris_s1`; the source is `docs/testing/aetheris_s1`).
2. Stand anywhere and type `/function aetheris_s1:start`.
   It builds a stone floor 250 blocks up, directly above you, puts you on it facing north in creative mode, and sets a
   clear morning. Nothing on the ground is touched.
3. You are looking at six stations, numbered on signs, 1 on the left to 6 on the right.
4. When you are done, stand where the command first put you and type `/function aetheris_s1:remove`.

Keys used below: **F10** switches between Aetheris and vanilla; **F8** steps through the G-buffer layers (keep
pressing to get back to the normal picture); **F7** switches terrain between Aetheris lighting and vanilla shading;
**F9** shows the overlay. Settings are in Options, Video Settings, under Aetheris.

For every station the question is the same: does it look right, and does switching its setting off and on change
what the line says it should and nothing else?

## Station 1: materials (phase 02, step 1)

Six columns: gold, diamond, raw iron, polished deepslate, packed ice, blue ice, on a polished deepslate floor. Your
resource pack (Prime's HD Textures) has normal and specular maps for these.

| Do this | You should see |
|---|---|
| Walk past the columns in the morning sun, looking along them | The surface relief catches the light: grooves and edges within each block's face are lit on the sun side and dark on the other, and this shifts as you move. Gold and diamond show a moving highlight. |
| Press F8 until the layer name says roughness, then reflectance, then light given off | Roughness: the columns differ from each other and from the stone floor (smooth is dark). Reflectance: gold shows as gold-coloured (a metal), the rest grey. Light given off: black here. |
| Press F10 (vanilla), then F10 again | Vanilla shows the same blocks flat, with no relief and no highlight. |

Fail if: the columns look flat with Aetheris on, the relief is lit from the wrong side (dark where the sun hits), or a
block's face shows another texture's pattern.

## Station 2: creatures and the hand (lighting step 4)

A sheep, a cow and an armour stand in the sun; a villager, a pig and an armour stand under a plank roof.

| Do this | You should see |
|---|---|
| Compare the creatures in the sun with the ones under the roof | Those in the sun are bright on the sun side and shaded on the other. Those under the roof are evenly dim, matching the floor they stand on. None looks pasted on. |
| Hold any item and walk from the sun to under the roof | Your hand and the item darken as you step into the shade and brighten as you step out. |
| Switch **Entity Lighting** off, then on | Off: the creatures are lit the vanilla way, flatter and brighter than the floor in the shade. On: as above. Nothing else changes. |
| `/time set 18000` (midnight), look at the creatures, then `/time set 3000` | At night they are dim and bluish like the floor, not glowing. |

Fail if: a creature is much brighter or darker than the ground it stands on, has a bright or dark outline, or
flickers as you move.

## Station 3: light sources (lighting step 5)

A dark room. Go in through the door. Inside: a torch (near left), a soul lantern (near right), a redstone torch (far
left), a sea lantern (far right), a fence post in the middle, a pig and an armour stand.

| Do this | You should see |
|---|---|
| Stand in the middle and look at the walls and floor | Four pools of coloured light: warm orange by the torch, blue by the soul lantern, red by the redstone torch, cool white by the sea lantern. Surfaces facing a light are brighter than those turned away. |
| Look at the fence post and the pig | The post throws a shadow away from each of the nearest lights. The pig and armour stand are lit on the side facing a light, in that light's colour. |
| Switch **Light Sources** off, then on | Off: the room is lit evenly and without colour (the game's own light). On: as above. |
| Set **Shadowed Lights** to 0, then back to 4 | At 0 the post's shadows go; the colours stay. |
| Take a torch in your hand (`/give @s torch`), break the four lights or step to a dark corner | The light you carry lights what is around you. Switch **Held Lights** off and it stops. |

Fail if: a light shines through a wall to the outside, the colours are missing, or the shadows point towards the
light.

## Station 4: reflections (lighting step 6)

A pool with four coloured pillars behind it (red, yellow, blue, green), and a pane of glass at the near edge.

| Do this | You should see |
|---|---|
| Stand at the near edge and look across the water at the pillars | Each pillar is mirrored in the water in its own colour, upside down, meeting the real pillar at the waterline. The sky is mirrored between them. |
| Crouch and stand, and walk sideways | The reflections stay attached to the pillars and move correctly with you. |
| Look at the pillars through the glass pane | The glass shows a faint reflection of what is behind you and you can still see through it. |
| Switch **Reflections** off, then on | Off: the water mirrors only a plain sky colour. On: as above. |
| Switch **Traced Reflections** off, then on (with Ray Tracing on) | Both look right. Traced is steadier at the screen edges, where the other kind has nothing to mirror. |

Fail if: reflections are offset from the pillars, swim or tear when you turn, or show the wrong colour.

## Station 5: waves and the shore (lighting steps 4 and 8)

A wider pool with a rock in the middle.

| Do this | You should see |
|---|---|
| Watch the water for a few seconds | Gentle ripples crossing the surface, moving the sky's reflection and the sun's highlight. |
| Look at the edges of the pool and around the rock | The swell is flatter close to the edge and the rock and fuller in open water: the water does not rise through the stone at the edge. |
| Press Esc (pause), wait, resume | The water is frozen while paused and carries on from the same place: it follows game time. |
| Switch **Water Waves** off, then on | Off: flat water. On: as above. |

Fail if: water pokes through the rim or the rock, or the surface shows straight lines or steps.

## Station 6: lava as a light (lighting step 8), and shadows of creatures (step 7)

A lava pool in front of a stone-brick wall, with a cow beside it.

| Do this | You should see |
|---|---|
| `/time set 18000` and look at the wall and the cow | The wall glows warm orange from the lava below, brightest low down. The cow is lit orange on the side facing the lava and casts a soft shadow away from it. The lava itself flickers and shimmers. (By day the sun swamps the lava's light and this shadow cannot be seen: look at night.) |
| `/time set 3000`, look at the cow's shadow on the floor, then at the creatures at station 2 | Each casts a shadow of its own shape (legs, head), not a round blob, falling away from the sun. |
| Switch **Ray Tracing** off | Creatures now have the game's round shadow under them, and still exactly one shadow each. Switch it back on. |
| Switch **Entity Shadows** off, then on | Off: no creature casts the shaped shadow (the round one returns). On: as above. |

Fail if: a creature has two shadows or none, a shadow is detached from its feet, or the wall stays dark above the
lava at night.

## Reporting back

For each station say "station N: good", or what looked wrong and, if you can, a screenshot (F2). One line each is
enough; the item is ticked when all six are good.
