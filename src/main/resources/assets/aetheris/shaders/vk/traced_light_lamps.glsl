// Put into the ray shader (traced_light.comp) by TracedSun, with LampKeeping's numbers where their names stand marked.
// ---- the lamps' rays, kept where they can be (gfx.vk.LampKeeping; docs/phases/15-the-lamps-rays.md)
//
// A lamp does not move, and nor does most of the world. A lamp's ray is split where it leaves a sphere of NEAR_REACH
// round the lamp's middle. Within it, a picture made by rays by the lamps' own rules says for each way out of the lamp
// what share of its little ball a ray to a pixel that way is stopped from; a pixel draws its answer from that share,
// with a grain of its own each frame, as its ray's place on the ball was chosen afresh each frame. Beyond it, a ray
// that passes through no block in which anything a ray could meet lies cannot be stopped there, and is not sent; any
// other is sent from the sphere on, everything counting as it did there.
const int NEAR_SIZE = %NEAR_SIZE%, NEAR_SAMPLES = %NEAR_SAMPLES%, NEAR_TEXELS = %NEAR_TEXELS%;
const float NEAR_REACH = %NEAR_REACH%, NEAR_MEET = %NEAR_MEET%;
// (a share is kept in sixteen bits, of NEAR_WHOLE; NEAR_UNKNOWN for a texel not to be believed)
const uint NEAR_UNKNOWN = 0xFFFFu;
const float NEAR_WHOLE = 65534.0;
// Or, by default (review LMP9), in eight bits, of NEAR_WHOLE_NARROW, NEAR_UNKNOWN_NARROW for not to be believed: a texel's
// two shares in sixteen bits, two texels to a word (the one of even column in the low half). A share is made from 48 places
// on the ball, so it has some 48 steps to tell apart, and is used only as the chance of a yes or a no: 254 steps are off it
// by at most a fifth of a percent of that chance, under what the pictures already differ from whole rays by (0.3 to 0.9%).
// Half the memory (12.6 MB of 25.2 for the 64 pictures), and a read of a texel takes half the bytes. Which, the frame's
// word cells.w says (LampKeeping.WIDE_PICTURES): 1 for sixteen bits, as before.
const uint NEAR_UNKNOWN_NARROW = 0xFFu;
const float NEAR_WHOLE_NARROW = 254.0;
const int WINDOW = %WINDOW%, SECTION_WORDS = %SECTION_WORDS%, WRAP = %WRAP%, KEPT_LAMPS = %LAMPS%;
const int MODE_NEAR = %MODE_NEAR%;
const float TIE = %TIE%;
// (the words of what lies near each lamp: LampKeeping's SHAPES_NOW and the rest)
const int SHAPES_MADE = %SHAPES_MADE%, TERRAIN_NOW = %TERRAIN_NOW%, TERRAIN_MADE = %TERRAIN_MADE%, TRUST = %TRUST%;
const int SEEN = %SEEN%;
const uint TRUST_PICTURE = %TRUST_PICTURE%u, TRUST_MOVERS = %TRUST_MOVERS%u;
const uint ENTRY_APART = %ENTRY_APART%u, MASK_SHAPES = %MASK_SHAPES%u;
const int MOVER_BOX = %MOVER_BOX%;
const int OWN_MOVERS = %OWN_MOVERS%;
const float OWN_MOVERS_REACH = %OWN_MOVERS_REACH%;
const uint MASK_PARTS = %MASK_PARTS%u;

layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
	uint word[];
};

