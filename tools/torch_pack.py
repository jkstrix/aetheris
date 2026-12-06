"""Writes the built-in torch pack (src/main/resources/resourcepacks/torches): the torch, wall torch, soul torch and soul
wall torch with a flame whose own pixels give off light (each flame element is full bright, NeoForge's neoforge_data),
and the hand's torches as the same 3D model, flat in the inventory. The stick is the game's own torch texture, so a
resource pack that changes the stick changes ours.

The flame is four upright planes crossed in a star over a glowing ember at the stick's top, each showing a flame drawn
here frame by frame: a teardrop that sways, licks upward and breaks at its tip, white-hot at its root through yellow and
orange to red. Its texture has about three texels to the model's pixel, so its outline is soft and alive rather than blocky. On
the wall torch the stick leans as the game's does and the flame still stands upright over its end.

The owner, 2026-12-06: "I want new models with a flame that has light emission ... also for soul torches"; then, of the
first voxel flame: "the flame needs to be less blocky, more organic".

    python tools/torch_pack.py
"""
import json
import math
from pathlib import Path

from PIL import Image

PACK = Path(__file__).resolve().parent.parent / "src/main/resources/resourcepacks/torches"

# ---------------------------------------------------------------------------------------------------------- the flame
# A frame is 16 texels wide and 32 high, shown on a plane 5 of the model's pixels wide and 10 high.
WIDE, HIGH = 16, 32
FRAMES = 16

PALETTES = {
	"torch": [
		# from the coolest edge to the hottest core
		(150, 34, 8), (206, 64, 10), (240, 112, 18), (255, 160, 34), (255, 206, 72), (255, 238, 150), (255, 252, 226),
	],
	"soul_torch": [
		(18, 58, 110), (24, 98, 150), (38, 150, 196), (78, 202, 232), (130, 232, 248), (190, 248, 255), (236, 255, 255),
	],
}
# how tall each flame stands in its frame, of the whole (the soul flame burns a little lower and steadier)
# The ember has a texture of its own (the flame's frames are shown whole on its planes, so nothing else may be in them):
# glowing coal, two texels across and two down on each side, the top its whole four, hotter where the flame stands.
EMBER_SIDE, EMBER_TOP = (7, 8, 9, 10), (7, 7, 9, 9)
EMBER_SIDE_STEPS = [[3, 2], [1, 2]]
EMBER_TOP_STEPS = [[2, 4], [4, 3]]
REACH = {"torch": 0.84, "soul_torch": 0.74}
SWAY = {"torch": 1.0, "soul_torch": 0.7}


def flame_heat(x, y, frame, reach, sway):
	"""How hot the flame is at a texel's centre ({x} across, {y} up from the bottom, both 0 to 1), 0 outside it."""
	t = frame / FRAMES
	tau = 2 * math.pi
	# the tip rises and falls
	top = reach * (1 + 0.06 * math.sin(tau * t) + 0.04 * math.sin(tau * (3 * t) + 1.3))
	h = y / top
	if h >= 1.0:
		# a lick torn off the tip, rising, now and then
		lick_at = (t * 2.0) % 1.0
		lick_y = top + (1.0 - top) * lick_at * 0.9
		lick_x = 0.5 + 0.12 * sway * math.sin(tau * (t * 2 + 0.3))
		radius = 0.07 * (1 - lick_at) * (1.0 if math.sin(tau * t * 2 + 0.6) > -0.2 else 0.0)
		d = math.hypot((x - lick_x) * 1.4, (y - lick_y) * 0.7)
		return max(0.0, 0.35 * (1 - d / radius)) if radius > 0 else 0.0
	# the outline: wider than the ember even at the root (about 3 of the model's pixels to its 2), widest a little
	# over a quarter of the way up (about 3.7), drawn to a point. The owner: "flames need to be a little wider than the base"
	width = 0.47 * (min(1.0, (h + 0.22) / 0.5) ** 0.5) * (1 - h) ** 0.7
	# it sways more the higher it goes, in waves running up it
	lean = sway * (h ** 1.4) * (0.10 * math.sin(tau * (1.3 * h - t)) + 0.05 * math.sin(tau * (2.7 * h - 2 * t) + 1.7))
	width *= 1 + 0.12 * math.sin(tau * (2.2 * h - 2 * t) + 0.4)
	d = abs(x - 0.5 - lean)
	if width <= 0 or d >= width:
		return 0.0
	across = 1 - d / width
	# hottest low in the middle; cooling outward and upward
	return across ** 0.8 * (1 - 0.55 * h)


