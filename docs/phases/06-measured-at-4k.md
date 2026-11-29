# Measured at 3840 by 2160

Date: 2026-11-29, after the look and the underwater work (commit d5bd925). RTX 5090, a copy of the owner's world,
far terrain on, `-PdevSize=3840x2160`. The budget is 5 ms a frame (200 frames a second).

| View | Whole frame, ms | Frames a second (game's count) | World pass GPU, ms | Costliest stages, GPU ms |
|---|---|---|---|---|
| High over the lake, morning, clouds on | 3.34 | 306 | 2.25 | shafts 0.65, far 0.62, clouds 0.23, resolve 0.19 |
| Four blocks under water, morning | 3.63 | 296 | 2.52 | blended 0.64, far 0.57, resolve 0.30, draw 0.24, shafts 0.21 |
| Low over open water, dusk, clouds off | 4.61 | 211 | 3.85 | far 0.75, blended 0.73, resolve 0.59, draw 0.47, sky 0.38 |

All three are inside the budget. The third has 0.4 ms to spare, and clouds were off in it (they cost 0.23 ms in the
first), so a dusk view over water with clouds is at the budget's edge. About 2 ms of each frame is "between frames"
(the swap and whatever the driver does there), which the engine does not control; vanilla's is 0.7 ms in the same
window.

Not measured: a forest at ground level, rain, many entities, many light sources with shadows, flight while chunks
load. Each view was measured once.

What this says for what comes next: a bloom pass, or traced lighting, has about 1.5 ms by day and next to nothing in
the worst view measured, unless something else is made cheaper first. Far terrain (0.6 to 0.75 ms, no occlusion
culling), the light in the air (0.65 ms by day) and water (0.7 ms) are where the time is.
