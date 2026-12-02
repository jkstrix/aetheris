# Aetheris documentation

## Source analysis

Read from source before any design was done. Each report cites file, class and method for every fact and ends with what was not found.

| Report | Subject |
|---|---|
| [analysis/01](analysis/01-minecraft-neoforge-rendering.md) | Minecraft 1.21.1 and NeoForge 21.1.248 rendering internals |
| [analysis/02](analysis/02-create-flywheel-rendering.md) | Create 6.0.10 and Flywheel 1.0.6 |
| [analysis/03](analysis/03-distant-horizons-and-iris.md) | Distant Horizons 3.3.3, and how a third-party renderer drives its API |
| [analysis/04](analysis/04-flight-goggles-compat-and-veil-lighting.md) | Flight Goggles Compat coloured lighting and Veil 4.3.2 |
| [analysis/05](analysis/05-sable-aeronautics-rendering.md) | Sable 2.0.6 and Create Aeronautics 1.3.2 |
| [analysis/06](analysis/06-dailies.md) | Dailies (quick scan): frame capture, shared hooks, and ten requirements for staying compatible |

Sodium, Embeddium and Oculus were not analysed. Aetheris does not use them and treats them as incompatible.

## Architecture

The design documents, written before and while the engine was built. They are the record of the design, not of the
engine as it is: each that differs says so in a note at its head, and the engine as built is described by
[architecture/00](architecture/00-rendering-architecture.md) sections 4 and 11, the phase reports and the code. Distant
Horizons is not used (taken out on 2026-11-29); far terrain is the engine's own.

| # | Deliverable | Document | Status |
|---|---|---|---|
| 1 | Rendering architecture | [architecture/00](architecture/00-rendering-architecture.md) | Layering and packages as built; the rest is the design of 2026-11-28 |
| 2 | Rendering pipeline diagram | [architecture/01](architecture/01-pipeline.md) | Design; the render graph does not run the frame |
| 3 | Resource management design | [architecture/02](architecture/02-resource-management.md) | Design |
| 4 | Shader architecture | [architecture/03](architecture/03-shader-architecture.md) | Design |
| 5 | Material system design | [architecture/04](architecture/04-material-system.md) | Design |
| 6 | Compatibility layer design | [architecture/05](architecture/05-compatibility-layer.md) | Design |
| 7 | Distant Horizons integration design | [architecture/06](architecture/06-distant-horizons.md) | Superseded: not built |
| 8 | Flight Goggles Compat integration design | [architecture/07](architecture/07-flight-goggles-compat-lighting.md) | Design; its lamps reach the engine through the Veil lights bridge (`phases/10-veil-lights.md`) |
| 9 | Create and Create Aeronautics integration design | [architecture/08](architecture/08-create-and-aeronautics.md) | Design; moving structures built (`phases/13-create-and-sub-levels.md`) |
| 10 | Performance optimisation strategy | [architecture/09](architecture/09-performance-strategy.md) | Design; the budget is now 5 ms at 3840 by 2160 |
| | Phase plan and research register | [architecture/10](architecture/10-phase-plan.md) | The plan as made; phase 8 will not be done |
| | Far terrain from Distant Horizons' data | [architecture/06b](architecture/06b-far-terrain-from-distant-horizons.md) | Superseded by 14 the day it was written |
| | Sky and atmosphere | [architecture/11](architecture/11-sky-and-atmosphere.md) | Built, without the Distant Horizons parts |
| | Veil lights bridge | [architecture/12](architecture/12-veil-lights-bridge.md) | Built in a changed form (`phases/10-veil-lights.md`) |
| | Upscaling and frame generation | [architecture/13](architecture/13-upscaling-and-frame-generation.md) | Built (`phases/11-*`, `12-frame-generation.md`) |
| | Aetheris's own far terrain | [architecture/14](architecture/14-own-far-terrain.md) | Built (`phases/05-own-far-terrain-*`) |

The layering is held by unit tests that read the sources: `LayeringTest` (what may touch OpenGL, Vulkan, the game and
other mods), `PackageLayersTest` (which way the engine's packages depend on each other), and `ServerJarTest` and
`CommonEntryTest` (what a dedicated server loads; the first also reads the server's jar as the build makes it).

## Engineering work list

The one list of what is not done: every finding of the engineering review of 2026-12-01, every item of the optimisation roadmap (the generic Vulkan and RTX recommendations in [engine-optimisation-reccomendations.md](engine-optimisation-reccomendations.md), checked against the engine) and every item still open from the old open-items list, in the order they are to be done, ticked as they are done: [engineering-work-list.md](engineering-work-list.md).

## Phase reports

Written at the end of each phase, in `phases/`. They say how each part was built and measured, and are behind the code
in places; the work list is the record of what is open.

## Reviews and research

The reviews of 2026-11-29 and the engineering review of 2026-12-01 are in `reviews/`, research notes in `research/`.
Both are dated records: they describe the code as it was on their date.
