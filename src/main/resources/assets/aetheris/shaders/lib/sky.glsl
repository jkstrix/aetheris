// The engine's sky: the colour of the air by day, at sunrise and sunset and by night, the sun and moon, the stars and,
// on some nights, the northern lights. Needs lib/terrain_frame.glsl first.
//
// The air's colour is worked out from how sunlight is scattered by it, not painted: blue overhead because air scatters
// blue most, pale at the horizon because there is far more air to look through there, and red at sunset because the
// light has by then lost its blue on the way. It is a simplification of that (one scattering, air of even thickness,
// with a correction for light scattered twice), small enough to work out for every pixel.
//
// terrain.SkyModel is the same sums in Java, for the fog colour given to the game. The two must be changed together.

// How much of each colour of light the whole depth of air overhead scatters away (red, green, blue), and how much the
// haze in it does, which is the same for every colour.
#include "lib/look.glsl"

const vec3 SKY_AIR = vec3(0.0487, 0.1134, 0.2780);
const float SKY_HAZE = 0.025;
// How bright the sun and the moon are, in the scale the lighting uses, and the glow of the night sky itself.
const float SKY_SUN = 4.6, SKY_MOON = 0.02;
const vec3 SKY_NIGHT = vec3(0.0030, 0.0045, 0.0090);
// How big the sun and the moon look, as angles in radians from their middles to their edges. The sun is small (about
// two and a half degrees: five times the real one, a sixth of the game square): what is seen of the sun is not a disc
// but its glare, and the glare reaches about as far as the game sun did. The moon is the same size as the sun, as the
// real one is and as the owner asked on 2026-11-30 (it was the size of the game moon, 0.197, over four times as wide).
const float SKY_SUN_SIZE = 0.045, SKY_MOON_SIZE = SKY_SUN_SIZE;

// How many times the depth of air overhead a line of sight passes through, by how high it points (1 straight up, about
// 38 along the horizon; Kasten and Young's formula).
float skyAirmass(float up) {
	up = clamp(up, 0.0, 1.0);
	return 1.0 / (up + 0.15 * pow(93.885 - degrees(acos(up)), -1.253));
}

// The light of a sun or moon in one direction, scattered towards the eye from another, for a light of strength 1.
// Only what differs from pixel to pixel is worked out here. What depends on the light alone (how much of it is left
// when it reaches the air, its share scattered twice, its fade through twilight, the weather) is the same for every
// pixel of the frame, and is worked out once and handed in (terrain.SkyModel.frameTerms; the two must be changed
// together):
//   arriving  rgb: the light's whole loss on its way in, with the loss of its green and orange to the ozone high up
//             (which is why a twilight sky is blue and rose and not yellow-green), times the twilight fade
//   again     rgb: light scattered twice, which comes from all over the sky and keeps the sky overhead blue when the
//             sun is on the horizon, likewise faded; w: how much more the haze scatters for the weather
vec3 skyScatter(vec3 direction, vec3 light, vec4 arriving, vec4 again) {
	vec3 air = SKY_AIR + SKY_HAZE;
	float towards = dot(direction, light);
	// air scatters most forwards and backwards; haze scatters nearly all forwards, which is the glow round the sun
	float byAir = 0.75 * (1.0 + towards * towards);
	// Haze (dust, moisture) scatters nearly all forwards, and this is the whole of the glow round the sun: a tight
	// brightness close in, from the larger drops, and a broad one beyond it. Nothing is painted round the sun's disc; the
	// air towards it is simply lit, and more so the more there is in the air, which wet weather adds to.
	float broad = 0.4224 / pow(1.5776 - 1.52 * towards, 1.5);
	float tight = 0.1351 / pow(1.8649 - 1.86 * towards, 1.5);
	float byHaze = (broad * 0.55 + tight * 0.020) * again.w;
	vec3 share = (SKY_AIR * byAir + SKY_HAZE * byHaze) / air;
	// how much air the line of sight passes through
	// (held to twelve depths: with all 38 the whole horizon went white at midday)
	vec3 scattered = 1.0 - exp(-air * min(skyAirmass(direction.y), 12.0));
	return (share * arriving.rgb + again.rgb) * scattered;
}