// For each light of the frame: the picture kept for it (NO_SLOT, all bits set, for none), and 1 when the CPU says it
// may be read (made, and no section near the lamp waiting to be built), and why not where it may not (WHY_). Whether it
// stands for what lies near the lamp now is the comparison's to say (the keeping shader's JOB_COMPARE, into TRUST).
struct KeptLamp {
	uint slot;
	uint ready;
	uint why;
	uint volume;    // unused (the lamps' volumes', gone: open item RT30)
};
struct KeptFrame {
	uvec4 maps;     // xy: the lamps' pictures, zw: the terrain's grid (addresses)
	uvec4 grids;    // xy: the shapes' grid, zw: what lies near each lamp (LampKeeping's SHAPES_NOW and the rest)
	ivec4 window;   // xyz: the section the window is round; w: 1 while the lamps' rays are kept
	ivec4 offset;   // xyz: the camera's block less the window's first block; w: how many lights
	uvec4 feedback; // xy: where the rays count what they found (LampKeeping's SEEN words), 0 for nowhere; z: 1 where cells holds
	                // the light grid's lists (review LMP4; it held the switches to compare, gone: open item RT30); w: the faint
	                // lamps' share (a float: a lamp giving a rough pixel less of its lamps' light is asked in turn, review LMP6:
	                // the setting tracedFaintLamps), 0 for none
	uvec4 cells;    // xy: where the light grid's lists are (LightCells, LampKeeping.tellCells); z: 1 where a lamp's picture is
	                // asked before its ray is formed (keptPicture, LampKeeping.PICTURE_FIRST); w: 1 where the pictures keep a share
	                // in sixteen bits, 0 in eight (LampKeeping.WIDE_PICTURES). (The lamps' volumes and the rays' counts of how
	                // each lamp was answered were here, gone: open item RT30.)
	KeptLamp lamp[KEPT_LAMPS];
	vec4 lampAt[KEPT_LAMPS];  // where each light is from the window's first block, and how far round it the shapes count (for the keeping shader)
	uint state[%STATES%];     // 1 for a place of the window whose terrain's bits are known, by the place (each axis's section number modulo WINDOW)
};
layout(set = 0, binding = 11, std430) readonly buffer KeptFrames {
	KeptFrame kept[];
};

int keptFrameAt() {
	return frame.bases.x / MOST_INSTANCES;
}

// What every lamp's ray at a pixel reads of the frame's words, read once a pixel (keptForPixel, review LMP12): whether the
// lamps are kept this frame, where their pictures and the words of what lies near each lamp are, how far the window's first
// block is from the camera, and whether a lamp's picture is asked before its ray is formed (LampKeeping.PICTURE_FIRST, in
// cells.z). They were read again for every lamp: the compiler cannot carry them past the ray queries and the writes
// through addresses. The same numbers.
int keptOn, keptFirst;
uvec2 keptMaps, keptHashes;
vec3 keptShift;
// (and whether the pictures keep a share in sixteen bits, as before, or in eight: review LMP9)
bool keptWide;

void keptForPixel() {
	int at = keptFrameAt();
	keptOn = kept[at].window.w;
	keptMaps = kept[at].maps.xy;
	keptHashes = kept[at].grids.zw;
	keptShift = vec3(kept[at].offset.xyz) + farFrames[at].within.xyz;
	keptFirst = int(kept[at].cells.z);
	keptWide = kept[at].cells.w != 0u;
}

// The lights each cell of the renderer's light grid lists (terrain.ChosenLights; four-block cells, 32 by 16 by 32 of them),
// a bit a light (light i's bit i % 32 of number i / 32), the only ones the lighting pass reads in the cell
// (lib/lighting.glsl, directBlockLight); and the grid's corner relative to the camera. Told by TracedSun, review LMP4.
layout(buffer_reference, std430, buffer_reference_align = 16) readonly buffer LightCells {
	vec4 corner;
	uvec2 lists[];
};

// The lights the cell a place is in lists, as the lighting pass finds the cell (the same arithmetic: the place relative to
// the camera, less the corner, in fours); every bit where there are no lists, or the place is outside the grid (there the
// lighting reads no light at all, but nothing is left to be asked in turn for it).
uvec2 lampsListedAt(vec3 place) {
	int at = keptFrameAt();
	if (kept[at].feedback.z == 0u)
		return uvec2(0xFFFFFFFFu);
	LightCells cells = LightCells(kept[at].cells.xy);
	ivec3 cell = ivec3(floor((place - cells.corner.xyz) * 0.25));
	if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(32, 16, 32))))
		return uvec2(0xFFFFFFFFu);
	return cells.lists[(cell.z * 16 + cell.y) * 32 + cell.x];
}

