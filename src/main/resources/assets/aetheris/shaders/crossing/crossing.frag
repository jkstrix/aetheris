#version 460 core
// The Portal Crossing (docs/phases/16-the-portal-crossing.md): going through a Nether portal, the portal's own tear
// (lib/rift.glsl) closes in over the screen from its edges, in the portal's blocky pixels and its palette, until the
// screen is all tear; arriving, it is burnt away from the middle outwards. Through what is left of the opening the world
// falls inward and turns; the tear's skin turns about the middle, faster near it, with small whirlpools drifting in it;
// coloured lightning leaps across it and every bolt and heartbeat throws a flash.
//
// Drawn once a frame at the window's size, over the world and the hand and under the interface, into the window's
// colour from a copy of it (crossing.CrossingPass), in two steps that this one file makes as two programs:
//   - with TEAR defined, the tear itself, once for each of the portal's pixels on the screen (a few thousand of them; the
//     tear is blocky, so every screen pixel within one of them would work out the same), into a small picture of its own;
//   - without, at the window's size: the world through the opening, the tear read from that picture, the lightning and
//     the flash.
// What happens over time (the angles turned through, the heartbeat,
// which bolts are alive, the flash and how strong it is now) is worked out on the CPU (crossing.CrossingTimeline) and
// handed in; everything about how it looks is here. Every number that shapes the look is a named constant below.

// ======================================================================================================================
// The look's numbers
// ======================================================================================================================

// ---- the screen as rift material
// How many of the portal's blocks the screen's height spans. The tear is drawn in the portal's own sixteenth-of-a-block
// pixels at this scale, so it is the same blocky stuff as a portal three blocks high filling the screen.
// (At most 10: the tear's own picture holds 160 of the portal's pixels up the screen, crossing.CrossingPass.TEAR_CELLS_UP.)
const float SCREEN_BLOCKS_HIGH = 3.0;
// The rift's colours are light, as the portal's are before the frame is fitted to the screen: they are fitted here by the
// engine's own curve (lib/lighting.glsl's toScreen) at this exposure, the night's, at which the Nether is drawn.
const float CROSSING_EXPOSURE = 1.0;

// ---- the opening (the world still seen) and its rim
// The opening's shape: 0 a circle, 1 the screen's own shape (an ellipse touching the middle of each edge).
const float OPEN_SHAPE = 0.6;
// Its size as a share of the distance from the middle to a corner, by the strength s: OPEN_FROM * (1 - s)^OPEN_CURVE
// going in (so at the first touch only the fingers at the corners show, and it is shut at s = 1), and
// OPEN_FROM * (1 - s)^ARRIVE_CURVE arriving (under 1: burnt open fast at first, slowing as it reaches the edges).
const float OPEN_FROM = 1.12, OPEN_CURVE = 0.9, ARRIVE_CURVE = 0.55;
// The skin's dark fingers reach into the opening by up to this share of its size (they grow in over the first
// FINGERS_GROW of s), at this scale; and the small ragged steps of the rim, as a share of its size.
const float FINGER_REACH = 0.35, FINGER_SCALE = 1.2, FINGERS_GROW = 0.15, RIM_ROUGH = 0.08;
// The rim burns: how wide its glow is (in the opening's measure, 1 being half the screen's height or so), how bright
// going in and how much brighter arriving, and the violet just outside it where what is behind the tear shows.
const float RIM_WIDTH = 0.025, RIM_GLOW = 1.1, RIM_ARRIVING = 1.6;
// Most of the rim's light is in its cracks: this much of it burns all along it, the rest only where it is cracked.
const float RIM_EVEN = 0.12;
const vec3 RIM_HOT = vec3(2.3, 0.45, 0.16);      // the portal's surging cracks
const vec3 RIM_VIOLET = vec3(0.20, 0.03, 0.42);  // the portal's rim
// Arriving, the skin near the rim is burning: how far in from the rim (same measure) and how hot.
const float BURN_WIDTH = 0.25, BURN = 1.2;

// ---- the skin (lib/rift.glsl's riftSurface, fed the screen in place of the portal's blocks)
const vec3 SKIN_DARK = vec3(0.008, 0.0, 0.012), SKIN_LIGHT = vec3(0.055, 0.004, 0.07);  // liquid shadow
const vec3 RIVER = vec3(0.16, 0.0, 0.006);                                             // dark red rivers
const vec3 VEIN = vec3(1.1, 0.03, 0.02);                                               // bright veins that beat
const vec3 CRACK = vec3(2.3, 0.45, 0.16);                                              // cracks that surge bright
// The skin is worn through near the rim (the depth shows there) and thickest towards the screen's edges; this is added
// to how thick it is everywhere (the portal's is 0).
const float SKIN_BIAS = 0.0;
// The cracks surge more often as s rises: the portal's surge is a sine to the 10th power; at s = 1 to the CRACK_EAGER.
const float CRACK_EAGER = 4.0;