// The colour of the air in a direction, as light: day, twilight and night, without sun, moon or stars. Below the horizon
// it is the horizon's colour, darkening downwards.
vec3 skyAtmosphere(vec3 direction) {
	// (the least bit sideways, so that straight down is still a direction once it is lifted to the horizon)
	vec3 above = normalize(vec3(direction.x + 1.0e-6, max(direction.y, 0.0), direction.z));
	vec3 sun = uSky.xyz;
	// a light that gives the sky nothing (by day the moon, by night the sun) is not summed
	vec3 light = SKY_NIGHT;
	if (uSkySunIn.w > 0.0)
		light += skyScatter(above, sun, uSkySunIn, uSkySunAgain) * SKY_SUN;
	if (uSkyMoonIn.w > 0.0)
		light += skyScatter(above, -sun, uSkyMoonIn, uSkyMoonAgain) * SKY_MOON;
	return light * mix(1.0, 0.35, smoothstep(0.0, -0.4, direction.y));
}

float skyHash(vec3 cell) {
	cell = fract(cell * vec3(0.1031, 0.1030, 0.0973));
	cell += dot(cell, cell.yxz + 33.33);
	return fract((cell.x + cell.y) * cell.z);
}

// The night sky is not a real one: the project owner asked for it "stylishly real", with more stars than there are,
// a band of them across the sky, and shooting stars. The day, the sunrise and the sunset are worked out; the night is
// drawn.

// A smoothly varying number through space, 0 to 1.
float skyNoise3(vec3 place) {
	const vec3 PERIOD = vec3(1024.0);
	vec3 cell = floor(place), within = fract(place);
	within = within * within * (3.0 - 2.0 * within);
	vec3 here = mod(cell, PERIOD);
	vec3 east = mod(cell + vec3(1.0, 0.0, 0.0), PERIOD);
	vec3 north = mod(cell + vec3(0.0, 1.0, 0.0), PERIOD);
	vec3 ne = mod(cell + vec3(1.0, 1.0, 0.0), PERIOD);
	vec3 low = mod(cell + vec3(0.0, 0.0, 1.0), PERIOD);
	vec3 eastLow = mod(cell + vec3(1.0, 0.0, 1.0), PERIOD);
	vec3 northLow = mod(cell + vec3(0.0, 1.0, 1.0), PERIOD);
	vec3 neLow = mod(cell + vec3(1.0, 1.0, 1.0), PERIOD);
	float near = mix(mix(skyHash(here), skyHash(east), within.x), mix(skyHash(north), skyHash(ne), within.x), within.y);
	float far = mix(mix(skyHash(low), skyHash(eastLow), within.x), mix(skyHash(northLow), skyHash(neLow), within.x), within.y);
	return mix(near, far, within.z);
}

// One layer of stars: points scattered through cells of the sky, a share of the cells having one. Returns how bright,
// and in tint a number that is the same for a star each time, to colour it by.
float skyStarLayer(vec3 place, float cells, float share, out float tint) {
	place *= cells;
	float chance = skyHash(floor(place));
	tint = fract(chance * 917.0);
	if (chance > share)
		return 0.0;
	// each star sits somewhere in its cell, not at its middle, or the grid of cells shows
	vec3 within = fract(place) - 0.5 - (vec3(fract(chance * 113.0), fract(chance * 271.0), fract(chance * 631.0)) - 0.5) * 0.5;
	float size = 0.10 + 0.22 * fract(chance * 53.0);
	float twinkle = 0.7 + 0.3 * sin(uTime.x * (6.28318530718 / 180.0) * (40.0 + floor(tint * 60.0)) + tint * 100.0);
	return (1.0 - smoothstep(size * 0.4, size, length(within))) * twinkle;
}

