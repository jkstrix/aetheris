// One step of spreading the Nether's heat volume, for one cell: what nether/heat.comp (a compute pass) and
// nether/heat.frag (the same step as a fragment pass, where there is no compute: OpenGL 4.1) both run. Whoever includes
// this says how a seed's byte is read (seedByte) and where the answer goes.

// the last step's result
layout(binding = 0) uniform sampler2D uPrevious;

layout(std140, binding = 0) uniform HeatSpread {
	// xyz: the window's lowest section, in the world's sections
	ivec4 uOrigin;
	// xyz: how many cells the window has moved since the last step's result (now less then); w: 1 when there is no last
	// result to read
	ivec4 uShift;
};

const ivec3 CELLS = ivec3(128, 48, 128);
// What is left of the light and of the heat after two blocks: sideways, going up, going down.
const float LIGHT_SIDE = 0.72, LIGHT_UP = 0.80, LIGHT_DOWN = 0.62;
const float HEAT_SIDE = 0.55, HEAT_UP = 0.90, HEAT_DOWN = 0.30;

// Where a cell of the window lies in the flat layout.
ivec2 laidOut(ivec3 cell) {
	return ivec2((cell.y & 7) * CELLS.x + cell.x, (cell.y >> 3) * CELLS.z + cell.z);
}

// The seed at this place among all the seeds' bytes (bits 0 to 3: how many of the cell's eight blocks are lava; 4: some of
// it is falling; 5: it is solid): from wherever the includer keeps them.
uint seedByte(int index);

uint seedAt(ivec3 cell) {
	ivec3 world = uOrigin.xyz * 8 + cell;
	ivec3 section = world >> 3;
	ivec3 slot = ivec3(((section.x % 16) + 16) % 16, ((section.y % 6) + 6) % 6, ((section.z % 16) + 16) % 16);
	ivec3 within = world & 7;
	int index = ((slot.y * 16 + slot.z) * 16 + slot.x) * 512 + (within.y * 8 + within.z) * 8 + within.x;
	return seedByte(index);
}

// What a cell of this window held after the last step; nothing outside the window then, or with no last step.
vec2 before(ivec3 cell) {
	ivec3 was = cell + uShift.xyz;
	if (uShift.w != 0 || any(lessThan(was, ivec3(0))) || any(greaterThanEqual(was, CELLS)))
		return vec2(0.0);
	return texelFetch(uPrevious, laidOut(was), 0).rg;
}

// The step at one cell of the window: the lava light that reaches it, and how hot it is.
vec2 heatStep(ivec3 cell) {
	uint seed = seedAt(cell);
	float lava = float(seed & 15u) / 8.0;
	bool falling = (seed & 16u) != 0u, solid = (seed & 32u) != 0u;
	if (solid && lava <= 0.0)
		return vec2(0.0);
	// lava's own cells: its light, and the heat of what it pours (a fall is the hottest thing there is)
	float light = lava > 0.0 ? 0.55 + 0.45 * lava : 0.0;
	float heat = lava > 0.0 ? (falling ? 1.0 : 0.8) : 0.0;
	for (int side = 0; side < 4; side++) {
		ivec3 way = side == 0 ? ivec3(1, 0, 0) : side == 1 ? ivec3(-1, 0, 0) : side == 2 ? ivec3(0, 0, 1) : ivec3(0, 0, -1);
		vec2 there = before(cell + way);
		light = max(light, there.x * LIGHT_SIDE);
		heat = max(heat, there.y * HEAT_SIDE);
	}
	vec2 under = before(cell - ivec3(0, 1, 0)), over = before(cell + ivec3(0, 1, 0));
	light = max(light, max(under.x * LIGHT_UP, over.x * LIGHT_DOWN));
	heat = max(heat, max(under.y * HEAT_UP, over.y * HEAT_DOWN));
	return vec2(light, heat);
}
