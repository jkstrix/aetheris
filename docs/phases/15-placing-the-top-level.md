# Placing the sections in the top level, only where something changed (RT25)

Date: 2026-11-30. Open item RT25: "tracer: placing structures in the top level" cost 0.52 to 0.56 ms of the CPU every
frame, measured on the card with the whole-frame report, for about 4,000 sections and 420 patches of far terrain that
had not moved. Branch `opt-h`. **Nothing here has run in the game or on the graphics card.** The CPU figures below are
from unit tests on ordinary memory (PlacingTimingTest), and anything else is reasoned from the code; each is marked as
one or the other. "To check on the card" at the end says how to settle it.

## In short

Every frame the tracer wrote every instance of the top-level structure anew, one field at a time, with the place of each
relative to the camera, and copied all of them, and their table entries, into the frame's region of the buffers the GPU
reads. Now the sections' instances and far terrain's are kept from frame to frame in ordinary memory (`PlacedRun`), each
frame's region is known to hold what was last written there, and only what has changed since is written again:

- **a still camera, nothing changed: nothing is written** (0.3 µs a frame, measured, against 85 µs for the placing as it
  was, in the same test);
- **a moving camera, within a block or across blocks: the places are worked out again in one tight pass and the instances
  copied in one go; the table is not written** (11 µs, measured, against 85 µs);
- **thirty sections built anew in a frame: those thirty, in each frame's region as it comes round** (3.0 µs, measured,
  against 95 µs).

The places are worked out by the same sums as before, so they are the same to the bit: the rays' answers cannot change,
and the ray shader is not touched. The moving structures, the entities, the block entities and Flywheel's parts, a
handful that move every frame, are written every frame as before.

## What cost what

The card's figures (the owner's whole-frame report, 2026-11-30), every frame:

| Part | CPU | GPU |
|---|---|---|
| tracer: placing structures in the top level | 0.52 to 0.56 ms | |
| tracer: recording structures' builds | 0.1 ms | |
| tracer: recording the rays | 0.04 ms | |
| tracer: submitting the rays | 0.03 ms | |
| the top-level structure's build | | 0.17 ms |

What the placing did each frame (from the code at 0c12fb5), for every one of the ~4,000 sections: a step through the
book's hash map with a lambda; a table entry written; two of LWJGL's struct wrappers made (`placed.get`, `transform()`);
the instance cleared and its number, mask, flags and structure set through LWJGL's setters, each reading the word back to
keep its other bits; the place worked out and written. For each of the ~420 far patches the same, and before that a record
made for each, two hash lookups and a sort of all of them by distance (needed only when there is not room for all). Then
the 4,400 instances and their entries, 280 kB and 140 kB, copied into the frame's region of mapped memory the GPU reads.
In the unit test, on ordinary memory, a faithful copy of that takes 85 to 95 µs a frame on this machine; on the card it
took 520 to 560 µs, where the 420 kB go to mapped memory that is written through to the card, and the 4,000 sections'
objects and hash map are not in the CPU's caches from one frame to the next as they are in a loop in a test. The test's
figures are to be compared with each other, not with the card's.

The other three CPU lines are not placing and are not changed here (see "Left as it was").

## The design

### The runs (`gfx.vk.PlacedRun`)

A run holds, one after another with no gaps, each structure's instance as it is to be (its structure's address, its mask,
its flags, its scale or turn, its place relative to the camera) and its table entry; a structure let go of has the last
one moved into its place. With them, the numbers its place is worked out from: a section's block in the world (its key
times sixteen), a far patch's place in the world. There are two runs, the sections' and far terrain's.

When the camera has moved, every place in the run is worked out again in one pass over those numbers, by exactly the sums
of `placeSection` and `placeScaled` (the tests hold them to the bit). "Moved" is asked of exactly what the places are
worked out from: for the sections, the camera's block and where in it (the floats); for far terrain, the camera's place
(the doubles).

### What each frame's region holds

