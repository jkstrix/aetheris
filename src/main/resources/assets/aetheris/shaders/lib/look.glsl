// The look of the world: its colour direction, as distinct from how its light is worked out. Needs
// lib/terrain_frame.glsl first; included by lib/sky.glsl, and so by every pass that colours anything.
//
// The engine's light is measured against the game's and is neutral: white sun, grey shade, haze that fades to the
// horizon's own pale colour. Looked at as a picture, the owner's world read as "a high-performance realistic sandbox":
// half the frame grey-brown earth, two greens that had nothing to do with each other, far mountains that only went
// pale. What is here turns that towards a fantasy realm without hiding a block of it: warm light and cool shade, haze
// that changes colour with distance, richer greens, warmer earth, a sky with a glowing horizon. uLook.x is how much
// of it there is, 0 for none (the neutral picture, exactly as before) to 1.
//
// One thing here is not a matter of taste and is not scaled by uLook: lookNight, the dark of far hills at night.

const vec3 LOOK_LUMA = vec3(0.299, 0.587, 0.114);

// (lib/sky.glsl's, which includes this file before it defines it)
float skyNoise2(vec2 place);
float skyNoise2Period(vec2 place, float period);
// (defined further down, used before)
float lookDark();
float lookSky();

// How far it is sunrise or sunset, 0 to 1: the sun within a hand's breadth of the horizon, above it or just below.
// (This and lookSky, lookDay and lookDark are the same for the whole frame, and are worked out once on the CPU into
// uLookTerms, terrain.FrameTerms.look, from the same numbers by the same sums: review SH6. As they were here:
// smoothstep(-0.14, -0.02, uSky.y) * (1.0 - smoothstep(0.12, 0.38, uSky.y)) * lookSky().)
float lookTwilight() {
	return uLookTerms.z;
}

// How nearly a direction is towards the sun on the map, 0 to 1.
float lookTowardsSun(vec3 direction) {
	return max(dot(normalize(direction.xz + vec2(1.0e-5)), normalize(uSky.xz + vec2(1.0e-5))), 0.0);
}

// 1 where there is a sky with a sun or moon in it, 0 in a dimension without (the Nether), where none of this applies.
// (max(uSunColor.r, max(uSunColor.g, uSunColor.b)) > 0.0 ? 1.0 : 0.0, once a frame)
float lookSky() {
	return uLookTerms.w;
}

// How far it is day, 0 to 1, by the sun's height. (smoothstep(-0.05, 0.12, uSky.y) * lookSky(), once a frame)
float lookDay() {
	return uLookTerms.x;
}

// How much of the look there is by day.
float lookAmount() {
	return uLook.x * lookDay();
}

// A surface's own colour (as a texture has it, not yet linear), turned towards the look's palette. Greens towards
// emerald and jade, with less yellow in them; earth from grey-brown towards ochre and rust; grey stone a little cool,
// towards slate; pinks (cherry blossom) cleaner and stronger; and everything dull a little richer. The brightness of
// the colour is kept, so that lighting measured against the game's stays as it was.
vec3 lookSurface(vec3 c) {
	float amount = uLook.x * lookSky();
	if (amount <= 0.0)
		return c;
	float most = max(c.r, max(c.g, c.b)), least = min(c.r, min(c.g, c.b)), spread = most - least;
	float bright = dot(c, LOOK_LUMA);
	float green = smoothstep(0.02, 0.12, c.g - max(c.r, c.b));
	float earth = smoothstep(0.02, 0.10, c.r - c.g) * smoothstep(0.02, 0.10, c.g - c.b);
	float pink = smoothstep(0.02, 0.10, c.r - c.g) * smoothstep(0.02, 0.10, c.b - c.g);
	float grey = 1.0 - smoothstep(0.03, 0.10, spread);
	vec3 o = c;
	o = mix(o, vec3(o.r * 0.84, o.g * 1.02, o.b * 1.10 + 0.02 * o.g), green);
	o = mix(o, o * vec3(1.07, 0.98, 0.88), earth);
	o = mix(o, o * vec3(1.08, 0.86, 1.02), pink);
	o = mix(o, o * vec3(0.97, 0.99, 1.04), grey);
	// richer where it was dull, left alone where it was already strong
	// (and a lime already as strong as the plains' grass is held back: pushed further it was neon)
	o = mix(vec3(dot(o, LOOK_LUMA)), o, 1.0 + 0.14 * (1.0 - spread) - 0.25 * smoothstep(0.35, 0.6, spread));
	// Grass under a high sun is held back: lit full on by a noon sun, the look's green was "a little too vibrant" to
	// the owner, where at every other hour it was right. A quarter of its colour is taken out towards noon.
	o = mix(o, mix(vec3(dot(o, LOOK_LUMA)), o, 0.74), green * smoothstep(0.45, 0.9, uSky.y));
	o *= bright / max(dot(o, LOOK_LUMA), 1.0e-4);
	// (The first palette, half as strong again as this, was "a neon hellscape" to the owner; two fifths of this was
	// too little; this is the one that was liked.)
	return mix(c, clamp(o, 0.0, 1.0), amount);
}