// The stars: fixed to the sky, which turns with the sun. Many small ones, fewer bright ones, and a band across the sky
// where they crowd together and the sky between them glows.
vec3 skyStars(vec3 direction) {
	vec3 sun = uSky.xyz;
	vec3 across = normalize(cross(vec3(0.0, 0.0, 1.0), sun)), third = cross(sun, across);
	vec3 place = vec3(dot(direction, sun), dot(direction, across), dot(direction, third));
	// the band: a great circle tilted across the sky, soft-edged and patchy
	float fromBand = abs(dot(place, normalize(vec3(0.35, 0.55, 0.75))));
	// (smoothly: the first version varied it cell by cell, and the band showed as squares)
	float patchy = 0.55 + 0.45 * (skyNoise3(place * 5.0) * 0.65 + skyNoise3(place * 13.0) * 0.35);
	float band = (1.0 - smoothstep(0.0, 0.32, fromBand)) * patchy;
	float tint, bright = 0.0;
	vec3 stars = vec3(0.0);
	// small and many, more of them in the band
	float small = skyStarLayer(place, 150.0, 0.045 + 0.09 * band, tint);
	stars += mix(vec3(0.75, 0.85, 1.0), vec3(1.0, 0.9, 0.75), tint) * small * 0.9;
	// smaller and more still, a dusting
	float dust = skyStarLayer(place.yzx, 260.0, 0.05 + 0.12 * band, tint);
	stars += vec3(0.85, 0.9, 1.0) * dust * 0.45;
	// bright and few, some blue, some gold, a few red
	// (Bright by being bright, not by being big: at half this many cells across the sky they were discs a third of a
	// degree wide, and the project owner asked for stars of that size to go.)
	float large = skyStarLayer(place.zxy, 135.0, 0.004, tint);
	vec3 colour = tint < 0.5 ? vec3(0.7, 0.82, 1.0) : (tint < 0.88 ? vec3(1.0, 0.92, 0.7) : vec3(1.0, 0.6, 0.45));
	stars += colour * large * 2.2;
	// the glow of the band itself: blue-white, with a warmer heart
	stars += mix(vec3(0.10, 0.13, 0.22), vec3(0.22, 0.18, 0.20), 1.0 - smoothstep(0.0, 0.12, fromBand)) * band * 0.16;
	return stars;
}

// Shooting stars: every six seconds of the game's clock there may be one, somewhere in the upper sky, drawing a short
// bright line that fades behind it. Which six seconds have one, and where it goes, is fixed by the clock (which starts
// again every 180 seconds), so a recording made frame by frame shows the same ones.
float skyShootingStar(vec3 direction) {
	float window = floor(uTime.x / 6.0), within = fract(uTime.x / 6.0);
	float chance = skyHash(vec3(window, 7.0, 3.0));
	// two windows in five have one, and it lasts a second of the six
	if (chance > 0.4 || within > 0.17)
		return 0.0;
	float along = within / 0.17;
	vec3 start = normalize(vec3(skyHash(vec3(window, 1.0, 5.0)) * 2.0 - 1.0, 0.35 + 0.5 * skyHash(vec3(window, 2.0, 5.0)),
		skyHash(vec3(window, 3.0, 5.0)) * 2.0 - 1.0));
	vec3 way = normalize(cross(start, vec3(skyHash(vec3(window, 4.0, 5.0)) - 0.5, 1.0, skyHash(vec3(window, 5.0, 5.0)) - 0.5)));
	vec3 head = normalize(start + way * along * 0.35), tail = normalize(head - way * 0.09);
	// how far the line of sight passes from the streak, and how far along it from the tail
	vec3 streak = head - tail;
	float place = clamp(dot(direction - tail, streak) / dot(streak, streak), 0.0, 1.0);
	float away = length(direction - (tail + streak * place));
	return (1.0 - smoothstep(0.0, 0.0035, away)) * place * place * sin(along * 3.14159265);
}

// A smoothly varying number along a line, 0 to 1.
float skyNoise(float x) {
	float cell = floor(x), within = fract(x);
	within = within * within * (3.0 - 2.0 * within);
	return mix(skyHash(vec3(cell, 3.0, 9.0)), skyHash(vec3(cell + 1.0, 3.0, 9.0)), within);
}

