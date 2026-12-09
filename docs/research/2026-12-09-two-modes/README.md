# Two modes: Aetheris - Vulkan and Aetheris - OpenGL

Research and plan of 2026-12-09. Nothing was built, and no code was changed. The question from the owner: can
Aetheris have two modes, one with everything it has today and one on OpenGL alone that runs on a Mac and keeps as many
features as it can, coloured lights, emissives and PBR first.

## The answer in short

Yes, and most of it is already there.

- Today's engine is not a Vulkan renderer. OpenGL 4.6 draws the whole frame. Vulkan stands beside it for ray tracing,
  DLSS, frame generation and (optionally) presenting. With those off, the frame is OpenGL from end to end, and that
  path is whole and tested.
- So "Aetheris - OpenGL" on Windows is a switch and a tidy settings screen away. It is small work.
- A Mac is the real work. macOS stops at OpenGL 4.1, and the engine needs seven things 4.1 has not got. The answer is a
  second OpenGL device (`gfx.gl41`) and 4.10 variants of the shaders. About two thirds of the engine ports by rote; the
  solid terrain's draw path and its culling need a second design.
- Coloured lights, emissives and PBR are all OpenGL already and survive whole. What a Mac cannot have is what the rays
  do: bounced light, light coloured by stained glass, true-shape mob shadows, off-screen reflections, and DLSS. Some of
  those can be rebuilt without rays; that is new look work, for the owner's eye.

## The documents

| File | What it holds |
|---|---|
| [01-features.md](01-features.md) | Every rendering feature, which API it runs on, and what it does with no rays |
| [02-opengl-4.1-census.md](02-opengl-4.1-census.md) | What the engine uses that a Mac's OpenGL has not got, call by call and shader by shader, with the substitute for each |
| [03-vulkan-side-and-platform.md](03-vulkan-side-and-platform.md) | What lives on Vulkan, how cleanly it comes away, what is locked to Windows or NVIDIA, and how the mode switch works today |
| [04-host-and-other-mods.md](04-host-and-other-mods.md) | Where the mod meets the game, Flywheel, Veil and Sable; whether the mod loads on a Mac today |
| [05-plan.md](05-plan.md) | The plan: stages, order, sizes, risks, and the decisions that are the owner's |

The overview is an artifact (a page on claude.ai); these files are the detail behind it.

## How this was researched

Four surveys of the source, each reading code and citing it, plus a check of the Mac platform facts on the web. Each
document ends with what was read, what was inferred and what was not reached. Two things nobody could check from here:
no game was run, and nothing was tried on a Mac. Every statement about what a Mac does is from the OpenGL
specification, Apple's published limits and one capability dump from an M1, not from a run.