// The finished colour of anything lit (as the screen has it), graded: a little more contrast, the darks turned
// towards blue-violet and the lights towards gold, and a little more colour in the middle.
vec3 lookGrade(vec3 s) {
	float amount = uLook.x * lookSky();
	if (amount <= 0.0)
		return s;
	float day = lookDay();
	float bright = dot(s, LOOK_LUMA);
	vec3 g = mix(s, s * s * (3.0 - 2.0 * s), 0.15);
	g += (1.0 - bright) * (1.0 - bright) * vec3(-0.010, 0.000, 0.030) * day;
	g *= mix(vec3(1.0), vec3(1.05, 1.01, 0.93), bright * day);
	g = mix(vec3(dot(g, LOOK_LUMA)), g, 1.05);
	return mix(s, clamp(g, 0.0, 1.0), amount);
}
#ifdef SCENE_LIGHT
// lookGrade's colour before it is held to the screen's range and mixed in by the look's amount, at this much day, for the
// grade to be undone where the float scene holds light (review SH15, stage 2; lib/screen_fit.glsl, lookUngrade). The
// two must be changed together, and with terrain.ScreenFitTest, which writes both again in Java.
vec3 lookGradeOpen(vec3 s, float day) {
	float bright = dot(s, LOOK_LUMA);
	vec3 g = mix(s, s * s * (3.0 - 2.0 * s), 0.15);
	g += (1.0 - bright) * (1.0 - bright) * vec3(-0.010, 0.000, 0.030) * day;
	g *= mix(vec3(1.0), vec3(1.05, 1.01, 0.93), bright * day);
	return mix(vec3(dot(g, LOOK_LUMA)), g, 1.05);
}
#endif

// What the sun's light is multiplied by: gold by day. And the sky's light from all round: blue-violet, so that what
// the sun does not reach is cool where what it reaches is warm, and a thing has a lit side and a shaded side by colour
// as well as by brightness.
vec3 lookSun() {
	// (and at sunrise and sunset more of it, and more golden: the low sun grazes the ground and by the sums alone
	// gives it little, where a painter would have every cliff that faces it lit up)
	return mix(vec3(1.0), vec3(1.08, 1.00, 0.86), lookAmount()) * mix(vec3(1.0), vec3(1.9, 1.5, 1.1), uLook.x * lookTwilight());
}

vec3 lookFill() {
	return mix(vec3(1.0), vec3(0.90, 0.95, 1.13), lookAmount());
}

// What water's own colour is multiplied by over the shallows and over deep water (terrain/forward.frag, and
// terrain/resolve.frag for far water: the two must use the same): turquoise shallows, sapphire depths.
vec3 lookWaterShallow() {
	return mix(vec3(0.90, 1.08, 1.03), vec3(0.70, 1.16, 1.10), uLook.x * lookSky());
}

vec3 lookWaterDeep() {
	return mix(vec3(0.46, 0.60, 0.80), vec3(0.38, 0.60, 0.78), uLook.x * lookSky());
}