// ---- a light's own moving parts (LMP19, the owner's decision, option 1)
//
// A Create machine with lights of its own (a lamp on its side, fire glowing in a window) has its spinning parts, drawn by
// Flywheel, right beside them. Each frame the lamp's rays met the fan's blades somewhere else, and the shadow they threw
// swept over the floor and the walls faster than the lamps' steadying (trace/lamps.comp) could follow: the light
// flickered. So Flywheel's parts do not stop a light's ray within OWN_MOVERS_REACH of where it starts, for a light with
// any of them near it (marked by the keeping shader, LampKeeping.OWN_MOVERS); farther along they stop it as before (a
// contraption going past a street lamp still throws its moving shadow), and the creatures, the block entities and the
// terrain stop it everywhere. Flywheel's parts' faces are opaque, so a query counts them without asking the shader: they
// are left out of a stretch by the query's mask. A marked light's ray is asked with every bit but theirs all the way, and
// where it goes on beyond OWN_MOVERS_REACH and nothing else stopped it, with theirs alone from there: two queries, the
// second only through Flywheel's parts' structure. A light that is not marked is asked as it always was, the same query
// with the same mask. (The switch LampKeeping.OWN_MOVERS_CAST marks none. Nor is any marked in a frame the lamps are not
// kept, aetheris.lampRaysEveryPixel: the keeping shader, which marks them, does not run then.)

// The lights marked this frame, a bit each (light i's bit i % 32 of word i / 32); none where the lamps are not kept.
uvec2 ownMoversNear() {
	int at = keptFrameAt();
	if (kept[at].window.w == 0)
		return uvec2(0u);
	KeptWords hashes = KeptWords(kept[at].grids.zw);
	return uvec2(hashes.word[uint(OWN_MOVERS)], hashes.word[uint(OWN_MOVERS + 1)]);
}

bool ownMoversOf(uvec2 marked, int i) {
	return ((i < 32 ? marked.x >> uint(i) : marked.y >> uint(i - 32)) & 1u) != 0u;
}

// Whether Flywheel's parts stop a marked light's ray beyond OWN_MOVERS_REACH along it (or beyond where its query is told
// to begin, if that is farther): the second of its two queries.
bool ownMoversBeyond(vec3 from, vec3 along, float reach) {
	if (reach <= OWN_MOVERS_REACH)
		return false;
	float before = queryFrom;
	queryFrom = max(before, OWN_MOVERS_REACH);
	bool met = blocked(from, along, reach, true, false, MASK_PARTS);
	queryFrom = before;
	return met;
}

// A lamp's ray asked as blocked(from, along, reach, true, false, mask) asks it, but for a marked light (own), whose own
// moving parts within OWN_MOVERS_REACH do not stop it.
bool lampBlocked(vec3 from, vec3 along, float reach, uint mask, bool own) {
	if (!own)
		return blocked(from, along, reach, true, false, mask);
	if (blocked(from, along, reach, true, false, mask & ~MASK_PARTS))
		return true;
	return (mask & MASK_PARTS) != 0u && ownMoversBeyond(from, along, reach);
}

// How far along a ray from `from` (within the lamp's little ball) going `way` it leaves the sphere round the lamp's
// middle, `centre`.
float nearEnd(vec3 from, vec3 way, vec3 centre) {
	vec3 off = from - centre;
	float along = dot(way, off);
	return -along + sqrt(max(along * along - dot(off, off) + NEAR_REACH * NEAR_REACH, 0.0));
}