// The northern lights: two ribbons of light lying east to west in the northern sky, slowly wandering, each a curtain
// with height: green at its foot and purple at its top, streaked with rays, brightest low down.
//
// The line of sight is followed up through the height the curtains hang at, a slice at a time. A curtain's rays are
// the same at every height, which is what makes them hang straight down and lean together overhead, as the real ones
// do. (The first version drew stripes on a flat sheet with sine waves; the project owner's verdict: "those wavy lines
// look bad".)
//   strength  0 for none (most nights) to 1
vec3 skyAurora(vec3 direction, float strength) {
	if (strength <= 0.0 || direction.y < 0.04)
		return vec3(0.0);
	// everything that moves does so a whole number of times in 180 seconds, when the game's clock starts again
	float time = uTime.x * (6.28318530718 / 180.0);
	vec3 sum = vec3(0.0);
	for (int slice = 0; slice < 12; slice++) {
		float up = (float(slice) + 0.5) / 12.0;
		// where the line of sight is when it has climbed to this slice of the curtains' height
		vec2 place = direction.xz * (mix(1.0, 2.3, up) / direction.y);
		// With the look: the curtains' foot wanders between emerald, teal and cyan along their length, and their top
		// between violet and magenta, slowly, so no two stretches of them are one colour.
		vec3 foot = mix(vec3(0.10, 1.00, 0.42), mix(vec3(0.10, 1.00, 0.42), vec3(0.08, 0.80, 1.00), 0.5 + 0.5 * sin(place.x * 0.21 + time)), uLook.x);
		vec3 crown = mix(vec3(0.55, 0.22, 0.95), mix(vec3(0.50, 0.22, 1.00), vec3(1.00, 0.20, 0.66), 0.5 + 0.5 * sin(place.x * 0.13 - time * 2.0 + 1.7)), uLook.x);
		vec3 colour = mix(foot, crown, smoothstep(0.3, 1.0, up)) * exp(-up * mix(2.2, 1.7, uLook.x));
		for (int ribbon = 0; ribbon < 2; ribbon++) {
			float which = float(ribbon);
			// the ribbon's middle line: to the north (negative z), wandering gently and slowly
			float middle = -2.6 - 2.4 * which + 0.9 * sin(place.x * 0.33 + time * 2.0 + which * 2.1) + 0.4 * sin(place.x * 0.81 - time * 3.0 + which);
			float across = (place.y - middle) / (0.20 + 0.10 * which);
			float rays = 0.45 + 0.55 * skyNoise(place.x * 5.0 + which * 31.0 + sin(time * 4.0 + which) * 0.6);
			// soft patches along its length, drifting one way and then back, so it is not a band of even brightness. (The
			// clock starts again every 180 seconds and noise does not repeat, so the drift has to come round by itself:
			// twice there and back in that time.)
			float patches = 0.35 + 0.65 * skyNoise(place.x * 0.6 + which * 11.0 + 12.0 * sin(time * (6.2831853 / 180.0) * 2.0));
			sum += colour * exp(-across * across) * rays * patches;
		}
	}
	// fading into the horizon, and with distance
	return sum * strength * 0.11 * smoothstep(0.04, 0.18, direction.y);
}

// A smoothly varying number over a surface, 0 to 1, and the same in several sizes laid over one another.
float skyNoise2Period(vec2 place, float period) {
	vec2 cell = floor(place), within = fract(place);
	within = within * within * (3.0 - 2.0 * within);
	vec2 here = mod(cell, period), east = mod(cell + vec2(1.0, 0.0), period), north = mod(cell + vec2(0.0, 1.0), period), ne = mod(cell + 1.0, period);
	return mix(mix(skyHash(vec3(here, 5.0)), skyHash(vec3(east, 5.0)), within.x), mix(skyHash(vec3(north, 5.0)), skyHash(vec3(ne, 5.0)), within.x), within.y);
}

float skyNoise2(vec2 place) {
	return skyNoise2Period(place, 1024.0);
}

float skyRough(vec2 place) {
	return skyNoise2(place) * 0.5 + skyNoise2(place * 2.1 + 7.0) * 0.3 + skyNoise2(place * 4.3 + 19.0) * 0.2;
}