def draw_frame(colours, frame, reach, sway):
	image = Image.new("RGBA", (WIDE, HIGH), (0, 0, 0, 0))
	for py in range(HIGH):
		for px in range(WIDE):
			heat = flame_heat((px + 0.5) / WIDE, 1 - (py + 0.5) / HIGH, frame, reach, sway)
			if heat <= 0.04:
				continue
			step = min(len(colours) - 1, int(heat * len(colours) * 1.05))
			image.putpixel((px, py), colours[step] + (255,))
	return image


def write_ember(name):
	"""The ember's texture: coal glowing in the flame's colours, the sides' lower row darkest (where it meets the stick)."""
	colours = PALETTES[name]
	image = Image.new("RGBA", (16, 16), colours[0] + (255,))
	for y, row in enumerate(EMBER_SIDE_STEPS):
		for x, step in enumerate(row):
			image.putpixel((EMBER_SIDE[0] + x, EMBER_SIDE[1] + y), colours[step] + (255,))
	for y, row in enumerate(EMBER_TOP_STEPS):
		for x, step in enumerate(row):
			image.putpixel((EMBER_TOP[0] + x, EMBER_TOP[1] + y), colours[step] + (255,))
	image.save(PACK / f"assets/aetheris/textures/block/{name}_ember.png")


def write_texture(name):
	strip = Image.new("RGBA", (WIDE, HIGH * FRAMES), (0, 0, 0, 0))
	for frame in range(FRAMES):
		strip.paste(draw_frame(PALETTES[name], frame, REACH[name], SWAY[name]), (0, HIGH * frame))
	path = PACK / f"assets/aetheris/textures/block/{name}_flame.png"
	path.parent.mkdir(parents=True, exist_ok=True)
	strip.save(path)
	write_json(path.with_name(path.name + ".mcmeta"), {"animation": {"frametime": 1, "height": HIGH, "interpolate": False}})


# --------------------------------------------------------------------------------------------------------- the models
LIT = {"block_light": 15, "sky_light": 15}
STICK_LENGTH = 8
# (the owner, of the flame on 4 by 8: "still needs to be bigger")
FLAME_WIDE, FLAME_HIGH = 5, 10
# where the flame's feet are, along the stick from its foot: a pixel below the stick's top, so the flame wraps it (the
# owner: "the flames should start a little lower")
FLAME_FOOT = STICK_LENGTH - 0.5


def element(lo, hi, faces, lit, rotation=None):
	made = {"from": [round(v, 4) for v in lo], "to": [round(v, 4) for v in hi], "shade": False,
		"faces": {side: {"uv": list(uv), "texture": texture} for side, (uv, texture) in faces.items()}}
	if rotation:
		made["rotation"] = rotation
	if lit:
		made["neoforge_data"] = LIT
	return made


def stick_and_ember(base_x, base_y, rotation):
	"""The stick, and on its top the ember: the flame's root, glowing."""
	sides = ("north", "south", "east", "west")
	stick = element((base_x - 1, base_y, 7), (base_x + 1, base_y + STICK_LENGTH, 9),
		{**{s: ((7, 8, 9, 16), "#torch") for s in sides}, "down": ((7, 13, 9, 15), "#torch")}, False, rotation)
	ember = element((base_x - 1, base_y + STICK_LENGTH, 7), (base_x + 1, base_y + STICK_LENGTH + 1, 9),
		{**{s: (EMBER_SIDE, "#ember") for s in sides}, "up": (EMBER_TOP, "#ember")}, True, rotation)
	return [stick, ember]


def flame(cx, y0):
	"""Four upright planes crossed in a star, centred on ({cx}, 8) with their feet at {y0}."""
	half = FLAME_WIDE / 2
	y1 = y0 + FLAME_HIGH
	whole, mirrored = (0, 0, 16, 16), (16, 0, 0, 16)
	planes = [
		element((cx - half, y0, 8), (cx + half, y1, 8), {"north": (whole, "#flame"), "south": (whole, "#flame")}, True),
		element((cx, y0, 8 - half), (cx, y1, 8 + half), {"east": (mirrored, "#flame"), "west": (mirrored, "#flame")}, True),
	]
	for angle, uv in ((45, mirrored), (-45, whole)):
		planes.append(element((cx - half, y0, 8), (cx + half, y1, 8), {"north": (uv, "#flame"), "south": (uv, "#flame")}, True,
			{"origin": [cx, y0, 8], "axis": "y", "angle": angle}))
	return planes