// ---- the turning (uMotion.x is the first layer's angle, added up on the CPU at a speed that grows with s)
// The second layer turns back at this share of the first's speed. (Speeds here are kept to two decimal places: the CPU
// brings the angle back by a thousand whole turns now and then, and a thousand turns of each must be whole turns.)
const float COUNTER_TURN = 0.65;
// Each layer is wound into a spiral, tightest at the middle (the portal's 1.8 and 0.9), wound tighter as s rises by
// SPIRAL_GAIN again at s = 1 (and held there arriving, so it never unwinds backwards).
const float SPIRAL_INNER = 1.8, SPIRAL_OUTER = 0.9, SPIRAL_GAIN = 1.5;
// The throat: a band of skin just outside the rim turns THROAT_SPEED times as fast as the first layer, so the skin turns
// faster nearer the middle; how wide it is (opening's measure) and from what s it shows.
const float THROAT_SPEED = 2.5, THROAT_WIDTH = 0.45, THROAT_FROM = 0.3;

// ---- the small whirlpools in the skin
// How many (crossing.CrossingTimeline.VORTICES must be the same: bolts leap between them).
const int VORTICES = 4;
// Where each sits, by hash: between the rim (0) and the corners (1), from VORTEX_NEAREST to VORTEX_NEAREST +
// VORTEX_SPREAD of the way; it drifts round with the second layer.
const float VORTEX_NEAREST = 0.25, VORTEX_SPREAD = 0.5;
// How big (blocks), and how much bigger at most by hash; how tightly its rivers are wound; how fast it spins, in turns
// of the first layer (a whole number: see COUNTER_TURN); how dark its eye.
const float VORTEX_SIZE = 0.40, VORTEX_SIZE_SPREAD = 0.30, VORTEX_WIND = 2.2, VORTEX_SPIN = 3.0, VORTEX_EYE = 0.9;

// ---- the depth behind the tear (the portal's stars, violet stain and red country), rushing outward from the middle
// It is laid out round the middle in rings by the logarithm of the distance (so it opens out as it comes, as if falling
// in) and moved outward by uMotion.y. Stars: cells round the middle, cells outward for each unit of the logarithm (the
// two chosen so a cell is about square), the chance a cell has one, and how far a star is drawn out along its way at
// s = 1. The depth turns with the first layer at DEPTH_TURN of its speed (a whole number of hundredths).
const float DEPTH_CELLS_ROUND = 48.0, DEPTH_CELLS_OUT = 6.0, DEPTH_STAR_CHANCE = 0.9, DEPTH_STREAK = 2.5, DEPTH_TURN = 0.25;
// Where the logarithm starts (blocks): the middle's stars are this small.
const float DEPTH_NEAR = 0.08;
// crossing.CrossingTimeline.RUSH_WRAP: the rush is brought back by this much now and then; the stars repeat after it.
const float RUSH_WRAP = 4096.0;
const vec3 DEPTH_DARK = vec3(0.004, 0.0, 0.010);
const vec3 STAR_COLD = vec3(0.7, 0.75, 1.3), STAR_WARM = vec3(1.3, 0.55, 0.45);
const vec3 STAIN_VIOLET = vec3(0.05, 0.008, 0.11), STAIN_BLUE = vec3(0.008, 0.012, 0.045);
// The red country glimpsed through it: the portal's glimpse is a few times a minute; as s rises it is glimpsed more
// (the threshold of the sine falls by COUNTRY_MORE at s = 1).
const vec3 COUNTRY = vec3(0.9, 0.16, 0.03);
const float COUNTRY_MORE = 0.6;

// ---- the world seen through the opening: falling inward, twisted round
// Each pixel shows what is PULL of the way further out (at s = 1 and at the corners, less nearer the middle, by s to
// PULL_CURVE), the red PULL_FRINGE further still and the blue as much less, so its edges fringe; arriving, it is thrown
// outward from the middle by up to PULL_ARRIVE instead, dying away with s.
const float PULL = 0.45, PULL_CURVE = 1.3, PULL_FRINGE = 0.06, PULL_ARRIVE = 0.35;
// And twisted round about the middle by up to TWIST radians at s = 1 (by s to TWIST_CURVE), most at the middle.
const float TWIST = 1.6, TWIST_CURVE = 1.5;

