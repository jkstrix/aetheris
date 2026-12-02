# Material system and resource pack format

> **Status (2026-12-02).** Distant Horizons is not used ([14](14-own-far-terrain.md)): the row for its LODs will not be
> built; far terrain's materials come from its own capture (`integration.far.capture.FarMaterials`). What is open is in
> the [engineering work list](../engineering-work-list.md).

Deliverable 5 of 10. Covers the material model, how materials reach the GPU, and the resource format that packs use.

## 1. Material model

A material is a row in a GPU table. A surface points at a row by a 16-bit material id carried per vertex.

| Field | Meaning |
|---|---|
| Base colour | From the albedo texture, times vertex tint |
| Normal | Tangent-space, from the normal map |
| Roughness | Perceptual roughness, 0 to 1 |
| Metallic | 0 to 1 |
| Reflectance (F0) | For non-metals, default 0.04 |
| Ambient occlusion | From the material map, multiplied with vertex AO |
| Height | For parallax and for contact-hardening self shadow |
| Emissive | Colour and strength, in physical units scaled by exposure |
| Subsurface | Strength and tint, for leaves, snow, wax |
| Porosity | How much rain darkens and smooths the surface |
| Flags | Cutout, two-sided, foliage wind, water class, glass class |

Lighting is a metallic-roughness BRDF: GGX specular with height-correlated Smith visibility and Schlick Fresnel, and a diffuse lobe that conserves energy against the specular one.

## 2. From Minecraft quad to material id

Verified facts this rests on (`docs/analysis/01` §3, §5):

- A `BakedQuad` exposes its sprite through `getSprite()` at mesh time and nothing else that identifies a material. There are no tangents.
- The block atlas' sprite rectangles are available from `TextureAtlasStitchedEvent`.

So:

1. At atlas stitch, the engine resolves a material for every sprite and writes a `sprite → material id` map.
2. The mesher looks up each quad's sprite and writes the id into the vertex.
3. Tangents are computed per quad in the mesher from positions and UVs, and packed with the normal.
4. A block state can override the sprite's material (for example the same texture used wet and dry). The override is checked before the sprite lookup.

Fluids do not come from baked quads. Water and lava get fixed material classes set by the fluid mesher, and `IClientFluidTypeExtensions` is consulted for modded fluids' textures and tint.

## 3. What can have a material

| Content | How it gets a material | Lane |
|---|---|---|
| Blocks | Sprite or block-state lookup in the mesher | Engine terrain |
| Fluids | Fluid class in the mesher | Engine translucents |
| Block entities, entities, armour, held and dropped items | Texture-keyed lookup in the patched vanilla shader path: the material id for the bound texture is supplied as a uniform when the render type is set up | B, when captured |
| Flywheel instances (Create machinery) | Flywheel `Material` texture → material id, in the Aetheris Flywheel backend | B |
| Distant Horizons LODs | Its per-vertex material class (16 values) → 16 fixed material rows | LOD G-buffer |
| Anything not captured | None; arrives already lit | A |

Entity and item textures are separate textures, not atlas sprites, so their PBR maps are loaded as companion textures by name (section 5) and bound alongside.

## 4. Resource format

Everything lives under `assets/<namespace>/aetheris/` and is loaded by a client reload listener (`RegisterClientReloadListenersEvent`). Packs layer in normal resource-pack order. Every file carries a `format` number so later versions can migrate older files.

```
assets/<ns>/aetheris/
├── materials/<name>.json        material definitions
├── bindings/blocks.json         block and block-state → material
├── bindings/textures.json       texture path → material (entities, items, armour)
├── emitters.json                block-state → emitted light colour and strength
├── environments/<name>.json     per-dimension or per-biome sky, fog, cloud and water settings
└── probes/<name>.json           authored reflection probe placements
```

### 4.1 Material definition