// The share of a lamp's little ball from which a ray to a pixel `away` from the lamp's middle the way `way` goes is
// stopped within its sphere, as its picture has it; less than nothing where the picture does not say (glass near the
// lamp). Read at one of the four texels round the way, within its face, drawn by the weights a blend would give them; and between the share from rays side by side
// (the low sixteen bits) and that from rays meeting NEAR_MEET out (the high) by NEAR_MEET / away: a fitting's soft
// edge on a pixel is as wide as the ball's rays to it are apart where they pass the fitting, which goes with 1 / away.
// Read `jitter` texels off the way (each -1 to 1, a grain of the pixel's each frame): each texel's share is from so
// many places on the ball and a little off the truth, and read always at the same texels that would be a still pattern
// in a fitting's soft light; read a little off each frame, the texels' errors are gathered away over the frames as the
// rays' grain is, for a fitting's edge softer by about a texel.
float nearStops(uint slot, vec3 way, float away, vec2 jitter) {
	vec3 size = abs(way);
	int axis = size.x >= size.y && size.x >= size.z ? 0 : size.y >= size.z ? 1 : 2;
	int face = axis * 2 + (way[axis] >= 0.0 ? 0 : 1);
	vec2 across = vec2(way[(axis + 1) % 3], way[(axis + 2) % 3]) / size[axis];
	vec2 at = (across * 0.5 + 0.5) * float(NEAR_SIZE) - 0.5 + jitter;
	// One of the four texels round `at`, drawn with the weights blending would give them (rounded up each way with the
	// chance of that way's fraction), and its share alone: the caller draws a yes or no from the share, so this is the
	// same chance as the blend of all four, read in one word in place of four (review LMP11). The grain is from the
	// jitter, which is the pixel's own each frame.
	vec2 pick = vec2(hash(vec3(jitter, away) * 173.0), hash(vec3(jitter.yx, away) * 191.0));
	ivec2 texel = clamp(ivec2(floor(at + pick)), ivec2(0), ivec2(NEAR_SIZE - 1));
	KeptWords maps = KeptWords(keptMaps);
	uint base = slot * uint(NEAR_TEXELS) + uint(face * NEAR_SIZE * NEAR_SIZE);
	uint index = base + uint(texel.y * NEAR_SIZE + texel.x);
	float meet = clamp(NEAR_MEET / away, 0.0, 1.0);
	if (keptWide) {
		uint word = maps.word[index];
		if ((word & 0xFFFFu) == NEAR_UNKNOWN)
			return -1.0;
		return mix(float(word & 0xFFFFu), float(word >> 16), meet) / NEAR_WHOLE;
	}
	// (eight bits a share, two texels to a word: review LMP9)
	uint bits = maps.word[index >> 1] >> ((index & 1u) * 16u) & 0xFFFFu;
	if ((bits & 0xFFu) == NEAR_UNKNOWN_NARROW)
		return -1.0;
	return mix(float(bits & 0xFFu), float(bits >> 8), meet) / NEAR_WHOLE_NARROW;
}

// Whether a block (from the window's first block) can be said to hold nothing a ray could meet: in the window and not
// on its edge, in a section whose bits are known, and its bit clear in the terrain's grid and the shapes'. What it
// found of the last section and the last word asked is kept (walkSection and the rest, put back by clearUntil for
// each stretch): a walk stays in one section for most of its blocks and in one word for runs of them, and the
// section's place in the window (three divisions), whether it is known and the two grids' words were worked out and
// read again at every block (open item RT28: some eighty blocks a pixel in the street). The same answers.
ivec3 walkSection;
bool walkKnown;
uint walkBase, walkWordAt, walkWord;

bool blockEmpty(ivec3 cell, int at, ivec3 centre, KeptWords terrain, KeptWords shapes) {
	ivec3 inWindow = cell >> 4;
	if (inWindow != walkSection) {
		walkSection = inWindow;
		walkWordAt = 0xFFFFFFFFu;
		walkKnown = all(greaterThanEqual(inWindow, ivec3(1))) && all(lessThanEqual(inWindow, ivec3(WINDOW - 2)));
		if (walkKnown) {
			uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);
			uint place = (wrapped.x * uint(WINDOW) + wrapped.y) * uint(WINDOW) + wrapped.z;
			walkKnown = kept[at].state[place] != 0u;
			walkBase = place * uint(SECTION_WORDS);
		}
	}
	if (!walkKnown)
		return false;
	ivec3 local = cell & 15;
	uint bit = uint((local.y * 16 + local.z) * 16 + local.x), word = walkBase + (bit >> 5);
	if (word != walkWordAt) {
		walkWordAt = word;
		walkWord = terrain.word[word] | shapes.word[word];
	}
	bool empty = (walkWord >> (bit & 31u) & 1u) == 0u;
	return empty;
}