// The haze of the air by day: its colour at a distance, and how much more of it there is far off. Near by it is the
// horizon's colour as before; from there it goes over blue-violet to a pale lavender on the farthest ground, kept as
// bright as the horizon. A haze that only pales takes the colour out of what is far; one that changes colour gives
// every ridge a colour of its own, a step bluer and lighter than the ridge before it, and it is by counting such
// steps that the eye judges how far a mountain is. Nothing is hidden: far terrain never has more than seven tenths.
void lookHaze(float away, float towardsSun, inout vec3 colour, inout float veil) {
	float amount = lookAmount();
	if (amount <= 0.0)
		return;
	vec3 tint = mix(vec3(0.56, 0.64, 0.85), vec3(0.725, 0.77, 0.94), smoothstep(300.0, 1500.0, away));
	tint *= min(dot(colour, LOOK_LUMA) / dot(tint, LOOK_LUMA), 1.2);
	colour = mix(colour, tint, amount * smoothstep(60.0, 400.0, away));
	// at sunrise and sunset the air towards the sun is lit gold and peach, and away from it stays lavender
	colour = mix(colour, vec3(1.0, 0.74, 0.52) * dot(colour, LOOK_LUMA) / 0.78, uLook.x * lookTwilight() * towardsSun * towardsSun * 0.7);
	veil = min(veil * (1.0 + 1.1 * amount * smoothstep(250.0, 1400.0, away)), max(veil, 0.7));
}

// Mist: thin air-borne water lying low, thickest at the level of the lakes and gone a few dozen blocks above them. It
// is worked out along the whole line of sight, not at the ground seen: a line that passes low between two hills
// gathers mist on the way, so mist lies in front of the farther hill and threads through the valleys, and far off,
// where every line of sight runs low for a long way, it lies as a pale band along the foot of the mountains while
// their tops stand clear. It comes in drifts, not as an even sheet. None close to the eye.
//   away    how far off the ground seen is, in blocks
//   eye     how high the eye is, and ground how high the ground seen is, as the world counts height
//   place   where that ground is on the world's map (wrapped), for the drifts
float lookMist(float away, float eye, float ground, vec2 place) {
	float amount = uLook.x * lookSky();
	if (amount <= 0.0)
		return 0.0;
	const float LEVEL = 64.0, DEEP = 11.0, THICK = 0.0042;
	// how thick the mist is at each end of the line, and its average along a line whose height changes evenly
	float a = (max(eye, LEVEL - 3.0) - LEVEL) / DEEP, b = (max(ground, LEVEL - 3.0) - LEVEL) / DEEP;
	float average = abs(a - b) < 1.0e-3 ? exp(-a) : (exp(-a) - exp(-b)) / (b - a);
	float drifts = 0.55 + 0.9 * skyNoise2Period(place / 110.0 + 0.7 * vec2(sin(uTime.x * 0.0349066), cos(uTime.x * 0.0349066)), 4096.0);
	return amount * min(1.0 - exp(-THICK * average * away * drifts), 0.72) * smoothstep(40.0, 220.0, away);
}

const vec3 LOOK_MIST = vec3(0.75, 0.90, 0.88);

// The sky by day: a deeper blue overhead, and a warm glow along the horizon, strongest below the sun, for far
// mountains to stand against as cool shapes.
vec3 lookSkyColour(vec3 colour, vec3 direction) {
	float amount = lookAmount();
	if (amount <= 0.0)
		return colour;
	float toSun = max(dot(normalize(direction.xz + vec2(1.0e-5)), normalize(uSky.xz + vec2(1.0e-5))), 0.0);
	float glow = exp(-max(direction.y, 0.0) * 8.0) * (0.45 + 0.55 * toSun * toSun);
	colour = mix(colour, colour * vec3(1.06, 0.95, 0.80) + vec3(0.05, 0.025, 0.0), amount * glow * 0.8);
	return mix(colour, colour * vec3(0.66, 0.84, 1.06), amount * smoothstep(0.08, 0.75, direction.y));
}