def write_json(path, value):
	path.parent.mkdir(parents=True, exist_ok=True)
	path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8", newline="\n")


# as the game's flat items are held (item/generated), but smaller and higher in the first person, where the flame is
# close: the torch is where the old one was in the hand
HELD_DISPLAY = {
	"ground": {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5]},
	"head": {"rotation": [0, 180, 0], "translation": [0, 13, 7], "scale": [1, 1, 1]},
	"thirdperson_righthand": {"rotation": [0, 0, 0], "translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55]},
	"firstperson_righthand": {"rotation": [0, -90, 25], "translation": [1.13, 4.6, 1.13], "scale": [0.5, 0.5, 0.5]},
	"fixed": {"rotation": [0, 180, 0], "scale": [1, 1, 1]},
}


def main():
	block = PACK / "assets/aetheris/models/block"
	# the standing torch: the ember's top at 9, the flame wrapping the stick's top
	write_json(block / "template_flame_torch.json", {"ambientocclusion": False, "textures": {"particle": "#torch"},
		"elements": stick_and_ember(8, 0, None) + flame(8, FLAME_FOOT)})
	# the wall torch: its stick's foot at the wall, leaning out as the game's does; the flame upright over its end
	angle = math.radians(22.5)
	end = FLAME_FOOT
	lean = {"origin": [0, 3.5, 8], "axis": "z", "angle": -22.5}
	write_json(block / "template_flame_torch_wall.json", {"ambientocclusion": False, "textures": {"particle": "#torch"},
		"elements": stick_and_ember(0, 3.5, lean) + flame(end * math.sin(angle), 3.5 + end * math.cos(angle))})
	item = PACK / "assets/aetheris/models/item"
	write_json(item / "template_flame_torch.json", {
		"parent": "aetheris:block/template_flame_torch", "gui_light": "front", "display": HELD_DISPLAY})
	for name in PALETTES:
		write_texture(name)
		write_ember(name)
		textures = {"torch": f"minecraft:block/{name}", "flame": f"aetheris:block/{name}_flame", "ember": f"aetheris:block/{name}_ember"}
		write_json(PACK / f"assets/minecraft/models/block/{name}.json",
			{"parent": "aetheris:block/template_flame_torch", "textures": textures})
		write_json(PACK / f"assets/minecraft/models/block/{name.replace('torch', 'wall_torch')}.json",
			{"parent": "aetheris:block/template_flame_torch_wall", "textures": textures})
		# in the hand, on the ground, in a frame: the 3D torch; in the inventory: the game's flat picture
		write_json(PACK / f"assets/minecraft/models/item/{name}.json", {
			"loader": "neoforge:separate_transforms",
			"gui_light": "front",
			"base": {"parent": "aetheris:item/template_flame_torch", "textures": textures},
			"perspectives": {"gui": {"parent": "minecraft:item/generated", "textures": {"layer0": f"minecraft:block/{name}"}}},
		})
	write_json(PACK / "pack.mcmeta", {"pack": {"pack_format": 34, "description": [
		{"text": "Aetheris", "color": "gold"}, {"text": "\nTorches with a flame that lights", "color": "gray"}]}})
	write_icon()


def write_icon():
	"""The pack's picture: the torch and the soul torch side by side, their flames as drawn, on sticks."""
	icon = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
	brown = [(159, 127, 80), (109, 87, 54)]
	for left, name in ((10, "torch"), (38, "soul_torch")):
		for y in range(28):
			for x in range(8):
				icon.putpixel((left + 4 + x, 63 - y), brown[x // 4] + (255,))
		frame = draw_frame(PALETTES[name], 0, REACH[name], SWAY[name]).resize((16, 32))
		icon.alpha_composite(frame, (left, 63 - 28 - 32 + 4))
	icon.resize((128, 128), Image.NEAREST).save(PACK / "pack.png")


if __name__ == "__main__":
	main()