// ---- the heartbeat
// Each stroke sends a ring out from the middle (as the portal's: 0.5 strong, this wide) out to the corners.
const float RING_STRENGTH = 0.5, RING_WIDTH = 0.06;
const vec3 RING = vec3(0.8, 0.04, 0.06);
// With the game's Hide Lightning Flashes on, the heartbeat is only a slow swell, this strong at its top, and no rings.
const float SWELL = 0.35;

// ---- lightning (crossing.CrossingTimeline chooses when, where and which colour)
// The most alive at once (crossing.CrossingTimeline.MOST_BOLTS must be the same).
const int MOST_BOLTS = 8;
// Its colours, light (fitted to the screen as the rest): white-violet, hot magenta, electric blue-violet, red-orange,
// a sickly green; and the heartbeat's red (for its flash only).
const vec3 BOLT_COLOURS[6] = vec3[6](vec3(2.6, 2.1, 3.6), vec3(3.2, 0.25, 1.9), vec3(1.1, 0.8, 3.8), vec3(3.0, 0.7, 0.2), vec3(1.0, 2.8, 0.35),
	vec3(1.6, 0.08, 0.10));
// A bolt is a line broken into BOLT_PIECES straight pieces, each joint pushed aside by up to BOLT_JAG of its length:
// BOLT_WANDER of that a slow wander along it (BOLT_WANDER_SCALE wanders to its length), the rest sharp jags.
const float BOLT_PIECES = 14.0, BOLT_JAG = 0.18, BOLT_WANDER = 0.6, BOLT_WANDER_SCALE = 3.0;
// Its white-hot core and its coloured edge, in the window's pixels (thin at any size of window), and how bright each.
const float BOLT_CORE_PX = 1.3, BOLT_EDGE_PX = 5.0, BOLT_CORE = 3.0, BOLT_EDGE = 0.9;
// Its forks: how many, how long as a share of the bolt, how far they turn from it (radians).
const int BOLT_FORKS = 2;
const float FORK_LENGTH = 0.38, FORK_TURN = 0.7;
// A bolt from the rim reaches outward to the corners at most (its share of the way is chosen on the CPU).
// It lights the skin round it for the moment it lives: how far (blocks) and how much.
const float BOLT_LIGHT_REACH = 0.18, BOLT_LIGHT = 0.25;

// ---- flashes (crossing.CrossingTimeline rations them: one starts at most every 0.34 seconds, each gone in 0.22)
// A flash lifts the whole picture in its colour by up to FLASH_LIFT (of the screen's 0 to 1) at its peak, most near
// where it came from: FLASH_EVERYWHERE of it everywhere, the rest falling off over FLASH_REACH (share of the corner
// distance).
const float FLASH_LIFT = 0.30, FLASH_EVERYWHERE = 0.35, FLASH_REACH = 0.6;

// ======================================================================================================================

// lib/rift.glsl's riftFrame (the obsidian round a portal) names the camera's place in the world. This pass draws no
// obsidian and has no such place, so those names stand for zeros here, and riftFrame, never called, is left out by the
// compiler. riftSurface is likewise never called; its pieces (the noise, the turning, the heartbeat's shape) are used,
// and its layers are written again below with the screen in place of the portal's blocks, number for number.
#define uCameraBlock ivec4(0)
#define uCameraFraction vec4(0.0)

// What the pass is told each frame (crossing.CrossingPass writes it). std140; crossing.CrossingPass.UNIFORM_BYTES must
// be its size.
layout(std140, binding = 0) uniform Crossing {
	// x: the crossing's own rift clock, seconds, wrapping at 180 (what lib/rift.glsl times its pieces by); yzw: unused
	vec4 uTime;
	// x: the strength s, 0 to 1; y: 1 arriving, 0 going in; z: the window's width over its height; w: 1 when lightning
	// and flashes may be shown, 0 with the game's Hide Lightning Flashes on
	vec4 uCrossing;
	// x: the angle the first layer has turned through (radians); y: how far the depth has rushed outward; z: how far the
	// world falls inward and is twisted, as a multiple of the design's (the game's Distortion Effects times the owner's
	// multiplier); w: the game's Distortion Effects, 0 to 1 (the breathing and drifting of the tear)
	vec4 uMotion;
	// x: where in its beat the heartbeat is, 0 to 1 (0 the stroke); y: how many times the portal's rate it beats at;
	// z: unused; w: the window's height in pixels
	vec4 uBeat;
	// x: the flash's colour (a place in BOLT_COLOURS); y: how strong it is now, 0 for none; z: the angle it came from;
	// w: how far out (-1 the middle, otherwise the share of the way from the rim to the corners)
	vec4 uFlash;
	// x: how many bolts are alive; y, z: how many of the portal's pixels across and up the tear's own picture holds (even
	// numbers; the middle of the screen is at its middle); w: unused
	vec4 uCount;
	// each bolt: x, y: the angles it goes from and to (kind 0, from the rim outward) or the whirlpools it leaps between
	// (kind 1); z: how far out it reaches (kind 0, share of the way from the rim to the corners); w: its kind
	vec4 uBoltWhere[MOST_BOLTS];
	// each bolt: x: its colour (a place in BOLT_COLOURS); y: how bright it is now; z: its own number; w: how far through
	// its life it is
	vec4 uBoltLook[MOST_BOLTS];
};