// The sky at sunrise and sunset: above the gold along the horizon a band of rose, and above that the upper air
// lavender, where the sky model alone leaves it grey.
vec3 lookTwilightSky(vec3 colour, vec3 direction) {
	float amount = uLook.x * lookTwilight();
	if (amount <= 0.0)
		return colour;
	float up = max(direction.y, 0.0);
	float band = smoothstep(0.04, 0.16, up) * (1.0 - smoothstep(0.22, 0.48, up));
	colour = mix(colour, colour * vec3(1.10, 0.86, 0.96) + vec3(0.06, 0.005, 0.035), amount * band * (0.5 + 0.5 * lookTowardsSun(direction)));
	return mix(colour, colour * vec3(0.94, 0.88, 1.20) + vec3(0.03, 0.015, 0.075), amount * smoothstep(0.28, 0.85, up));
}

// The sky by night: indigo overhead going to violet along the horizon, a band the dark land stands against; and round
// the moon a tight bright halo and a wide faint one, as a moon has in air with a little water in it.
vec3 lookNightSky(vec3 colour, vec3 direction) {
	float amount = uLook.x * lookDark();
	if (amount <= 0.0)
		return colour;
	float up = max(direction.y, 0.0);
	colour += amount * mix(vec3(0.050, 0.036, 0.085), vec3(0.004, 0.008, 0.028), smoothstep(0.0, 0.55, up)) * exp(-up * 2.5);
	// (uSunDirection is towards the moon while the sun is down)
	float toMoon = max(dot(direction, uSunDirection.xyz), 0.0);
	float halo = 0.22 * pow(toMoon, 90.0) + 0.07 * pow(toMoon, 10.0);
	return colour + amount * halo * vec3(0.72, 0.80, 1.0) * smoothstep(-0.05, 0.1, uSunDirection.y);
}

// Water by night: not a blue sheet lit from nowhere, but dark, silver-blue where it catches the moon.
vec3 lookNightWater(vec3 colour) {
	float amount = uLook.x * lookDark();
	return mix(colour, dot(colour, LOOK_LUMA) * vec3(0.50, 0.60, 0.82), 0.75 * amount);
}

// How much more the moon's highlight on water is worth by night: a path of silver across a lake.
float lookMoonGlint() {
	return 1.0 + 14.0 * uLook.x * lookDark();
}

// A faint silver edge on ground that faces the moon and is seen edge-on: the rim of a ridge, the shoulder of a hill.
// Added after the dark of distance, so a far mountain is a dark shape with a thread of light along its moonward side.
//   open  how much of the sky the place sees, 0 to 1
vec3 lookRim(vec3 normal, vec3 position, float open) {
	float night = uLook.x * lookDark(), twilight = uLook.x * lookTwilight();
	if (night + twilight <= 0.0)
		return vec3(0.0);
	float edge = pow(1.0 - max(dot(normal, normalize(-position)), 0.0), 4.0);
	// (and at sunrise and sunset the same edge in gold, towards the sun, and a warm wash on every face turned to it:
	// the land is touched by the sunrise, where it used only to lie under it)
	float facing = max(dot(normal, uSunDirection.xyz) * 0.6 + 0.4, 0.0);
	float turned = max(dot(normalize(normal.xz + vec2(1.0e-5)), normalize(uSky.xz + vec2(1.0e-5))), 0.0) * (1.0 - abs(normal.y));
	return (night * 0.05 * edge * vec3(0.62, 0.72, 1.0) + twilight * (0.11 * edge * facing + 0.06 * turned) * vec3(1.0, 0.70, 0.42)) * (night > 0.0 ? facing : 1.0) * open;
}

// How far it is night, 0 to 1, by the sun's depth below the horizon. ((1.0 - smoothstep(-0.12, 0.05, uSky.y)) * lookSky(),
// once a frame)
float lookDark() {
	return uLookTerms.y;
}

// At night the land goes dark with distance: hills a little way off are darker than the ground underfoot, and far
// mountains are shapes against the sky and nothing more. (The game's light levels are the same at any distance, so
// without this a mountain a mile off at midnight was as plain as the grass at the player's feet; the owner: "at night,
// hills should be darker, with far off mountains being silhouettes".) Not a matter of the look: always on.
vec3 lookNight(vec3 colour, float away) {
	float night = lookDark();
	if (night <= 0.0)
		return colour;
	return colour * mix(1.0, mix(0.5, 0.05, smoothstep(250.0, 1400.0, away)), night * smoothstep(40.0, 250.0, away));
}

