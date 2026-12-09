// One step of the ripples on the water round the camera, for a cell of the field: what water/ripples.comp (a compute
// pass) and water/ripples.frag (the same step as a fragment pass, where there is no compute: OpenGL 4.1) both run. Whoever
// includes this says how the window's heights are read (surfaceAt) and where the two answers go.

// the last step's field: r how far the surface is above its rest, in blocks; g how fast that changes, a step; b foam; a the
// water's height as below
layout(binding = 0) uniform sampler2D uPrevious;

const int POKES = 32;

layout(std140, binding = 0) uniform RippleStep {
	// xy: the window's first cell, in the world's cells (four to a block); zw: the last step's
	ivec4 uWindow;
	// x: how many pokes; y: 1 to begin every cell at rest (the first step, or after the field was off)
	ivec4 uCount;
	// x: how hard a cell is pulled towards its neighbours ((speed * step / cell)^2); y: what is kept of the motion each step;
	// z: what is kept of the foam each step
	vec4 uStep;
	// Where each poke is: xy its middle, in the world's cells from the window's first; z how wide it is, in cells; w how far it
	// pushes the surface down, in blocks
	vec4 uPoke[POKES];
	// x: how much foam it lays; y: the height of the water it falls in (its block y)
	vec4 uPokeMore[POKES];
};

const int CELLS = 256, BLOCKS = 64;
const int NO_WATER = -2147483647;

// The height (the world's block y) of the top of the water that ripples at a cell's block, or NO_WATER: from wherever the
// includer keeps the window's heights.
int surfaceAt(ivec2 cell);

bool inWindow(ivec2 cell) {
	ivec2 within = cell - uWindow.xy;
	return all(greaterThanEqual(within, ivec2(0))) && all(lessThan(within, ivec2(CELLS)));
}

// The last step's field at a cell of the world (nothing where it was outside the last step's window).
vec4 before(ivec2 cell) {
	ivec2 within = cell - uWindow.zw;
	if (uCount.y != 0 || any(lessThan(within, ivec2(0))) || any(greaterThanEqual(within, ivec2(CELLS))))
		return vec4(0.0);
	return texelFetch(uPrevious, cell & (CELLS - 1), 0);
}

// A neighbour's level, or this cell's own where the neighbour is not the same water (so the ripple is turned back there).
float neighbour(ivec2 cell, int height, float own) {
	if (!inWindow(cell) || surfaceAt(cell) != height)
		return own;
	return before(cell).r;
}

// A neighbour's foam, or this cell's own where the neighbour is not the same water (so foam does not leak away at a wall).
float neighbourFoam(ivec2 cell, int height, float own) {
	if (!inWindow(cell) || surfaceAt(cell) != height)
		return own;
	return before(cell).b;
}

// The step at one slot of the field's texture. next: this step's field there (r how far the surface is above its rest, g
// how fast that changes, b foam, a the water's height). surface: what the water's surface reads (rg how steeply it rises
// east and south, b foam, a the height of the water there, or -1 where there is none).
void rippleStep(ivec2 slot, out vec4 next, out vec4 surface) {
	// the world's cell this slot of the texture holds: the one in the window whose place modulo 256 it is
	ivec2 cell = uWindow.xy + ((slot - uWindow.xy) & (CELLS - 1));
	int height = surfaceAt(cell);
	if (height == NO_WATER) {
		next = vec4(0.0, 0.0, 0.0, -1.0);
		surface = vec4(0.0, 0.0, 0.0, -1.0);
		return;
	}
	vec4 was = before(cell);
	float level = was.r, moving = was.g, foam = was.b;
	float east = neighbour(cell + ivec2(1, 0), height, level), west = neighbour(cell - ivec2(1, 0), height, level);
	float south = neighbour(cell + ivec2(0, 1), height, level), north = neighbour(cell - ivec2(0, 1), height, level);

	// pulled towards the neighbours' level, losing a little each step, and settling slowly back to rest
	moving = (moving + uStep.x * (east + west + south + north - 4.0 * level)) * uStep.y;
	level = (level + moving) * 0.998;
	// foam fades, and spreads a little
	foam = mix(foam, 0.25 * (neighbourFoam(cell + ivec2(1, 0), height, foam) + neighbourFoam(cell - ivec2(1, 0), height, foam)
		+ neighbourFoam(cell + ivec2(0, 1), height, foam) + neighbourFoam(cell - ivec2(0, 1), height, foam)), 0.04) * uStep.z;

	// this step's pokes: the surface pushed down in a round dip, smooth to its edge
	vec2 middle = vec2(cell - uWindow.xy) + 0.5;
	for (int i = 0; i < uCount.x; i++) {
		if (abs(int(uPokeMore[i].y) - height) > 1)
			continue;
		float away = distance(middle, uPoke[i].xy);
		if (away < uPoke[i].z) {
			float share = 0.5 + 0.5 * cos(3.14159265 * away / uPoke[i].z);
			level -= uPoke[i].w * share;
			foam = max(foam, uPokeMore[i].x * share);
		}
	}
	level = clamp(level, -1.0, 1.0);
	foam = clamp(foam, 0.0, 1.0);
	next = vec4(level, moving, foam, float(height & 1023));
	// (how steeply it rises, from the last step's levels round it: a step behind, which is not to be seen)
	surface = vec4((east - west) * 2.0, (south - north) * 2.0, foam, float(height & 1023));
}