There are three frames in flight, each with its own region of the instance buffer and of the table, and the tracer writes
a frame's region only after it has waited for the fence of the frame that last used it (and for that frame's late rays).
So the region still holds, untouched, what was written there three frames before. For each frame slot a run keeps:

- a bit for each entry that has changed since that slot's region was last written;
- whether the region must be written whole: never written yet, or the run's first instance number has changed since
  (far terrain's run starts where the sections end, and moves when their count changes);
- the number of the places it was last written with: if the camera has moved since, every place is new and the run's
  instances go over in one copy, but the table entries, which do not depend on the camera, do not.

An entry not written to a frame's region this frame (far patches beyond the room there is, at the limit) is counted as
changed for that slot, as what is written after the run, the moving structures and the shapes, may be where it would go.
Nothing is ever written into another slot's region: a frame in flight reads only what it was given.

### What touches a section or a patch

The runs are brought up to date with the tracer's books at the start of placing, by what has touched them since the last
frame, kept as sets of keys:

| What happens | Where | Marked |
|---|---|---|
| a section stored (its old structure stops being shown at once, StructureBook.inPlace) | `sectionStored` | the section |
| a section let go of | `sectionReleased` | the section |
| a section's or patch's structure built | `build`, after `book.built` | it |
| a section's or patch's structure compacted, three frames after its build: the same Held, a new structure | `compact` | it: its instance refers to the copy from that frame on, as before |
| a patch stored and placed, shown otherwise (only when how it is shown has changed), or let go of | `farStored`, `farShown`, `farReleased` | the patch |
| sections left out at the limit, or no longer | the set `sectionsLeftOut` gives, against the one last applied | those in one and not the other |

Each key marked is then looked up as the book has it now: a section built and not left out is put in the run as it is (a
new structure, a compacted one, or the same again), anything else is taken out. A patch is put in when it is built, placed
and not hidden, opaque or not as before by how it is shown.

### The order in the instance buffer, and the limit

The instance buffer now holds the sections first, then far terrain's patches, then the moving structures, then the entities,
the block entities and Flywheel's parts. Before, the moving structures came first. The order in the buffer has nothing to
do with who has room at the limit, which is worked out as before:

- the shapes (one instance each) and the moving structures placed have their room first (`roomForSections(shapes, 0)` is
  the moving structures' room, as before);
- the sections share what is left; if there are more, the farthest are left out (`sectionsLeftOut`, unchanged), and they
  are taken out of the run;
- far terrain has whatever room the sections leave. When there is not room for all of it the run is put in order nearest
  first (`nearestFirst`, the same distance as before, over the ground to the nearest edge) and the nearest go in; only
  then is it sorted. Before, it was sorted every frame.

An instance's number is still where it is in the frame's buffer, and the shader finds its table entry by it, so the
shader is not touched. Nothing in the shader depends on which instance comes first. (Where two structures are met at the
very same distance, which one a ray reports may depend on the order the top level was built in; that was so before, when
the order was a hash map's and changed as the map grew.)

### The instance written by its layout

The unit tests cannot load LWJGL's Vulkan struct classes (the binding is in another class loader from LWJGL's own native
library, and the first one loaded fails the rest), so `PlacedRun` writes an instance by Vulkan's layout: the transform at
0, the number in the low 24 bits and the mask in the high 8 of the word at 48, the flags in the high 8 of the word at 52,
the structure's address at 56. That is how LWJGL 3.3.3 packs them (its `ninstanceCustomIndex`, `nmask` and `nflags`, read
with javap). The tracer checks it at start-up (`instanceLayoutAgrees`): LWJGL's offsets, and an instance written through
LWJGL's setters read back by those offsets. If they disagreed the tracer would not start, and the log would say why.

### Memory

Two runs in ordinary memory, growing as needed: for 4,000 sections about 0.4 MB with their numbers, for 420 patches about
50 kB. The old scratch buffers stay, used now only for the moving structures and the shapes.

## Measured before and after

`PlacingTimingTest`, 4,000 sections, 420 far patches, the entities and the block entities, three frames' regions in ordinary
memory, 4,000 frames to warm and 4,000 timed for each case, medians in microseconds a frame. "Before" is the placing at
0c12fb5 copied step for step, with LWJGL's wrappers stood in for by small objects of the same kind. Three runs on this
machine, with other work running on it; the third, in the whole of `./gradlew test`, after the sets of touched keys were
trimmed (below), is the one to go by:

| Case | Before (runs 1 / 2 / 3) | After (runs 1 / 2 / 3) |
|---|---|---|
| a still camera | 83.6 / 121.0 / 84.6 | 0.2 / 0.4 / 0.3 |
| a camera moving within its block | 83.9 / 121.6 / 85.3 | 11.1 / 14.0 / 10.9 |
| a camera crossing a block's edge every frame | 87.7 / 120.4 / 85.7 | 10.5 / 15.1 / 10.7 |
| a still camera, 30 sections built anew every frame | 93.5 / 139.2 / 95.2 | 7.5 / 3.0 / 3.0 |

The first run's 7.5 µs for thirty sections was mostly clearing the set of touched keys, whose table had grown to hold every
section when the world was first given and was cleared whole each frame. The sets are now trimmed back once emptied.

The same test checks, frame by frame through all four cases with sections built, let go of and far patches hidden and
shown, that before and after put the same instances in the top level: the same count, and for every structure the same 64
bytes (its number aside) and the same table entry, and every instance's number where it is.

On the card the moving camera's copy (280 kB) goes to mapped memory: reasoned, a few tens of microseconds at most, against
about 400 kB copied there every frame before as well as all of the rest.

## What was weighed and not done

### Places relative to a fixed anchor

Placing each section relative to a fixed anchor (the camera's block when the buffer was last written, or a coarse cell), so
that the instances change only when the anchor moves, with the camera's offset from the anchor applied to every ray's
start in the shader. Precision would be as good as now at 30,000,000 blocks: everything would be relative to an anchor of
whole blocks, and with the camera's block as the anchor every place differs from now by under a block. What it would save
over this design is the moving camera's pass: 10 to 15 µs a frame measured here, some tens on the card. Not done:

- Every position that goes into the top level from the shader would have to have the offset added: seven calls to
  `rayQueryInitializeEXT` at present (three for the rays that stop at what they meet, the mirrored rays and bounced
  light, three of far terrain's, one of the sun's maps), and the late rays' and the maps' dispatches would have to be given
  the offset too. A ray added later without it,
  or one missed in a merge, would be off by up to the camera's offset from the anchor, which would show only as shadows
  that slip a little; another branch (opt-g) is rewriting those calls now.
- The answers would differ in the last bit of a float, and at each change of anchor every place would move by that much:
  invisible, but no longer "the same answers" to the bit, as they are now.
- It would not let the top-level structure go unbuilt: the entities and other shapes are built again whenever they are
  given, and their instances must be there.

For 10 to 15 µs that was not worth a change in every ray's start in a shader being rewritten by another branch.

### Two top-level structures, one for the sections and one for what moves

Static sections in one top level built seldom, moving things in a second built every frame, the shader asking both.
Every ray would be two queries: the sun's ray from every pixel, a ray to every lamp in reach (up to 63 a pixel in the
street of lights), the mirrored rays, bounced light, the late rays. RT24 measured the frame's rays at 1.2 ms of the GPU
over the lake and 10.5 ms in the street. Even a second query costing 5% more would be 0.06 to 0.5 ms, against the 0.17 ms
of the top level's build it would save; and with places relative to the camera the static top level would have to be
built again whenever the camera moved anyway, unless with an anchor as above. Not done: not clearly a win, and possibly a
loss of several times what it saves where the rays cost most.

### The top level updated rather than built

Vulkan can update (refit) a top-level structure built with `ALLOW_UPDATE` when the count of instances is the same. A camera
that moves shifts every place by the same amount, which a refit follows exactly, and a refit is cheaper than a build. It
would need the flag on every build (a larger, slower structure), a full build whenever the count changes (every section
built or let go of), and care that a refit after many changes does not leave a poor structure. Not done here: it is the
GPU's 0.17 ms, not the CPU's placing, and wants measuring on the card. Worth trying as its own item.

## Left as it was

- The moving structures and the shapes are placed every frame, as before: a handful, and they move.
- `writeFarFrame` writes far terrain's 2 kB a frame as before (it carries the camera).
- "tracer: recording structures' builds" (0.1 ms) is compaction, the sections' builds and the shapes' builds and their
  looks: `Shapes.shareLooks` copies every shape's looks into the frame's region every frame (up to 60,000 quads of 8 bytes
  each for each of the three sets), which may be most of it with many entities in sight. Not looked at further here.
- "recording the rays" and "submitting the rays" are Vulkan calls and are as they were.

## Risks

- **A touch missed.** If anything changes a section's or patch's structure without marking it, its instance in the run
  would go on referring to the old one: once that is destroyed, three frames on, a ray could read freed memory. Every place
  the books or a Held's structure change is marked (the table above), and `PlacingTimingTest` checks before and after agree
  frame by frame through stores, builds, releases and far patches shown otherwise. Compaction is not in that test (it needs
  the GPU's answer), but `PlacedRunTest` checks that a compacted Held's new structure is in the run once marked, and
  `compact` marks it in the same frame as it swaps it.
- **The frames' regions.** Writing only what changed rests on nothing else writing those regions; nothing does. The test
  scribbles over each region after the runs, as the moving structures and shapes do, and checks that every frame's region
  holds exactly what that frame traces after 600 frames of random changes, and that the other frames' regions are never
  touched.
- **LWJGL's layout.** Checked at start-up; the tracer would refuse to start rather than build from a wrong instance.
- **The far patches at the limit** are put in order only then, and the run reordered, so every frame's region is written
  whole until the order settles. At the limit only (more than 65,536 instances), and no worse than before.

## To check on the card

1. With ray tracing on, over the lake, stand still: `report` in the dev remote. The whole-frame lines should show
   "tracer: placing structures in the top level" at a few microseconds (it was 0.52 to 0.56 ms), and the tracer's own
   "CPU ms a frame: ... placing structures" line about 0.00.
2. Walk and fly about, turn, sprint across blocks: the placing line should stay under about 0.05 ms (the instances copied
   whole each frame the camera moves). If it is much more, the mapped memory's writes are the cost, and the anchor above
   would be the next step.
3. Shadows, reflections and lamp light exactly as before, with no slip or flicker as the camera crosses a block's edge
   (the places are the same to the bit; nothing should be different at all). Watch a shadow's edge near the camera while
   walking slowly.
4. Break and place blocks near and far, and fly into new chunks: sections appear and cast shadows as they load, a
   section's shadow changes the frame it is rebuilt, and nothing stays behind where a block was broken. The tracer's
   "compacted" count rises as before (compaction's swap), with no device lost.
5. Far terrain on in the ray scene: far patches cast shadows and are passed by where the game draws terrain, as before;
   fly so that patches are hidden and shown.
6. Create contraptions and Sable sub-levels moving, entities walking, Flywheel's parts turning: their shadows move every
   frame as before.
7. The log has nothing new: in particular no "LWJGL lays a ray tracing instance out otherwise than the tracer writes it".
8. With ray tracing off none of this runs (the tracer is not made).

## Tests

- `PlacedRunTest` (new, 8): a section's and a far patch's instance and entry the same to the bit as before wherever the
  camera is, out to 30,000,000 blocks; a section's corner in the world either side of a block's edge to within a float's
  step (no slip); every frame's region right after 600 frames of random stores, releases, camera moves, room at the limit
  and reorders, with rubbish written after the runs, and no other frame's region touched; nothing written with a still
  camera and nothing changed, thirty written once to each region, the table not written when only the camera moves; the
  most a run holds; the sections' run as the book has them through stores, builds, compaction and the limit; far terrain's
  through hidden, partly covered and the nearest first.
- `PlacingTimingTest` (new, 2): the figures above; before and after the same instances frame by frame.
- `./gradlew test`: 768 tests, 7 skipped (as before), none failing.