// The craters of one size on the moon's face: in each cell of a grid there may be one, a bowl with a raised rim. Returns
// how much darker or lighter the ground is for it (the bowl's floor a little dark), and adds to tilt the way the ground
// leans there, which is what lets the sun pick the rim out: bright on the side facing it, in shadow on the other.
float moonCraters(vec2 face, float cells, float share, inout vec2 tilt) {
	vec2 place = face * cells, cell = floor(place);
	float shade = 0.0;
	for (int dy = -1; dy <= 1; dy++)
		for (int dx = -1; dx <= 1; dx++) {
			vec2 at = cell + vec2(dx, dy);
			float chance = skyHash(vec3(at, cells));
			if (chance > share)
				continue;
			vec2 middle = at + 0.5 + (vec2(fract(chance * 91.0), fract(chance * 377.0)) - 0.5) * 0.6;
			float size = 0.18 + 0.30 * fract(chance * 53.0);
			vec2 from = place - middle;
			float out_ = length(from) / size;
			if (out_ > 1.3)
				continue;
			// the bowl leans inwards, the rim's outer slope outwards
			float lean = out_ < 1.0 ? out_ : -(1.3 - out_) / 0.3 * 1.5;
			tilt += normalize(from + 1.0e-5) * lean * 0.5;
			shade -= (1.0 - smoothstep(0.6, 1.0, out_)) * 0.10;
			shade += smoothstep(0.85, 1.0, out_) * (1.0 - smoothstep(1.0, 1.3, out_)) * 0.10;
		}
	return shade;
}

// The moon's face at a point of its disc (each coordinate -1 to 1), lit from the side its phase says: grey highlands,
// darker seas, craters of three sizes, dimmer towards its edge, with the unlit part just visible.
//   phase  0 (full) to 7, as the game counts
vec3 moonFace(vec2 onDisc, float phase) {
	float out2 = dot(onDisc, onDisc);
	vec3 surface = vec3(onDisc, sqrt(max(1.0 - out2, 0.0)));
	// the pattern is laid on the ball, not on the disc, so it bunches up towards the edge as a real one does
	vec2 face = surface.xy / (1.0 + surface.z) * 2.0;
	// the seas: large dark plains, smooth-edged
	float seas = smoothstep(0.50, 0.62, skyRough(face * 1.6 + 3.0));
	// (low in contrast throughout: a thing seen through the whole depth of the air is never stark)
	float ground = mix(0.72, 0.56, seas) * (0.96 + 0.08 * skyRough(face * 14.0));
	vec2 tilt = vec2(0.0);
	// fewer craters in the seas than on the highlands
	float fewer = 1.0 - 0.6 * seas;
	// small and many: large crisp craters made the moon look like a ball hanging close by
	ground += moonCraters(face, 6.0, 0.30 * fewer, tilt) * 0.5;
	ground += moonCraters(face + 11.0, 13.0, 0.45 * fewer, tilt) * 0.4;
	ground += moonCraters(face + 23.0, 27.0, 0.50 * fewer, tilt) * 0.25;
	// bright rays round a couple of the largest
	ground += 0.06 * smoothstep(0.75, 1.0, skyNoise2(face * 2.3 + 40.0)) * (1.0 - seas);
	// lit from the side the phase says; the ground's lean shifts the light, which draws the craters near the dark edge
	float turn = phase * (6.28318530718 / 8.0);
	// The shadow comes in from the side, as the game's own moon's does, and a little from above, as a real one's does:
	// across the disc is the way the moon travels, up the disc is to its side as it is seen in the sky. (Lit along its
	// path, as it first was, the shadow came in from the top and bottom.)
	vec3 sunWay = normalize(vec3(sin(turn) * 0.22, sin(turn), cos(turn)));
	vec3 leaning = normalize(surface + vec3(tilt * 0.20, 0.0));
	float lit = smoothstep(-0.02, 0.10, dot(surface, sunWay)) * max(dot(leaning, sunWay), 0.0);
	// a full moon is nearly as bright at its edge as its middle; a little dimmer there is enough to make it a ball
	float edge = 0.80 + 0.20 * surface.z;
	return vec3(0.86, 0.88, 0.93) * ground * (0.025 + lit * edge);
}

// How far an eclipse has got, 0 as it begins to 1 as it ends, a half at its height; -1 when there is none of that kind.
float skyEclipseOfSun() {
	return uSkyMore.w >= 1.0 && uSkyMore.w <= 2.0 ? uSkyMore.w - 1.0 : -1.0;
}