// ---- Under water (not scaled by uLook.x: this is what water is, not a matter of the look)
//
// With the camera under water the game lays one blue over everything, the same at every depth and in every direction
// (the owner's picture of it: an even ultramarine from the surface to the sea bed). Water does something else. It
// takes light out of whatever is seen through it, red first, then green, blue last, by how much water the light came
// through; and it scatters a light of its own back, whose colour depends on how deep the water is where it is
// scattered: aquamarine and teal just under the surface, a full ocean blue below that, indigo in the deep. So looking
// up is pale and green, looking level is blue, and looking down is dark and violet, and a thing far off loses its reds
// and then its greens before it is lost. Nothing is hidden sooner than the game hid it.

bool lookSubmerged() {
	return uLook.y > 0.5;
}

// How much daylight there is to light the water, 0 to 1: the sky's own brightness, less under ice.
// the least light there is in water, at night
const float LOOK_WATER_NIGHT = 0.07;

float lookWaterLight() {
	// (never quite none: by night there is the moon's and the stars' in it, a little. At 0.04, as it first was, deep
	// water at night was black; the owner asked for "a tiny bit of ambient light (not much though)")
	return clamp(dot(uSkyColor.rgb, LOOK_LUMA) * 1.7, LOOK_WATER_NIGHT, 1.0) * mix(1.0, 0.7, uLook.w);
}

// The light water scatters back at a depth, in blocks below the surface.
vec3 lookWaterBody(float depth) {
	vec3 shallow = mix(vec3(0.10, 0.60, 0.64), vec3(0.42, 0.66, 0.80), uLook.w);
	vec3 body = mix(mix(shallow, vec3(0.04, 0.25, 0.60), smoothstep(0.0, 14.0, depth)), vec3(0.06, 0.06, 0.33), smoothstep(12.0, 46.0, depth));
	return body * lookWaterLight() * exp(-depth * 0.022);
}

// A thing seen through water from under water: its colour as it would be in air, and where it is.
vec3 lookWater(vec3 colour, vec3 position) {
	float away = length(position);
	// how deep the thing is, and how much of the line to it is in water (a thing above the surface is seen through the
	// water only as far as the surface)
	float there = uLook.z - position.y;
	float wet = there >= 0.0 ? away : away * clamp(uLook.z / max(position.y, 1.0e-3), 0.0, 1.0);
	// the daylight that lit it came down through the water above it
	colour *= exp(-max(there, 0.0) * vec3(0.050, 0.013, 0.006));
	vec3 kept = exp(-wet * vec3(0.060, 0.021, 0.0115));
	// the water's own light, as it is half way along the line
	vec3 body = lookWaterBody(max(uLook.z - position.y * 0.5 * wet / max(away, 1.0e-3), 0.0));
	return colour * kept + body * (1.0 - kept);
}

// The fog of a surface: the game's, or under water the water's own.
vec3 lookFog(vec3 colour, vec3 position, float fromCamera) {
	return lookSubmerged() ? lookWater(colour, position) : applyFog(colour, fromCamera);
}

// Shafts of sunlight in the water: how much lit water there is at a point, 0 to 1. The sun comes in through the
// waves, each of which gathers it or spreads it, so the light under water stands in slanting columns that wander as
// the waves do. The column a point is in is found from where the sun's ray through it came in at the surface.
float lookWaterRays(vec3 point) {
	float depth = uLook.z - point.y;
	if (depth <= 0.0)
		return 0.0;
	vec3 sun = uSunDirection.xyz;
	vec2 entered = cameraWorldXZ(point) + sun.xz * (depth / max(sun.y, 0.25));
	float turn = uTime.x * 0.0349066;
	float waves = skyNoise2(entered / 1.9 + 0.8 * vec2(sin(turn * 3.0), cos(turn * 3.0))) * skyNoise2(entered.yx / 3.3 - 0.6 * vec2(cos(turn * 2.0), sin(turn * 2.0)) + 17.0);
	return smoothstep(0.16, 0.42, waves) * exp(-depth * 0.055) * mix(1.0, 0.2, uLook.w);
}