// How far along a stretch from `begin` to `end` (places from the window's first block) nothing a ray could meet can
// lie, as a share of the stretch: 1 or more where every block it passes through is empty (blockEmpty: the whole
// stretch is clear), else where it comes into the first block that cannot be said to be empty (0 where that cannot
// be said of where it begins). The blocks are visited in the order the stretch passes into them (Amanatides and Woo's
// walk); and where a float cannot be trusted to say which side of a block's side the stretch is on (within TIE of it:
// where it begins or ends, or where it leaves a block near two or three of its sides at once and the order it crosses
// them in is in doubt), the blocks it might be in instead are asked too. (It said only whether the whole was clear;
// where it was not, the query was asked from the sphere's edge, through blocks already found empty: open item RT28.)
float clearUntil(vec3 begin, vec3 end) {
	int at = keptFrameAt();
	ivec3 centre = kept[at].window.xyz;
	KeptWords terrain = KeptWords(kept[at].maps.zw), shapes = KeptWords(kept[at].grids.xy);
	vec3 span = end - begin;
	float stretch = length(span);
	// (nothing kept of an earlier stretch's walk, blockEmpty)
	walkSection = ivec3(-0x40000000);
	ivec3 cell = ivec3(floor(begin)), last = ivec3(floor(end));
	ivec3 step = ivec3(sign(span));
	vec3 next, delta;
	for (int k = 0; k < 3; k++) {
		ivec3 across = ivec3(0);
		across[k] = 1;
		float b = begin[k] - float(cell[k]), e = end[k] - float(last[k]);
		if (b < TIE && !blockEmpty(cell - across, at, centre, terrain, shapes) || b > 1.0 - TIE && !blockEmpty(cell + across, at, centre, terrain, shapes))
			return 0.0;
		if (e < TIE && !blockEmpty(last - across, at, centre, terrain, shapes) || e > 1.0 - TIE && !blockEmpty(last + across, at, centre, terrain, shapes))
			return 0.0;
		if (step[k] == 0) {
			// (never crossed: the stretch runs from 0 to 1)
			next[k] = 2.0;
			delta[k] = 2.0;
		} else {
			next[k] = (float(cell[k] + (step[k] > 0 ? 1 : 0)) - begin[k]) / span[k];
			delta[k] = abs(1.0 / span[k]);
		}
	}
	if (!blockEmpty(cell, at, centre, terrain, shapes))
		return 0.0;
	for (int guard = 0; guard < 96; guard++) {
		if (all(equal(cell, last)))
			return 2.0;
		int k = next.x <= next.y && next.x <= next.z ? 0 : next.y <= next.z ? 1 : 2;
		if (next[k] > 1.0)
			return 2.0;
		float crossing = next[k];
		ivec3 tied = ivec3(0);
		for (int j = 0; j < 3; j++)
			if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
				tied[j] = step[j];
				ivec3 instead = cell;
				instead[j] += step[j];
				if (!blockEmpty(instead, at, centre, terrain, shapes))
					return crossing;
			}
		if (tied != ivec3(0) && tied.x * tied.x + tied.y * tied.y + tied.z * tied.z == 2 && !blockEmpty(cell + tied, at, centre, terrain, shapes))
			return crossing;
		cell[k] += step[k];
		next[k] += delta[k];
		if (!blockEmpty(cell, at, centre, terrain, shapes))
			return crossing;
	}
	return 0.0;
}