#include "lib/rift.glsl"

#ifndef TEAR
// the window's colour as it was before this pass (a copy), read smoothly
layout(binding = 0) uniform sampler2D uPicture;
// the tear, one texel for each of the portal's pixels on the screen (the TEAR program's): rgb as the screen shows it, the
// rim's light on it; alpha 1 where it is tear, 0 in the opening (rgb then the rim's light alone)
layout(binding = 1) uniform sampler2D uTear;
#endif

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

const float TAU = 6.2831853;

// Light fitted to the screen, as the engine fits the portal's (lib/lighting.glsl's toScreen, without the look's grade).
vec3 toDisplay(vec3 c) {
	return pow(1.0 - exp(-max(c, vec3(0.0)) * CROSSING_EXPOSURE), vec3(1.0 / 2.2));
}

// The portal's heartbeat's shape (lib/rift.glsl's riftBeat) at a phase handed in: two strokes and a rest.
float crossingBeat(float phase) {
	return exp(-phase * 9.0) + 0.6 * exp(-abs(phase - 0.22) * 16.0) * step(0.16, phase);
}

// A ridge of noise: 1 along the middle of a band, as the portal's rivers, veins and cracks are made.
float ridge(float n) {
	return 1.0 - abs(n * 2.0 - 1.0);
}

// The screen's measure: what is shared by the whole frame.
struct Frame {
	float s;        // the strength
	bool arriving;
	vec2 reach;     // half the screen's width and height, in blocks
	vec2 shape;     // what a place is divided by for the opening's measure
	float corner;   // the corners in the opening's measure
	float open;     // the opening's size, in the opening's measure (before its fingers)
	float turnA;    // the first layer's angle
};

Frame frame() {
	Frame f;
	f.s = clamp(uCrossing.x, 0.0, 1.0);
	f.arriving = uCrossing.y > 0.5;
	float halfHigh = SCREEN_BLOCKS_HIGH * 0.5;
	f.reach = vec2(uCrossing.z * halfHigh, halfHigh);
	f.shape = mix(vec2(halfHigh), f.reach, OPEN_SHAPE);
	f.corner = length(f.reach / f.shape);
	f.open = f.corner * OPEN_FROM * pow(max(1.0 - f.s, 0.0), f.arriving ? ARRIVE_CURVE : OPEN_CURVE);
	f.turnA = uMotion.x;
	return f;
}

// Where whirlpool i is, in blocks from the middle, and how big it is.
vec3 whirlpool(int i, Frame f) {
	float own = riftHash(vec2(float(i) * 7.0 + 1.0, 3.0)), far = riftHash(vec2(float(i) * 5.0 + 2.0, 11.0)), big = riftHash(vec2(float(i) * 3.0 + 9.0, 17.0));
	float angle = own * TAU - f.turnA * COUNTER_TURN;
	float out_ = mix(min(f.open, f.corner), f.corner, VORTEX_NEAREST + VORTEX_SPREAD * far);
	return vec3(f.shape * out_ * vec2(cos(angle), sin(angle)), VORTEX_SIZE + VORTEX_SIZE_SPREAD * big);
}

// A place at this angle, on the rim (out = 0) or this share of the way from it to the corners, in blocks.
vec2 beyondRim(float angle, float out_, Frame f) {
	float rim = min(f.open, f.corner) * (1.0 - 0.5 * FINGER_REACH);
	return f.shape * mix(rim, f.corner, clamp(out_, 0.0, 1.0)) * vec2(cos(angle), sin(angle));
}

