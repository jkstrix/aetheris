# The site: a floor 48 by 24, three blocks thick, with six stations along it. Its corner is where this is run.
kill @e[tag=aetheris_s1]
fill ~0 ~-2 ~0 ~47 ~0 ~23 smooth_stone
fill ~0 ~1 ~0 ~47 ~9 ~23 air

# 1. Materials: blocks whose textures in the resource pack carry a normal map or a specular map
fill ~1 ~1 ~5 ~1 ~3 ~5 gold_block
fill ~2 ~1 ~5 ~2 ~3 ~5 diamond_block
fill ~3 ~1 ~5 ~3 ~3 ~5 raw_iron_block
fill ~4 ~1 ~5 ~4 ~3 ~5 polished_deepslate
fill ~5 ~1 ~5 ~5 ~3 ~5 packed_ice
fill ~6 ~1 ~5 ~6 ~3 ~5 blue_ice
fill ~1 ~0 ~6 ~6 ~0 ~10 polished_deepslate
setblock ~3 ~1 ~14 oak_sign[rotation=0]{front_text:{messages:['{"text":"1"}','{"text":"Materials"}','{"text":""}','{"text":""}']}}

# 2. Creatures and the hand: three in the sun, three under a roof
summon sheep ~10 ~1 ~7 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
summon cow ~11 ~1 ~10 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
summon armor_stand ~9 ~1 ~10 {Tags:["aetheris_s1"]}
fill ~12 ~5 ~4 ~15 ~5 ~11 oak_planks
fill ~12 ~1 ~4 ~15 ~4 ~4 oak_planks
summon villager ~13 ~1 ~7 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
summon pig ~14 ~1 ~9 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
summon armor_stand ~14 ~1 ~6 {Tags:["aetheris_s1"]}
setblock ~11 ~1 ~14 oak_sign[rotation=0]{front_text:{messages:['{"text":"2"}','{"text":"Creatures"}','{"text":"and the hand"}','{"text":""}']}}

# 3. Light sources: a dark room with a warm, a blue, a red and a cool light, and a post to throw shadows
fill ~17 ~1 ~4 ~23 ~5 ~12 deepslate_bricks hollow
fill ~20 ~1 ~12 ~20 ~2 ~12 air
setblock ~18 ~1 ~6 torch
setblock ~22 ~1 ~6 soul_lantern
setblock ~18 ~1 ~10 redstone_torch
setblock ~22 ~1 ~10 sea_lantern
fill ~20 ~1 ~8 ~20 ~2 ~8 oak_fence
summon armor_stand ~21 ~1 ~9 {Tags:["aetheris_s1"]}
summon pig ~19 ~1 ~7 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
setblock ~19 ~1 ~14 oak_sign[rotation=0]{front_text:{messages:['{"text":"3"}','{"text":"Light sources"}','{"text":"(go in)"}','{"text":""}']}}

# 4. Reflections: still water with coloured pillars behind it, and a pane of glass to look through
fill ~25 ~-1 ~5 ~31 ~0 ~10 water
fill ~25 ~1 ~4 ~25 ~4 ~4 red_concrete
fill ~27 ~1 ~4 ~27 ~4 ~4 yellow_concrete
fill ~29 ~1 ~4 ~29 ~4 ~4 blue_concrete
fill ~31 ~1 ~4 ~31 ~4 ~4 lime_concrete
fill ~25 ~1 ~12 ~27 ~3 ~12 glass
setblock ~28 ~1 ~14 oak_sign[rotation=0]{front_text:{messages:['{"text":"4"}','{"text":"Reflections"}','{"text":""}','{"text":""}']}}

# 5. Waves and the shore: a wider pool with a rock in it
fill ~33 ~-1 ~4 ~39 ~0 ~16 water
fill ~36 ~-1 ~10 ~36 ~1 ~10 stone
setblock ~36 ~1 ~19 oak_sign[rotation=0]{front_text:{messages:['{"text":"5"}','{"text":"Waves and"}','{"text":"the shore"}','{"text":""}']}}

# 6. Lava as a light: a pool of it before a wall, with a cow beside it
fill ~41 ~0 ~5 ~46 ~0 ~8 lava
fill ~41 ~1 ~4 ~46 ~4 ~4 stone_bricks
summon cow ~43 ~1 ~11 {NoAI:1b,Tags:["aetheris_s1"],PersistenceRequired:1b}
setblock ~43 ~1 ~14 oak_sign[rotation=0]{front_text:{messages:['{"text":"6"}','{"text":"Lava"}','{"text":"as a light"}','{"text":""}']}}