// A lamp's ray answered from what is kept: 1 stopped, 0 reaches, and -1 where it is to be sent whole as it always was
// (no picture kept for the lamp, or not one to be believed: made before what is near the lamp changed, or glass near
// it that way; or the surface within the lamp's sphere). The arguments are the lamps' loop's own: light i's middle, the
// ray's place on the ball and way, how far it goes, and the pixel's place and the frame, for the grain; and whether the
// light is marked as having its own moving parts near it (own, LMP19: then Flywheel's parts do not stop it within
// OWN_MOVERS_REACH, which takes in the whole sphere, and they are not in its picture either, makeNear). (The grain that
// draws the answer within the sphere is a hash of its own, apart from the one that chose the ray's place on the ball.
// Whether the ray counts as thrown down is not asked here: it matters only within the sphere, where the picture has it
// folded in, as the lamps' loop draws it.)
// What light i's picture says of its ray to a pixel, by the way from the lamp's middle to the pixel (the picture's rays from
// all over the ball, to a pixel that way): 1 stopped within the sphere, 0 not, -1 where the picture does not say (glass
// near the lamp that way). Drawn with the grain of the pixel's own each frame.
int pictureSays(int i, vec3 centre, vec3 place, float turn) {
	uint slot = kept[keptFrameAt()].lamp[i].slot;
	vec3 toPixel = place - centre;
	float away = length(toPixel);
	vec2 jitter = vec2(hash(place * 61.0 + float(i) + 2.0 + turn), hash(place * 47.0 + float(i) + 9.0 + turn)) * 2.0 - 1.0;
	float stops = nearStops(slot, toPixel / away, away, jitter);
	if (stops < 0.0)
		return -1;
	return hash(place * 83.0 + float(i) + 5.0 + turn) < stops ? 1 : 0;
}

// A pixel this far from a lamp's middle is beyond its sphere wherever the ray starts on the little ball: the ray is at least
// away - 0.061 long and leaves the sphere at most 1.011 from where it starts, so keptAnswer's test that it goes on 0.05
// past where it leaves (a ray stops 0.05 short of the pixel) always passes beyond 1.172; a little more, for the floats.
const float PICTURE_SURE = 1.18;

// What light i's picture says of its ray to a pixel at least PICTURE_SURE from its middle, asked before the ray is formed
// (review LMP12): the picture is read by the way from the lamp's middle, and needs nothing of the ray's place on the ball,
// its way or where it leaves the sphere, so where the picture stops it (a third of all the lamps' questions in the
// project's count) none of that is worked out. -1 where keptAnswer would send the ray whole, for what the picture says or
// for its not being read; 1 stopped; 0 not stopped within the sphere, and keptAnswer goes on from there (pictureRead). The
// same answers as keptAnswer's, bit for bit.
int keptPicture(int i, vec3 centre, vec3 place, float turn) {
	if (keptOn == 0 || i >= KEPT_LAMPS)
		return -1;
	if ((KeptWords(keptHashes).word[uint(TRUST + i)] & TRUST_PICTURE) == 0u)
		return -1;
	return pictureSays(i, centre, place, turn);
}