// How far aside of the straight line a bolt's path is at joint k, as a share of BOLT_JAG of its length: a slow wander
// with sharp jags on it, and nothing at its two ends.
float boltJoint(float k, float seed) {
	if (k <= 0.0 || k >= BOLT_PIECES)
		return 0.0;
	float t = k / BOLT_PIECES;
	float wander = riftNoise(vec2(t * BOLT_WANDER_SCALE, seed)) * 2.0 - 1.0, jag = riftHash(vec2(k * 1.37 + 3.1, seed)) * 2.0 - 1.0;
	return sin(t * 3.14159265) * (wander * BOLT_WANDER + jag * (1.0 - BOLT_WANDER));
}

// How far a place is from the straight line from a to b, in blocks.
float segmentDistance(vec2 q, vec2 a, vec2 b) {
	vec2 ab = b - a;
	return distance(q, a + ab * clamp(dot(q - a, ab) / max(dot(ab, ab), 1.0e-8), 0.0, 1.0));
}

// How far a place is from a bolt's jagged path from a to b, in blocks: from the piece it is beside and the one either side
// of it (a steep piece reaches over its neighbours' ground).
float boltDistance(vec2 q, vec2 a, vec2 b, float seed) {
	vec2 ab = b - a;
	float len = max(length(ab), 1.0e-3);
	vec2 side = vec2(-ab.y, ab.x) / len;
	float k = clamp(floor(dot(q - a, ab) / (len * len) * BOLT_PIECES), 0.0, BOLT_PIECES - 1.0);
	float aside = len * BOLT_JAG;
	vec2 previous = a + ab * ((k - 1.0) / BOLT_PIECES) + side * boltJoint(k - 1.0, seed) * aside;
	vec2 here = a + ab * (k / BOLT_PIECES) + side * boltJoint(k, seed) * aside;
	vec2 next = a + ab * ((k + 1.0) / BOLT_PIECES) + side * boltJoint(k + 1.0, seed) * aside;
	vec2 after = a + ab * ((k + 2.0) / BOLT_PIECES) + side * boltJoint(k + 2.0, seed) * aside;
	float nearest = segmentDistance(q, here, next);
	if (k > 0.0)
		nearest = min(nearest, segmentDistance(q, previous, here));
	if (k < BOLT_PIECES - 1.0)
		nearest = min(nearest, segmentDistance(q, next, after));
	return nearest;
}

// Where along a bolt's path a point at `along` is.
vec2 boltPoint(vec2 a, vec2 b, float seed, float along) {
	vec2 ab = b - a;
	float len = max(length(ab), 1.0e-3);
	vec2 dir = ab / len, side = vec2(-dir.y, dir.x);
	float piece = along * BOLT_PIECES, k = floor(piece);
	return a + ab * along + side * mix(boltJoint(k, seed), boltJoint(k + 1.0, seed), piece - k) * len * BOLT_JAG;
}

// The depth behind the tear at a place (blocks from the middle), rushing outward.
vec3 depthBehind(vec2 q, Frame f, float turnTime) {
	float r = length(q);
	vec2 way = r > 1.0e-4 ? q / r : vec2(1.0, 0.0);
	float round01 = atan(q.y, q.x) / TAU + 0.5;
	float out_ = log(r + DEPTH_NEAR);
	float rush = uMotion.y;
	vec3 depth = DEPTH_DARK;
	// stars, three sheets, the nearer rushing faster
	for (int layer = 0; layer < 3; layer++) {
		float speed = exp2(-float(layer));
		float cellsRound = DEPTH_CELLS_ROUND * float(layer + 1), cellsOut = DEPTH_CELLS_OUT * float(layer + 1);
		vec2 at = vec2((round01 + uMotion.x * DEPTH_TURN * speed / TAU) * cellsRound, (out_ - rush * speed) * cellsOut);
		vec2 cell = floor(at);
		// (round the middle the cells repeat after a whole turn, and outward after the rush comes back round)
		cell = vec2(mod(cell.x, cellsRound), mod(cell.y, RUSH_WRAP * speed * cellsOut));
		float chance = riftHash(cell + float(layer) * 17.0);
		if (chance > DEPTH_STAR_CHANCE) {
			vec2 place = 0.25 + 0.5 * vec2(riftHash(cell + 3.0), riftHash(cell + 9.0));
			float twinkle = 0.6 + 0.4 * sin(TAU * uTime.x / 180.0 * (20.0 + floor(chance * 400.0)) + chance * 60.0);
			vec2 off = fract(at) - place;
			// drawn out along its way as it rushes past
			off.y /= 1.0 + DEPTH_STREAK * f.s * f.s * speed;
			float star = smoothstep(0.16, 0.0, length(off)) * twinkle / float(layer + 1);
			depth += star * mix(STAR_COLD, STAR_WARM, riftHash(cell + 21.0));
		}
	}
	// the stain of far light, and the red country now and then, coming outward too
	vec2 drift = way * 1.6 + vec2(out_ - rush * 0.5) * 0.7;
	float stain = riftRough(drift * 0.9 + vec2(cos(turnTime * 2.0), sin(turnTime * 2.0)) * 0.6 * uMotion.w + 60.0);
	depth += STAIN_VIOLET * smoothstep(0.5, 0.9, stain) + STAIN_BLUE * smoothstep(0.35, 0.7, 1.0 - stain);
	float glimpse = smoothstep(0.9 - COUNTRY_MORE * f.s, 1.0, sin(turnTime * 11.0 + 1.3));
	float country = riftRough((way * 1.2 + vec2(out_ - rush) * vec2(0.5, 1.4)) + 90.0);
	depth += COUNTRY * glimpse * smoothstep(0.45, 0.8, country);
	return depth;
}

