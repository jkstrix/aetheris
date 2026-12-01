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

| # | Deliverable | Document |
|---|---|---|
| 1 | Rendering architecture | [architecture/00](architecture/00-rendering-architecture.md) |
| 2 | Rendering pipeline diagram | [architecture/01](architecture/01-pipeline.md) |
| 3 | Resource management design | [architecture/02](architecture/02-resource-management.md) |
| 4 | Shader architecture | [architecture/03](architecture/03-shader-architecture.md) |
| 5 | Material system design | [architecture/04](architecture/04-material-system.md) |
| 6 | Compatibility layer design | [architecture/05](architecture/05-compatibility-layer.md) |
| 7 | Distant Horizons integration design | [architecture/06](architecture/06-distant-horizons.md) |
| 8 | Flight Goggles Compat integration design | [architecture/07](architecture/07-flight-goggles-compat-lighting.md) |
| 9 | Create and Create Aeronautics integration design | [architecture/08](architecture/08-create-and-aeronautics.md) |
| 10 | Performance optimisation strategy | [architecture/09](architecture/09-performance-strategy.md) |
| | Phase plan and research register | [architecture/10](architecture/10-phase-plan.md) |

## Engineering work list

Every finding of the engineering review of 2026-12-01 and every item of the optimisation roadmap (the generic Vulkan and RTX recommendations in [engine-optimisation-reccomendations.md](engine-optimisation-reccomendations.md), checked against the engine), in one list in the order they are to be done, ticked as they are done: [engineering-work-list.md](engineering-work-list.md).

## Open items

What is not done, checked against the code: [open-items.md](open-items.md).

## Phase reports

Written at the end of each phase, in `phases/`.