int keptAnswer(int i, vec3 centre, vec3 from, vec3 along, float reach, vec3 place, float turn, bool own, bool pictureRead) {
	int at = keptFrameAt();
	if (keptOn == 0 || i >= KEPT_LAMPS)
		return -1;
	// (whether the picture is to be believed this frame: the CPU said it may be read, and what lies near the lamp, the
	// shapes and the terrain, is what lay there when it was begun; the comparison put that in one word, open item RT28)
	KeptWords hashes = KeptWords(keptHashes);
	uint trust = hashes.word[uint(TRUST + i)];
	if ((trust & TRUST_PICTURE) == 0u)
		return -1;
	float near = nearEnd(from, along, centre);
	// (the picture, unless keptPicture has read it already and found the ray not stopped within the sphere)
	if (!pictureRead) {
		if (reach <= near + 0.05)
			return -1;
		int said = pictureSays(i, centre, place, turn);
		if (said != 0)
			return said;
	}
	// (A creature within the sphere this frame, which the picture was made without, or for a lamp apart any shape: the ray
	// within the sphere asks them alone, by the lamps' loop's rules. Thrown down, nothing but the terrain counts in the lamp's own block,
	// so only from where the ray leaves it; any other ray, all the way from the lamp. The same grain says which.)
	vec3 shift = keptShift;
	if ((trust & TRUST_MOVERS) != 0u) {
		bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn);
		float begin = down ? min(0.49 / max(abs(along.x), max(abs(along.y), abs(along.z))), near) : 0.0;
		// (only a ray that comes near the box round them, MOVER_BOX, a hundredth wider each way, the stretch within the
		// sphere as a slab test)
		uint box = uint(MOVER_BOX + i * 3), most = box + uint(3 * KEPT_LAMPS);
		vec3 low = uintBitsToFloat(uvec3(hashes.word[box], hashes.word[box + 1u], hashes.word[box + 2u])) - 0.01 - from - shift;
		vec3 high = uintBitsToFloat(uvec3(hashes.word[most], hashes.word[most + 1u], hashes.word[most + 2u])) + 0.01 - from - shift;
		vec3 inverse = 1.0 / along;
		vec3 one = low * inverse, other = high * inverse;
		vec3 nearer = min(one, other), further = max(one, other);
		float enters = max(max(nearer.x, nearer.y), max(nearer.z, begin)), leaves = min(min(further.x, further.y), min(further.z, near));
		if (enters <= leaves) {
			queryFrom = begin;
			uint mask = (kept[at].lamp[i].ready & ENTRY_APART) != 0u ? MASK_SHAPES : MASK_ENTITIES;
			// (a marked light's own moving parts are not asked of within its sphere, which is all within OWN_MOVERS_REACH)
			bool met = blocked(from, along, near, true, false, own ? mask & ~MASK_PARTS : mask);
			queryFrom = 0.0;
			if (met)
				return 1;
		}
	}
	#if LAMP_WALK
	float until = clearUntil(from + along * near + shift, from + along * reach + shift);
	if (until >= 1.0)
		return 0;
	#else
	// (no walk, as by default since the fourth round: every ray the picture did not stop asked from the sphere. A faint
	// lamp, by the setting tracedFaintLamps, is no longer walked and taken as stopped where the walk could not prove its
	// way clear, which cost more than the rays it spared: it is asked in turn, review LMP6, traced_light.comp)
	float until = 0.0;
	#endif
	// (Beyond the sphere every face counts, a quad with holes by what its texture says there, as for any lamp's ray
	// beyond the lamp's own block. Asked from where the walk came into the first block it could not say was empty, a
	// hundredth of a block before: nothing can be met in the blocks before it. For a marked light, Flywheel's parts only
	// beyond OWN_MOVERS_REACH: lampBlocked.)
	queryFrom = near + max(until * (reach - near) - 0.01, 0.0);
	bool stopped = lampBlocked(from, along, reach, MASK_ALL, own);
	queryFrom = 0.0;
	return stopped ? 1 : 0;
}

float radicalInverse(int k, int base) {
	float inverse = 1.0 / float(base), result = 0.0, scale = inverse;
	while (k > 0) {
		result += float(k % base) * scale;
		k /= base;
		scale *= inverse;
	}
	return result;
}