#ifndef TEAR
// The world seen through the opening, falling inward and twisted round (continuous coordinates, not the rift's pixels).
vec3 worldSeen(vec2 q, Frame f) {
	float far = clamp(length(q / f.shape) / f.corner, 0.0, 1.0);
	float pull = (f.arriving ? -PULL_ARRIVE : PULL) * pow(f.s, PULL_CURVE) * far * uMotion.z;
	float twist = TWIST * pow(f.s, TWIST_CURVE) * (1.0 - far) * (1.0 - far) * uMotion.z;
	vec2 turned = riftTurned(q, twist);
	vec3 seen;
	seen.r = texture(uPicture, turned * (1.0 + pull * (1.0 + PULL_FRINGE)) / (2.0 * f.reach) + 0.5).r;
	seen.g = texture(uPicture, turned * (1.0 + pull) / (2.0 * f.reach) + 0.5).g;
	seen.b = texture(uPicture, turned * (1.0 + pull * (1.0 - PULL_FRINGE)) / (2.0 * f.reach) + 0.5).b;
	return seen;
}

#endif

#ifdef TEAR
// The tear at one of the portal's pixels on the screen: this texel is that pixel, counted from the middle of the screen.
void main() {
	Frame f = frame();
	bool flashes = uCrossing.w > 0.5;
	float still = uMotion.w;
	float turnTime = TAU * uTime.x / 180.0;
	float beat = flashes ? crossingBeat(uBeat.x) : SWELL * (0.5 - 0.5 * cos(TAU * uBeat.x));

	// where this pixel is, in blocks from the middle, across and up (at the middle of the portal's pixel)
	vec2 p = (floor(gl_FragCoord.xy) - uCount.yz * 0.5 + 0.5) / 16.0;
	float m = length(p / f.shape);

	// The opening's ragged rim: the skin's dark fingers reach in (the portal's, turning with the second layer).
	vec2 fingerAt = riftTurned(p, -f.turnA * COUNTER_TURN) * FINGER_SCALE + vec2(sin(turnTime * 4.0), cos(turnTime * 4.0)) * 0.8 * still + 70.0;
	float fingers = smoothstep(0.55, 0.82, riftRough(fingerAt)) * smoothstep(0.0, FINGERS_GROW, f.s);
	float edge = f.open * (1.0 - FINGER_REACH * fingers + RIM_ROUGH * (riftNoise(p * 4.0 + 17.0) - 0.5));
	// how far into the tear the pixel is (below 0: in the opening)
	float beyond = m - edge;
	bool inTear = beyond >= 0.0;
	// from the rim (0) to the corners (1)
	float into = clamp(beyond / max(f.corner - edge, 0.25), 0.0, 1.4);

	vec3 tear = vec3(0.0);
	vec3 light = vec3(0.0);
	// ---- the tear: the depth behind, and the skin over it
	if (inTear) {
		vec2 b = p * (1.0 + (0.05 * sin(turnTime * 18.0) - 0.04 * beat) * still);
		float out01 = clamp(length(b / f.reach), 0.0, 1.4);
		float spiral = 1.0 + SPIRAL_GAIN * (f.arriving ? 1.0 : f.s);
		vec2 inner = riftTurned(b, f.turnA + SPIRAL_INNER * spiral / (0.3 + out01));
		vec2 outer = riftTurned(b, -f.turnA * COUNTER_TURN - SPIRAL_OUTER * spiral / (0.4 + out01));
		float thick = riftRough(inner * 0.9 + 3.0), thin = riftRough(outer * 1.7 + 11.0), grain = riftNoise(inner * 3.3 + 40.0);
		// the throat, turning faster
		float throat = exp(-beyond / THROAT_WIDTH) * smoothstep(THROAT_FROM - 0.15, THROAT_FROM + 0.15, f.s) * step(0.02, f.open);
		if (throat > 0.02) {
			vec2 fast = riftTurned(b, f.turnA * THROAT_SPEED + SPIRAL_INNER * spiral * 1.5 / (0.3 + out01));
			thick = mix(thick, riftRough(fast * 0.9 + 3.0), throat);
		}
		float rivers = smoothstep(0.62, 0.88, ridge(riftNoise(inner * 0.6 + thick * 1.1 + 7.0)));
		// the small whirlpools: a little spiral of the skin's rivers each, with a dark eye
		float eye = 0.0;
		for (int i = 0; i < VORTICES; i++) {
			vec3 pool = whirlpool(i, f);
			vec2 rel = b - pool.xy;
			float d = length(rel) / pool.z;
			if (d < 1.0) {
				float w = smoothstep(1.0, 0.35, d);
				float way = riftHash(vec2(float(i) + 5.0, 5.0)) > 0.5 ? 1.0 : -1.0;
				vec2 swirled = riftTurned(rel, way * (f.turnA * VORTEX_SPIN + VORTEX_WIND / (0.2 + d)));
				float own = smoothstep(0.62, 0.88, ridge(riftNoise(swirled * 2.4 + float(i) * 31.0 + thick)));
				rivers = mix(rivers, own, w);
				eye = max(eye, smoothstep(0.3, 0.0, d));
			}
		}
		float skin = smoothstep(0.30, 0.72, thick * 0.6 + thin * 0.4 + 0.42 * into - 0.10 + SKIN_BIAS);
		vec3 surface = mix(SKIN_DARK, SKIN_LIGHT, grain * thin);
		surface *= 1.0 - 0.85 * fingers;
		surface = mix(surface, RIVER, rivers * 0.9);
		float veins = smoothstep(0.86, 0.985, ridge(riftNoise(outer * 1.4 + thin * 1.5 + 23.0)));
		surface += VEIN * veins * (0.35 + 0.9 * beat);
		// cracks that surge bright for a moment, here and there, more often as s rises
		float where = riftNoise(p * 0.5 + 130.0);
		float surge = pow(max(sin(turnTime * (12.0 + floor(where * 4.0)) + where * 40.0), 0.0), mix(10.0, CRACK_EAGER, f.s));
		float cracks = smoothstep(0.90, 0.99, ridge(riftNoise(p * 2.3 + 51.0))) * surge;
		surface += CRACK * cracks;
		// arriving, the skin by the rim is burning away
		if (f.arriving)
			surface += CRACK * BURN * exp(-beyond / BURN_WIDTH) * smoothstep(0.80, 0.97, ridge(riftNoise(p * 1.7 + thick + 77.0)));
		surface *= 1.0 - VORTEX_EYE * eye;
		tear = mix(depthBehind(b, f, turnTime), surface, skin);
		// each stroke sends a ring out from the middle to the corners
		if (flashes) {
			float ringAt = uBeat.x;
			float ring = smoothstep(RING_WIDTH, 0.0, abs(m / f.corner - ringAt * 1.3)) * (1.0 - ringAt) * (1.0 - ringAt);
			tear += RING * ring * RING_STRENGTH;
		}
		// the violet just outside the rim, where what is behind the tear shows
		tear += RIM_VIOLET * exp(-beyond / (RIM_WIDTH * 4.0)) * (0.2 + 0.5 * thin) * step(0.02, f.open);
	}

	// ---- the rim burns, over both sides of it
	float rim = exp(-abs(beyond) / RIM_WIDTH) * smoothstep(0.0, 0.05, f.open);
	if (rim > 0.002) {
		float along = atan(p.y, p.x);
		float rimCracks = smoothstep(0.6, 0.95, ridge(riftNoise(vec2(cos(along), sin(along)) * 6.0 + vec2(f.turnA * 0.5, turnTime * 3.0) + 90.0)));
		light += RIM_HOT * rim * (RIM_EVEN + (1.0 - RIM_EVEN) * rimCracks) * (RIM_GLOW + (f.arriving ? RIM_ARRIVING : 0.0)) * (0.75 + 0.25 * beat);
	}

	// as the screen shows it, the rim's light over it
	vec3 rimLight = toDisplay(light);
	if (inTear) {
		vec3 shown = toDisplay(tear);
		fragColor = vec4(shown + rimLight * (1.0 - shown), 1.0);
	} else {
		fragColor = vec4(rimLight, 0.0);
	}
}