float skyEclipseOfMoon() {
	return uSkyMore.w >= 3.0 && uSkyMore.w <= 4.0 ? uSkyMore.w - 3.0 : -1.0;
}

// How far the moon's middle is from the sun's in an eclipse of the sun, -1 as it begins to 1 as it ends. It stays at 0
// for the middle eighth of the eclipse, so the sun stays wholly covered for a dozen seconds and not for an instant.
float skyEclipseOffset(float progress) {
	float across = progress * 2.0 - 1.0;
	return sign(across) * max(abs(across) - 0.12, 0.0) / 0.88;
}

// How much of the sun the moon covers in an eclipse of the sun, 0 to 1 (integration.SkyLight has the same sum, to dim
// the daylight by).
float skySunCovered() {
	float progress = skyEclipseOfSun();
	return progress < 0.0 ? 0.0 : clamp(1.0 - abs(skyEclipseOffset(progress)) * 1.1, 0.0, 1.0);
}

// How much the moon's dark disc hides of what lies in a direction during an eclipse of the sun, 0 to 1.
float skyMoonOverSun(vec3 direction) {
	float eclipse = skyEclipseOfSun();
	if (eclipse < 0.0)
		return 0.0;
	vec3 sun = uSky.xyz;
	vec3 sideways = normalize(cross(sun, vec3(1.0, 0.0, 0.0)));
	vec3 moonAt = normalize(sun + sideways * skyEclipseOffset(eclipse) * SKY_SUN_SIZE * 2.3);
	float fromDark = acos(clamp(dot(direction, moonAt), -1.0, 1.0));
	return 1.0 - smoothstep(SKY_SUN_SIZE * 1.01, SKY_SUN_SIZE * 1.04, fromDark);
}

// Turbulence that boils in place: a pattern of pockets through space that changes into a different, unrelated pattern
// several times a second, each melting into the next. Nothing in it travels, so there are no wave fronts and no
// direction to its motion; and no pocket's change is in step with its neighbour's.
//   rate  how many times a second the pattern is replaced (the count over 180 seconds must be whole: the clock repeats)
float skyBoil(vec3 place, float rate) {
	float time = uTime.x * rate, step = floor(time), within = fract(time);
	within = within * within * (3.0 - 2.0 * within);
	float steps = 180.0 * rate;
	// each pocket changes at its own moment within the step, or the whole field would pulse together
	float own = skyHash(floor(place) + 71.0);
	float local = fract(within + own);
	float before = mod(step + (within + own >= 1.0 ? 1.0 : 0.0), steps), after = mod(before + 1.0, steps);
	local = local * local * (3.0 - 2.0 * local);
	return mix(skyNoise3(place + before * vec3(17.13, 31.71, 23.37)), skyNoise3(place + after * vec3(17.13, 31.71, 23.37)), local) - 0.5;
}

// Astronomical seeing: how the sun's and the moon's discs look through kilometres of unsteady air. Each small part of
// the disc is seen a very little out of place, by an amount and in a direction that differ from the part beside it and
// change several times a second. So the edge shimmers finely, craters and other details are momentarily stretched,
// squeezed and let go, and now and then a larger eddy passes and a whole region shifts slightly.
//
// Three sizes of pocket are laid over one another: fine (some sixty across the moon), middling (fifteen), and large
// (four), the large ones present only some of the time. Only near the two discs: stars are points, and what the air
// does to a point is make it twinkle, which skyStarLayer does.
vec3 skySeeing(vec3 direction) {
	vec3 sun = uSky.xyz;
	float toSun = dot(direction, sun);
	// within a disc and a little beyond its edge; elsewhere nothing is moved
	bool nearSun = toSun > cos(SKY_SUN_SIZE * 1.15), nearMoon = -toSun > cos(SKY_MOON_SIZE * 1.15);
	if (!nearSun && !nearMoon)
		return direction;
	// more air is looked through near the horizon, and the seeing is worse there
	float air = 1.0 + 2.5 * (1.0 - clamp(direction.y, 0.0, 1.0));
	vec3 across = normalize(cross(direction, vec3(0.31, 0.87, 0.38))), up = cross(direction, across);
	vec2 moved = vec2(0.0);
	// fine: the shimmer along the edge
	moved += vec2(skyBoil(direction * 330.0, 9.0), skyBoil(direction * 330.0 + 50.0, 9.0)) * 0.00038;
	// middling: craters and features stretched and squeezed
	moved += vec2(skyBoil(direction * 85.0 + 120.0, 5.0), skyBoil(direction * 85.0 + 170.0, 5.0)) * 0.00060;
	// large eddies, there only now and then
	float eddy = smoothstep(0.12, 0.35, skyBoil(direction * 6.0 + 300.0, 1.0));
	moved += vec2(skyBoil(direction * 22.0 + 220.0, 2.0), skyBoil(direction * 22.0 + 270.0, 2.0)) * 0.00110 * eddy;
	return normalize(direction + (across * moved.x + up * moved.y) * air);
}