// One texel of a face of a lamp's picture (MODE_NEAR: texel x across the face, y down it; which face in
// frame.towardsSun.x; the lamp's middle in frame.sunLight.xyz, relative to the camera; its picture's number in
// frame.bases.y, the light's number in frame.bases.z). A picture is made a face a frame or so, and read once all six
// are made. From NEAR_SAMPLES places on the little ball (spread evenly, as Hammersley's points are, shifted by a
// grain of the texel's own), rays to where they leave the sphere: the texel's way from each place (side by side, as to a
// pixel far off), and from each place towards the point NEAR_MEET out the texel's way (meeting there, as to the nearest
// pixel). Each is asked by the rule for a ray thrown down and by the rule for one not, and counted by the chance the
// lamps' loop gives it of counting as thrown down, its slope against a grain of 0.15 to 0.5 (only the rule it surely
// is, where its slope says: most ways need one). The shares of them stopped, of NEAR_WHOLE: side by side in the low
// sixteen bits, meeting in the high.
void makeNear(ivec2 texel) {
	if (texel.x >= NEAR_SIZE || texel.y >= NEAR_SIZE)
		return;
	int face = int(frame.towardsSun.x + 0.5), axis = face / 2;
	vec2 across = (vec2(texel) + 0.5) / float(NEAR_SIZE) * 2.0 - 1.0;
	vec3 way = vec3(0.0);
	way[axis] = (face & 1) == 0 ? 1.0 : -1.0;
	way[(axis + 1) % 3] = across.x;
	way[(axis + 2) % 3] = across.y;
	way = normalize(way);
	vec3 centre = frame.sunLight.xyz;
	// (without the creatures, which are asked of apart where one comes near the lamp, keptAnswer; for a lamp apart, without
	// any shape; and for a light marked as having its own moving parts near it, without Flywheel's parts, which do not stop
	// its rays within OWN_MOVERS_REACH, more than the sphere: LMP19. A part that comes into the sphere marks the light,
	// LampKeeping.OWN_MOVERS_NEAR, so a picture made for a light not marked has no part in it to leave out.)
	uint mask = (kept[keptFrameAt()].lamp[frame.bases.z].ready & ENTRY_APART) != 0u ? MASK_TERRAIN : MASK_NOT_ENTITIES;
	if (ownMoversOf(ownMoversNear(), frame.bases.z))
		mask &= ~MASK_PARTS;
	vec3 shift = vec3(hash(vec3(texel, face + 1) * 1.37), hash(vec3(texel, face + 7) * 2.11), hash(vec3(texel, face + 13) * 3.07));
	vec2 stopped = vec2(0.0);
	bool glass = false;
	for (int k = 0; k < NEAR_SAMPLES; k++) {
		vec3 spread = fract(vec3((float(k) + 0.5) / float(NEAR_SAMPLES), radicalInverse(k, 2), radicalInverse(k, 3)) + shift);
		vec3 from = centre + (spread - 0.5) * 0.07;
		for (int meeting = 0; meeting < 2; meeting++) {
			vec3 going = meeting == 0 ? way : normalize(centre + way * NEAR_MEET - from);
			float reach = nearEnd(from, going, centre), clear = 0.49 / max(abs(going.x), max(abs(going.y), abs(going.z)));
			// (the lamps' loop: thrown down where -going.y is at least 0.15 + 0.35 x a grain of 0 to 1)
			float downChance = clamp((-going.y - 0.15) / 0.35, 0.0, 1.0);
			float stops = 0.0;
			if (downChance < 1.0) {
				tintSeen = vec3(1.0);
				glassMet = false;
				holesCountFrom = clear;
				if (blocked(from, going, reach, true, false, mask))
					stops += 1.0 - downChance;
				holesCountFrom = 0.0;
				glass = glass || glassMet;
			}
			if (downChance > 0.0) {
				glassMet = false;
				if (blockedThrownDown(from, going, reach, clear, mask))
					stops += downChance;
				glass = glass || glassMet;
			}
			stopped[meeting] += stops;
		}
	}
	int at = keptFrameAt();
	KeptWords maps = KeptWords(kept[at].maps.xy);
	uint index = uint(frame.bases.y) * uint(NEAR_TEXELS) + uint((face * NEAR_SIZE + texel.y) * NEAR_SIZE + texel.x);
	if (kept[at].cells.w != 0u) {
		uvec2 shares = uvec2(stopped * NEAR_WHOLE / float(NEAR_SAMPLES) + 0.5);
		uint word = glass ? 0xFFFFFFFFu : shares.x | shares.y << 16;
		maps.word[index] = word;
	} else {
		// (eight bits a share, two texels to a word, the face's words put back to nothing before it is made, LampKeeping.record:
		// each texel's sixteen bits added into its half by the thread that makes it, the texel beside it being another's)
		uvec2 shares = uvec2(stopped * NEAR_WHOLE_NARROW / float(NEAR_SAMPLES) + 0.5);
		uint bits = glass ? 0xFFFFu : shares.x | shares.y << 8;
		atomicOr(maps.word[index >> 1], bits << ((index & 1u) * 16u));
	}
	// (and what lay near the lamp as its first face was made, the shapes and the terrain, which the comparison holds what
	// lies near it against each frame: shapes that move or terrain that changes while it is made leave it out of date,
	// and it is made again)
	if (face == 0 && texel.x == 0 && texel.y == 0) {
		KeptWords hashes = KeptWords(kept[at].grids.zw);
		hashes.word[uint(SHAPES_MADE + frame.bases.y)] = hashes.word[uint(frame.bases.z)];
		hashes.word[uint(TERRAIN_MADE + frame.bases.y)] = hashes.word[uint(TERRAIN_NOW + frame.bases.y)];
	}
}