#else
// At the window's size: the world through the opening, the tear over it, the lightning and the flash.
void main() {
	Frame f = frame();
	vec2 q = (vScreen - 0.5) * 2.0 * f.reach;
	// the tear at this pixel: the texel of the portal's pixel it is in
	ivec2 cells = textureSize(uTear, 0);
	vec4 torn = texelFetch(uTear, clamp(ivec2(floor(q * 16.0)) + cells / 2, ivec2(0), cells - 1), 0);
	bool inTear = torn.a > 0.5;
	vec3 light = vec3(0.0);

	// ---- lightning
	float blocksPerPixel = SCREEN_BLOCKS_HIGH / max(uBeat.w, 1.0);
	int bolts = int(uCount.x + 0.5);
	for (int i = 0; i < MOST_BOLTS; i++) {
		if (i >= bolts)
			break;
		vec4 where = uBoltWhere[i], look = uBoltLook[i];
		if (look.y <= 0.0)
			continue;
		vec2 a, b;
		if (where.w < 0.5) {
			a = beyondRim(where.x, 0.0, f);
			b = beyondRim(where.y, where.z, f);
		} else {
			a = whirlpool(int(where.x + 0.5), f).xy;
			b = whirlpool(int(where.y + 0.5), f).xy;
		}
		float len = length(b - a), straight = segmentDistance(q, a, b);
		vec3 colour = BOLT_COLOURS[clamp(int(look.x + 0.5), 0, 5)] * look.y;
		// the skin round it is lit for the moment it lives (the light needs no jags)
		if (inTear)
			light += colour * BOLT_LIGHT * exp(-straight / BOLT_LIGHT_REACH);
		// the bolt and its forks, only where they can be: within the most its path is pushed aside, and its glow
		float glowReach = 8.0 * BOLT_EDGE_PX * blocksPerPixel;
		if (straight > len * (BOLT_JAG + FORK_LENGTH) + glowReach)
			continue;
		float d = straight < len * BOLT_JAG + glowReach ? boltDistance(q, a, b, look.z) : 1.0e3;
		for (int fork = 0; fork < BOLT_FORKS; fork++) {
			float from = 0.3 + 0.35 * float(fork) + 0.1 * riftHash(vec2(look.z, float(fork) + 2.0));
			vec2 start = boltPoint(a, b, look.z, from);
			float turn = (fork == 0 ? 1.0 : -1.0) * FORK_TURN * (0.6 + 0.8 * riftHash(vec2(look.z, float(fork) + 7.0)));
			vec2 end = start + riftTurned(b - a, turn) * FORK_LENGTH * (1.0 - from);
			// (a fork is thinner than its bolt)
			if (segmentDistance(q, start, end) < length(end - start) * BOLT_JAG + glowReach)
				d = min(d, boltDistance(q, start, end, look.z + 11.0 * float(fork + 1)) * 1.6);
		}
		light += colour * (BOLT_CORE * smoothstep(BOLT_CORE_PX * blocksPerPixel, 0.0, d) + BOLT_EDGE * exp(-d / (BOLT_EDGE_PX * blocksPerPixel)));
	}

	// ---- together: the world in the opening (with the rim's light over it), the tear over the rest, the bolts' light over both
	vec3 shown = inTear ? torn.rgb : worldSeen(q, f);
	if (!inTear)
		shown = shown + torn.rgb * (1.0 - shown);
	vec3 glow = toDisplay(light);
	shown = shown + glow * (1.0 - shown);

	// ---- the flash: the whole picture lifted in its colour, most near where it came from
	if (uFlash.y > 0.0) {
		vec3 hue = BOLT_COLOURS[clamp(int(uFlash.x + 0.5), 0, 5)];
		hue /= max(hue.r, max(hue.g, hue.b));
		vec2 at = uFlash.w < 0.0 ? vec2(0.0) : beyondRim(uFlash.z, uFlash.w, f);
		float near = FLASH_EVERYWHERE + (1.0 - FLASH_EVERYWHERE) * exp(-length((q - at) / f.shape) / (FLASH_REACH * f.corner));
		shown += hue * uFlash.y * FLASH_LIFT * near * (1.0 - 0.5 * shown);
	}
	fragColor = vec4(clamp(shown, 0.0, 1.0), 1.0);
}
#endif
