// One step of the foam where waterfalls land, for a cell of the field: what water/foam.comp (a compute pass) and
// water/foam.frag (the same step as a fragment pass, where there is no compute: OpenGL 4.1) both run. Whoever includes
// this says how the window's blocks are read (blockAt) and where the two answers go.

// the last step's field: r how much foam, 0 to 1; g the push; a the water's height (its block y, modulo 1024), or -1 where
// there is none
layout(binding = 0) uniform sampler2D uPrevious;

const int POKES = 16;

layout(std140, binding = 0) uniform FoamStep {
	// xy: the window's first cell, in the world's cells (two to a block); zw: the last step's
	ivec4 uWindow;
	// x: how many pokes; y: 1 to begin every cell empty (the first step, or after the field was off)
	ivec4 uCount;
	// x: how much of a cell's foam is shared with its neighbours; y: what is kept of it each step; z: the game's clock;
	// w: how long a step is, in seconds
	vec4 uStep;
	// x: how much of a cell's push is shared with its neighbours; y: what is kept of it each step; z: how fast foam runs
	// down the push, in blocks a second for a fall of one a cell; w: how fast the game's flow at its fullest carries it
	vec4 uPush;
	// Where something moves through the water: xy its middle, in the world's cells from the window's first; z how wide,
	// in cells; w how hard, 0 to 1
	vec4 uPoke[POKES];
	// x: the height of the water it is in (its block y)
	vec4 uPokeMore[POKES];
};

const int CELLS = 256, BLOCKS = 128;
const int NO_WATER = -2147483647;
// how many blocks higher or lower water beside a cell may be and still be the same water, run down over an edge
const int STEP_MOST = 6;

// A cell's block of the window: x the height (the world's block y) of the water there that foam may lie on, or NO_WATER;
// y, in its low byte how much foam is made there, 0 to 255, and in the next two the game's flow there east and south.
// From wherever the includer keeps the window's blocks.
ivec2 blockAt(ivec2 cell);

bool inWindow(ivec2 cell) {
	ivec2 within = cell - uWindow.xy;
	return all(greaterThanEqual(within, ivec2(0))) && all(lessThan(within, ivec2(CELLS)));
}

// The last step's foam and push at a cell of the world (none where it was outside the last step's window).
vec2 before(ivec2 cell) {
	ivec2 within = cell - uWindow.zw;
	if (uCount.y != 0 || any(lessThan(within, ivec2(0))) || any(greaterThanEqual(within, ivec2(CELLS))))
		return vec2(0.0);
	return texelFetch(uPrevious, cell & (CELLS - 1), 0).rg;
}

// A neighbour's foam and push, or this cell's own where the neighbour is not the same water.
vec2 neighbour(ivec2 cell, int height, vec2 own) {
	if (!inWindow(cell))
		return own;
	int there = blockAt(cell).x;
	if (there == NO_WATER || abs(there - height) > STEP_MOST)
		return own;
	return before(cell);
}

// How a landing pulses, 0.55 to 1: two slow beats, their turn set by where the landing is, so that the columns of one
// wide fall keep time and falls apart from each other do not (integration.terrain.WaterfallSpray's pulse is the same, for
// the spray thrown up to come with the foam's surge). Both beats divide the clock's 180 seconds.
float pulse(ivec2 block, float time) {
	float turn = float(((block.x >> 2) * 7 + (block.y >> 2) * 13) & 15) / 16.0;
	return 0.55 + 0.45 * (0.5 + 0.5 * sin(6.2831853 * (time / 2.4 + turn))) * (0.65 + 0.35 * sin(6.2831853 * (time / 4.5 + turn * 3.0)));
}

// The step at one slot of the field's texture. next: this step's field there (r how much foam, g the push, a the water's
// height). surface: what the water's surface reads (r how much foam, gb which way it is carried, a the water's height, or
// -1 where there is none).
void foamStep(ivec2 slot, out vec4 next, out vec4 surface) {
	// the world's cell this slot of the texture holds: the one in the window whose place modulo 256 it is
	ivec2 cell = uWindow.xy + ((slot - uWindow.xy) & (CELLS - 1));
	ivec2 block = blockAt(cell);
	int height = block.x;
	if (height == NO_WATER) {
		next = vec4(0.0, 0.0, 0.0, -1.0);
		surface = vec4(0.0, 0.0, 0.0, -1.0);
		return;
	}
	vec2 was = before(cell);
	vec2 east = neighbour(cell + ivec2(1, 0), height, was), west = neighbour(cell - ivec2(1, 0), height, was);
	vec2 south = neighbour(cell + ivec2(0, 1), height, was), north = neighbour(cell - ivec2(0, 1), height, was);

	// which way the foam here is carried, in blocks a second: down the push, and with the game's flow
	vec2 flow = (vec2((block.y >> 8) & 255, (block.y >> 16) & 255) - 128.0) / 127.0;
	vec2 carried = -vec2(east.y - west.y, south.y - north.y) * 0.5 * uPush.z + flow * uPush.w;
	carried *= min(1.0, 3.0 / max(length(carried), 1.0e-4));

	// the foam that is carried here this step: from the cells it comes from, by how far it comes
	vec2 from = -carried * uStep.w * 2.0;
	ivec2 alongX = ivec2(from.x > 0.0 ? 1 : -1, 0), alongZ = ivec2(0, from.y > 0.0 ? 1 : -1);
	vec2 share = min(abs(from), vec2(1.0));
	float fromX = from.x > 0.0 ? east.x : west.x, fromZ = from.y > 0.0 ? south.x : north.x;
	float fromBoth = neighbour(cell + alongX + alongZ, height, was).x;
	float foam = mix(mix(was.x, fromX, share.x), mix(fromZ, fromBoth, share.x), share.y);
	// shared a little with its neighbours, and thinning
	foam = mix(foam, 0.25 * (east.x + west.x + south.x + north.x), uStep.x) * uStep.y;
	// the push spreads out and dies away
	float push = mix(was.y, 0.25 * (east.y + west.y + south.y + north.y), uPush.x) * uPush.y;

	// where a fall lands: foam made, more and less as it pulses, and the water pushed (steadily, so that what is carried
	// off is not pulled back between pulses)
	float made = float(block.y & 255) / 255.0;
	if (made > 0.0) {
		foam = max(foam, made * pulse(cell >> 1, uStep.z));
		push = max(push, made);
	}
	// where something moves through the water: the foam under it gone, and the water pushed aside
	vec2 middle = vec2(cell - uWindow.xy) + 0.5;
	for (int i = 0; i < uCount.x; i++) {
		if (abs(int(uPokeMore[i].x) - height) > 1)
			continue;
		float away = distance(middle, uPoke[i].xy);
		if (away < uPoke[i].z) {
			float within = 0.5 + 0.5 * cos(3.14159265 * away / uPoke[i].z);
			foam *= 1.0 - 0.6 * within * uPoke[i].w;
			push = max(push, 0.6 * within * uPoke[i].w);
		}
	}
	foam = clamp(foam, 0.0, 1.0);
	push = clamp(push, 0.0, 1.0);
	next = vec4(foam, push, 0.0, float(height & 1023));
	surface = vec4(foam, carried, float(height & 1023));
}