// Everything in the sky in a direction, as light: the air, the stars, the northern lights, the sun and the moon.
vec3 skyLight(vec3 direction) {
	vec3 sun = uSky.xyz;
	// in an eclipse of the sun the whole sky darkens as the sun is covered, to a deep twilight, and the stars come out
	float covered = skySunCovered();
	vec3 light = skyAtmosphere(direction) * (1.0 - 0.93 * covered * covered);
	if (direction.y > -0.02) {
		// the northern lights are in the air; the sun and moon are beyond it, and are seen through its turbulence
		vec3 aurora = skyAurora(direction, uSkyMore.z * max(1.0 - smoothstep(-0.15, 0.05, sun.y), covered * covered * covered));
		direction = skySeeing(direction);
		// (and in an eclipse of the sun the moon is in front of the stars)
		float behindMoon = skyMoonOverSun(direction);
		// stars and the northern lights show only against a dark sky
		float dark = max(1.0 - smoothstep(-0.15, 0.05, sun.y), covered * covered * covered);
		// (uSky.w is the game's own measure of how far the stars are out, 0 by day to a half at night)
		float out_ = max(uSky.w * 2.0, covered * covered * covered) * dark * smoothstep(-0.02, 0.12, direction.y);
		// (by day they are not out, and are not worked out: three layers of stars are the sky's dearest part)
		if (out_ > 0.0) {
			light += skyStars(direction) * out_ * 1.5 * (1.0 - behindMoon);
			light += vec3(1.0, 0.97, 0.9) * skyShootingStar(direction) * out_ * 2.5 * (1.0 - behindMoon);
		}
		light += aurora;

		// the sun: a round disc, white high up and red as it sets, as its light is by then
		float fromSun = acos(clamp(dot(direction, sun), -1.0, 1.0));
		// a soft limb: the air diffuses the edge, and there is no line where the disc ends and its glare begins
		float disc = 1.0 - smoothstep(SKY_SUN_SIZE * 0.80, SKY_SUN_SIZE * 1.12, fromSun);
		// The sun is a star seen through the whole depth of the air: its disc is past what the screen can show, featureless,
		// and what the eye takes in is the air round it lit up (skyScatter), not a glow drawn round a disc. Its
		// colour is what the air has left of its light: white high up, yellow lower, orange and red at the horizon, where
		// it is also far dimmer.
		// (exp(-air * skyAirmass(sun.y)), the same for the whole frame: worked out once, terrain.SkyModel.throughAir)
		vec3 sunColour = uSunThroughAir.rgb;
		float beyondSun = max(fromSun - SKY_SUN_SIZE, 0.0);
		// (only the disc's own edge diffused a hair's breadth by the air; the glow round it is the air, in skyScatter)
		vec3 glare = sunColour * 2.5 * exp(-beyondSun * 110.0) * (1.0 - covered);
		vec3 sunDisc = (sunColour * 60.0 * disc + glare) * smoothstep(-0.03, 0.0, direction.y);
		float eclipse = skyEclipseOfSun();
		if (eclipse >= 0.0) {
			// the moon's dark disc crosses the sun from one side to the other, a shade larger than the sun
			vec3 sideways = normalize(cross(sun, vec3(1.0, 0.0, 0.0)));
			float hidden = behindMoon;
			sunDisc *= 1.0 - hidden;
			// the corona: the sun's faint outer light, seen only when the disc is all but covered; streaked outwards
			float nearTotal = smoothstep(0.85, 1.0, covered);
			float beyond = max(fromSun - SKY_SUN_SIZE, 0.0);
			// (the least bit off, so that the sun's exact middle still has a direction round it)
			vec3 round = normalize(direction - sun * dot(direction, sun) + sideways * 1.0e-6);
			// (whole numbers of streaks round the circle, so there is no seam where the angle starts again)
			float angle = atan(dot(round, sideways), dot(round, cross(sun, sideways)));
			float streaks = 0.72 + 0.28 * sin(angle * 7.0 + 0.6) * sin(angle * 3.0 + 2.0) + 0.10 * sin(angle * 19.0);
			sunDisc += vec3(1.0, 0.96, 0.90) * (0.9 * exp(-beyond * 22.0) + 0.12 * exp(-beyond * 5.0)) * streaks * nearTotal * (1.0 - hidden * 0.97);
		}
		light += sunDisc;

		// the glow of the air round the moon, widest when the moon is full
		float fromMoon = acos(clamp(dot(direction, -sun), -1.0, 1.0));
		float full = 0.25 + 0.75 * abs(1.0 - uSkyMore.x / 4.0);
		// faint, and close in: a thin brightening of the air just beyond the moon's edge and a trace farther out, not a halo
		float beyondMoon = max(fromMoon - SKY_MOON_SIZE, 0.0);
		light += vec3(0.55, 0.62, 0.80) * (0.0045 * exp(-beyondMoon * 38.0) + 0.0012 * exp(-beyondMoon * 6.0)) * full * dark * smoothstep(-0.05, 0.05, -sun.y);

		// the moon: a ball lit from one side by its phase (0 is full, 4 is new), which hides the stars behind it
		vec3 moon = -sun;
		vec3 across = normalize(cross(vec3(0.0, 0.0, 1.0), moon)), upwards = cross(moon, across);
		vec2 onDisc = vec2(dot(direction, across), dot(direction, upwards)) / SKY_MOON_SIZE;
		float out2 = dot(onDisc, onDisc);
		if (out2 < 1.0 && dot(direction, moon) > 0.0) {
			// The moon is beyond the air. Its light is dimmed and coloured by the air it comes through, and the air's
			// own light lies over it as over everything behind it: it takes the place only of the stars. (Drawn over the
			// sky with nothing in front of it, as it first was, it looked like something hanging close by.)
			// (exp(-air * skyAirmass(moon.y) * 0.5), worked out once a frame as the sun's colour is)
			vec3 through = uMoonThroughAir.rgb;
			// Seen four times a hair apart and averaged: the finest detail is softened, as the air softens it, while
			// the seas and the larger craters stay clear. The moon is a sunlit rock, not a lamp: no brighter than that.
			const float soft = 0.011;
			vec3 face = (moonFace(onDisc + vec2(soft, soft * 0.4), uSkyMore.x) + moonFace(onDisc + vec2(-soft * 0.4, soft), uSkyMore.x)
				+ moonFace(onDisc + vec2(-soft, -soft * 0.4), uSkyMore.x) + moonFace(onDisc + vec2(soft * 0.4, -soft), uSkyMore.x)) * 0.25;
			face *= 0.42 * through;
			float ofMoon = skyEclipseOfMoon();
			if (ofMoon >= 0.0) {
				// the world's shadow, far larger than the moon, slides across it; inside it the moon is lit only by the
				// red light bent round the world's edge
				float fromShadow = length(onDisc - vec2(0.0, (ofMoon * 2.0 - 1.0) * 3.5));
				float inShadow = 1.0 - smoothstep(2.35, 2.75, fromShadow);
				face = mix(face, face * vec3(0.75, 0.20, 0.10) * 0.55, inShadow);
			}
			// its edge is a little diffuse, never a cut line
			float edge = 1.0 - smoothstep(0.88, 1.0, out2);
			light = mix(light, skyAtmosphere(direction) * 2.0 + face, edge * smoothstep(-0.03, 0.0, direction.y));
		}
	}
	return light;
}