```json
{
  "format": 1,
  "parent": "aetheris:base/metal",
  "roughness": 0.35,
  "metallic": 1.0,
  "emissive": { "color": "#FFB557", "strength": 4.0, "mask": "texture" },
  "subsurface": 0.0,
  "porosity": 0.1,
  "flags": ["two_sided"],
  "maps": {
    "normal": "auto",
    "material": "auto",
    "height": "auto"
  }
}
```

- `parent` gives inheritance. The engine ships base materials (stone, wood, metal, glass, foliage, cloth, soil, water, snow) so a pack can assign sensible defaults in one line.
- A scalar overrides the map; a map overrides the default.
- `"auto"` means look for companion textures (section 5).

### 4.2 Binding blocks without writing a file per block

Most blocks never get hand-authored materials. `bindings/blocks.json` matches by block id, by tag, and by property:

```json
{
  "format": 1,
  "rules": [
    { "match": "#minecraft:logs",              "material": "aetheris:base/wood" },
    { "match": "#c:storage_blocks/iron",       "material": "aetheris:base/metal" },
    { "match": "create:brass_casing",          "material": "aetheris:create/brass" },
    { "match": "minecraft:farmland[moisture=7]","material": "aetheris:base/soil_wet" }
  ]
}
```

When no rule matches, the fallback is derived from data the game already has: the block's `SoundType`, its map colour, whether it emits light, and whether its model is translucent. That gives every modded block a plausible material with no configuration.

## 5. Automatic PBR texture loading

For a texture `textures/block/iron_block.png` the loader looks for companions next to it, in this order:

| Companion | Meaning |
|---|---|
| `iron_block_n.png` and `iron_block_s.png` | LabPBR 1.3 normal and specular. This is the layout existing PBR resource packs use. |
| `iron_block_normal.png`, `_roughness.png`, `_metallic.png`, `_ao.png`, `_height.png`, `_emissive.png` | Separate maps, one per channel |
| `iron_block_orm.png` | Packed occlusion, roughness, metallic |

All inputs are converted at load into the engine's two companion layouts:

- **Normal atlas**: RG tangent-space normal, B height, A ambient occlusion.
- **Material atlas**: R roughness, G metallic, B emissive mask, A subsurface or porosity selector.

Supporting the LabPBR texture layout is a texture-loading convenience. It does not involve shaderpacks.

A companion texture with a different resolution from its albedo is resampled to the sprite's rectangle. Animated sprites use the companion's own animation frames when it has the same frame count, and frame 0 otherwise.

## 6. Emitters

`emitters.json` maps block states to emitted light colour:

```json
{ "format": 1, "emitters": { "minecraft:torch": "#FFB060", "minecraft:soul_torch": "#60D0FF" } }
```

The engine also reads the existing Colorful Lighting format at `assets/<ns>/light/emitters.json` (a flat map of `"ns:block"` and `"ns:block[prop=value]"` to `#RRGGBB`). Flight Goggles Compat already ships 340 entries in that file. Those entries are used as they are and take precedence over engine defaults for the same state. See [07-flight-goggles-compat-lighting.md](07-flight-goggles-compat-lighting.md).

## 7. Environments and probes

An environment definition sets sky model parameters, fog density and height falloff, cloud layers, water absorption and scattering colours, and ambient terms. It is selected by dimension, with optional per-biome overrides that blend by biome the way vanilla blends water colour.

Probe files place authored reflection probes for builds that want exact interiors. Automatic probes cover everything else.

## 8. Extensibility

- Unknown fields in any file are ignored with a single warning per file, so newer packs load on older engines.
- New material fields get defaults in the base materials.
- Mods can supply all of the above in their own assets; no code API is required to give a modded block a material. A Java API for materials generated at runtime is reserved but not part of phases 1 to 12.

## 9. GPU representation

- Material table: one storage buffer, 32 bytes per row, updated only on resource reload.
- Atlases: albedo (vanilla's), normal, material. Same UVs. Mip chains are generated per sprite so mips do not bleed across sprite borders.
- G-buffer packing is defined once in `lib/packing.glsl` and mirrored by a Java class with a round-trip unit test.
