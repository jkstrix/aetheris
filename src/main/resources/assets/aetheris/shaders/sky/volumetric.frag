#version 460 core
// Light in the air: the sun's or moon's light scattered towards the eye by the haze it passes through, so that where
// the light is blocked (by terrain, by clouds) the air is dark and where it gets through the air glows. (Not by
// entities, which are in no map asked here.)
// Shafts through trees and under clouds, and a glow of the air towards the sun, are what that looks like.
//
// For each pixel the line of sight is walked from the eye to whatever it meets, and at each step it is asked whether
// the light reaches that point of the air: the same shadow maps and cloud shadows that light the ground (with rays, the
// sun's maps traced by rays, which the renderer binds in the drawn maps' place: TerrainRenderer.sunMap). Drawn over the
// solid world, the clouds, and the water and glass. Haze and shafts are soft things, so they are drawn at half the
// frame's size and stretched over it, for a quarter of the work.
//
// The lamps' light is caught in the same haze (docs/phases/14): a glow round each lamp, more in rain, under water and
// in mist, and next to nothing by day in the open, where the sky lights the air far more than any lamp.

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"
#include "lib/clouds.glsl"
#include "lib/lamps.glsl"
#include "lib/light_pictures.glsl"

// the depth of everything drawn so far (the game's own depth buffer)
layout(binding = 0) uniform sampler2D uDepth;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;
// For the lamps, bound while there are any: the engine's terrain alone (its depth, 1 where it is not; its normals; its
// light levels), what the rays answered for it, kept aside at this picture's size before the late rays took the
// tracer's image over (trace/lamps.comp; bound when uEntityShadow.y says there are rays this frame), and the lamps'
// shadow pictures (bound when there are no rays and some lamp has pictures)
layout(binding = 1) uniform sampler2D uTerrainDepth;
layout(binding = 2) uniform sampler2D uTerrainNormal;
layout(binding = 3) uniform sampler2D uTerrainLight;
layout(binding = 4) uniform usampler2D uLampsForAir;
layout(binding = 8) uniform sampler2DShadow uLightShadows;
#ifdef AIR_LAMP_TILES
// For each tile of LAMP_TILE by LAMP_TILE of this picture's pixels, the lights whose reach a line of sight from it can pass
// through (terrain.LampTiles; review SH13): a bit each, the lights 0 to 31 and then 32 to 63, in two texels of four bytes,
// each number's bytes low first. Bound while there are lights.
layout(binding = 5) uniform sampler2D uLampTiles;
const int LAMP_TILE = 32;
#endif

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

// How far the walk goes, in blocks, and in how many steps. Past the shadow maps' reach only the clouds' shadows are
// known, which is what makes the long rays under a broken sky.
const float REACH = 224.0;
const int STEPS = 18;

// How much haze there is at a point of the air, 1 for the ordinary amount. The air is not evenly filled: there is more
// low down (half as much every 40 blocks above the sea, and it pools a little below it), it lies in drifts of mist
// tens of blocks across that move slowly, and there is more of all of it when the weather is wet. (hazeAt is the two
// parts multiplied: hazeLow, by height, and hazeDrifting of driftAt, the drifts' noise at the point.)
float hazeLow(vec3 point, float eye) {
	float height = eye + point.y;
	return exp2(-max(height - 63.0, 0.0) / 40.0) * (1.0 + 0.5 * smoothstep(66.0, 58.0, height));
}

// The drifts' noise at a point: where the point is in the world, wrapped to stay precise; the drifts move a block every
// two seconds, round a wide circle, so that they are back where they began when the clock starts again after 180 seconds
// (noise does not repeat, and a drift in a straight line made the mist jump at that moment)
float driftAt(vec3 point) {
	vec3 world = cameraWorld(point);
	float turn = uTime.x * (6.2831853 / 180.0);
	return skyNoise3(vec3(world.x + 14.3 * cos(turn), world.y * 2.2, world.z + 14.3 * sin(turn)) / 37.0);
}

// How much haze the drifts make of the noise there.
float hazeDrifting(float drifts) {
	return 0.45 + 1.1 * drifts * drifts * 2.0;
}

#ifdef HAZE_DRIFT_ANCHORS
// The drifts along the first DRIFT_ANCHORS - 1 stretches of DRIFT_STEP blocks of a line of sight read at their ends alone
// and blended between (review SH13). The walk's steps are cubed, so a third of them fall within the first eight blocks and
// half within the first thirty, and each read the drifts' noise (eight hashes) though the drifts are 37 blocks across:
// between two readings eight blocks apart the noise is as good as straight, and the change is under the grain already
// laid over the light. Beyond, where the steps are farther apart than that, each reads its own.
const float DRIFT_STEP = 8.0;
const int DRIFT_ANCHORS = 5;
#endif
float hazeAt(vec3 point, float eye) {
	return hazeLow(point, eye) * hazeDrifting(driftAt(point));
}

// Whether the light reaches a point of the air, 0 or 1 (softened by the shadow maps' own blending), past terrain and
// clouds. One reading of a shadow map, not sixteen: the walk's steps, each begun at a different place, average out what one
// reading lacks.
//   nearWay, wideWay  the line of sight's direction in each map's space (the matrix times the direction, with no
//                     place): a point `along` the line is along times it and the matrix's last column, worked out
//                     once a line and not once a step (review SH6)
float reaches(vec3 point, float along, vec4 nearWay, vec4 wideWay) {
	vec4 near = nearWay * along + uShadowViewProjection[0][3];
	float lit = 1.0;
	if (max(max(abs(near.x), abs(near.y)), abs(near.z)) < 0.98) {
		lit = texture(uShadowNear, near.xyz * 0.5 + 0.5);
	} else {
		vec4 wide = wideWay * along + uShadowViewProjection[1][3];
		if (max(max(abs(wide.x), abs(wide.y)), abs(wide.z)) < 0.98)
			lit = texture(uShadowWide, wide.xyz * 0.5 + 0.5);
	}
	return lit * cloudShadow(point);
}

// ---- the lamps' light in the air

// How strongly a lamp's light is caught by haze of the ordinary amount, for each block of its light a line of sight
// passes through, at night. Set so that a torch seen through clear night air has a glow some three blocks across, at its
// middle a sixth of the way to the torch's own colour, and more in rain, mist, caves or water.
const float LAMP_HAZE = 0.015;
// How much of that each of the lights a lake of lava is counted as gives (one block in four of its surface): a lake is
// many of them close together, and at a lamp's share each, the air over it was a sheet of orange.
const float LAMP_HAZE_LAVA = 0.25;
// The most of the picture the lamps' glow may be, in air and under water: it lights the air, it does not white it out.
const float LAMP_MOST = 0.6, LAMP_MOST_UNDER_WATER = 0.42;
// Steps along each lamp's stretch of a line of sight. They are not spread evenly: each step stands for an equal angle
// as seen from the lamp, so they crowd where the line passes the lamp and its light is strongest, and three are enough
// (Kulla and Fajardo's way of sampling a light in a haze, here for the engine's own falloff, whose 1 / (1 + 0.08 d²) it
// follows exactly).
const int LAMP_STEPS = 3;

// How much of a lamp's light the haze sends towards the eye, by the angle between the way it was going and the way to
// the eye (Henyey and Greenstein's rule, gently forwards: about twice as much looking towards a lamp as away from it).
float lampScatter(float towardsEye) {
	const float G = 0.3;
	return (1.0 - G * G) / pow(1.0 + G * G - 2.0 * G * towardsEye, 1.5);
}

// Whether a lamp could be lighting the air about it as far as the eye can tell, 0 to 1, where nothing better is known.
// In view, whether the lamp itself is in sight: what is drawn at its place on the screen and a third of a block round it
// is no nearer than a block in front of it (a lamp behind a wall lights nothing on this side of the wall; its glow seen
// against the sky above the wall would be the glow showing through it). Out of view, whether the game's light where the
// eye is agrees that the lamp could be lighting the place, as directBlockLight asks of a surface without rays.
float lampInSight(vec3 at, float reach) {
	float agrees = uLamps.x < 0.0 ? 1.0 : clamp((uLamps.x - (reach - length(at) * 1.4) + 3.0) / 3.0, 0.0, 1.0);
	vec4 clip = uViewProjection * vec4(at, 1.0);
	if (clip.w < 0.5)
		return agrees;
	vec2 place = clip.xy / clip.w;
	float edge = smoothstep(0.85, 1.0, max(abs(place.x), abs(place.y)));
	if (edge >= 1.0)
		return agrees;
	// (a third of a block on the screen at the lamp's distance: the view's own scale across and up)
	vec2 scale = vec2(length(vec3(uViewProjection[0][0], uViewProjection[1][0], uViewProjection[2][0])),
		length(vec3(uViewProjection[0][1], uViewProjection[1][1], uViewProjection[2][1])));
	vec2 stride = 0.35 * scale / clip.w;
	ivec2 size = textureSize(uDepth, 0);
	float seen = 0.0;
	for (int k = 0; k < 5; k++) {
		vec2 offset = k == 0 ? vec2(0.0) : k == 1 ? vec2(stride.x, 0.0) : k == 2 ? vec2(-stride.x, 0.0) : k == 3 ? vec2(0.0, stride.y) : vec2(0.0, -stride.y);
		vec2 screen = clamp((place + offset) * 0.5 + 0.5, vec2(0.0), vec2(1.0));
		float deep = texelFetch(uDepth, min(ivec2(screen * vec2(size)), size - 1), 0).r;
		seen += distanceAhead(screen, deep) > clip.w - 1.0 ? 1.0 : 0.0;
	}
	return mix(seen / 5.0, agrees, edge);
}

// One reading of a lamp's shadow pictures at a point of the air, 0 or 1 (softened by the reading's own blending): as
// lib/lighting.glsl's lightShadow reads them for a surface, which takes four; the walk's steps, each begun at a different
// place, stand in for the rest. Where the point is in them is lib/light_pictures.glsl's, the one rule for both.
float lampPicture(float place, vec3 point, vec3 lightAt, float reach) {
	float face, depth;
	vec2 across;
	lightPicturePlace(point - lightAt, reach, face, across, depth);
	vec2 squares = lightPictureSquare();
	vec2 within = clamp((across * 0.5 + 0.5) * squares, vec2(1.0), squares - 1.0);
	return texture(uLightShadows, vec3((vec2(face, place) * squares + within) / uLightInfo.zw, depth));
}

// What the end of this line of sight says of the lamps: the engine's terrain there, if any, and what the rays found.
// Read when the first lamp the line passes near asks for it (most lines pass none, and read nothing).
struct LineEnd {
	bool read;
	bool terrain;
	vec3 place;
	vec3 normal;
	// the game's block light there, 0 to 15, and how open to the sky it is, 0 to 1
	float level;
	float sky;
	// the rays' answers there, for each lamp as most of the four pixels of the frame this pixel covers that lie on the
	// same surface had them (trace/lamps.comp), and whether there are any
	uvec3 answers;
	bool answered;
};

// Reads what the end of this line of sight says of the lamps (LineEnd).
void readLineEnd(inout LineEnd end, bool traced) {
	end.read = true;
	end.terrain = false;
	end.place = vec3(0.0);
	end.normal = vec3(0.0, 1.0, 0.0);
	end.level = 0.0;
	end.sky = 0.0;
	end.answered = false;
	ivec2 size = textureSize(uTerrainDepth, 0);
	// (the first of the four pixels of the frame this one covers, this being drawn at half the frame's size)
	ivec2 base = clamp(ivec2(gl_FragCoord.xy) * 2, ivec2(0), max(size - 2, ivec2(0)));
	float terrain = texelFetch(uTerrainDepth, base, 0).r;
	if (terrain >= 1.0)
		return;
	end.terrain = true;
	vec2 at = (vec2(base) + 0.5) / vec2(size);
	vec4 clip = uInverseViewProjection * vec4(vec3(at, terrain) * 2.0 - 1.0, 1.0);
	end.place = clip.xyz / clip.w;
	end.normal = unpackNormal(texelFetch(uTerrainNormal, base, 0).xy * 2.0 - 1.0);
	vec4 lightData = texelFetch(uTerrainLight, base, 0);
	end.level = lightData.x * 255.0 / 16.0;
	end.sky = smoothstep(0.3, 1.0, lightData.y * 255.0 / 240.0);
	if (!traced)
		return;
	// (the lamps' bits, 21 to a number, run together over two whole numbers, and whether any pixel answered in the last
	// bit: trace/lamps.comp, airPacked)
	uvec2 kept = texelFetch(uLampsForAir, ivec2(gl_FragCoord.xy), 0).xy;
	end.answers = uvec3(kept.x & 0x1FFFFFu, (kept.x >> 21u | kept.y << 11u) & 0x1FFFFFu, kept.y >> 10u & 0x1FFFFFu);
	end.answered = (kept.y >> 31u) != 0u;
}

// Whether lamp i's light reaches the air this line of sight passes through near it, 0 to 1, where it is not asked step
// by step. The air between the eye and what the line ends on is lit by a lamp much as that surface is, where the surface
// is within the lamp's reach: the rays' answers for it (where the tracer asked: only from a surface facing the lamp), or
// without rays the game's light level there (for a light-giving block, whose light it measures). Where the surface says
// nothing (the sky, ground beyond the lamp's reach, a face turned from it), the lamp's being in sight is asked instead.
float lampReachesAir(int i, Lamp lamp, inout LineEnd end, bool traced) {
	if (!end.read)
		readLineEnd(end, traced);
	if (end.terrain) {
		vec3 to = end.place - lamp.at;
		float away = length(to);
		if (away < lamp.reach) {
			if (!traced) {
				if (lamp.kind == LAMP_BLOCK)
					return clamp((end.level - (lamp.reach - away * 1.4) + 3.0) / 3.0, 0.0, 1.0);
			} else if (i < 63 && end.answered && dot(end.normal, to - end.normal * 0.6) <= 0.2 * away) {
				int word = i / 21;
				uint bit = uint(i % 21);
				return float(end.answers[word] >> bit & 1u);
			}
		}
	}
	return lampInSight(lamp.at, lamp.reach);
}

// The lamps' light caught in the air along this line of sight, out to far: rgb its colour as the screen shows it, alpha
// how much of the picture it is. Each lamp whose reach the line passes through is walked over its own stretch only, so
// air that no lamp reaches costs a sum against each lamp's sphere and nothing more.
//
// The light the player carries is left out. It is at the eye: every line of sight begins in the brightest of its light,
// and its glow would be a veil laid evenly over the whole picture, washing it out (and under water setting the picture
// alight, which was put right only just). So are the Nether portal's and the End portal's lights, whose looks are their
// own.
vec4 lampGlow(vec3 direction, float far, float eye, bool submerged, float grain) {
	int count = int(uLightInfo.x);
	if (count > 0 && uLightColor[count - 1].w > 0.5 && uLightColor[count - 1].w < 1.5)
		count--;
	if (count <= 0)
		return vec4(0.0);
	bool traced = uEntityShadow.y > 0.5;

	LineEnd end;
	end.read = false;

	vec3 glow = vec3(0.0);
#ifdef AIR_LAMP_TILES
	// (only the lights whose reach a line of sight from this tile can pass through, in the same order: the same lights glow,
	// and the rest are not gone through at every pixel, review SH13)
	ivec2 tile = ivec2(gl_FragCoord.xy) / LAMP_TILE;
	uvec4 low = uvec4(texelFetch(uLampTiles, ivec2(tile.x * 2, tile.y), 0) * 255.0 + 0.5), high = uvec4(texelFetch(uLampTiles, ivec2(tile.x * 2 + 1, tile.y), 0) * 255.0 + 0.5);
	uvec2 seen = uvec2(low.r | low.g << 8u | low.b << 16u | low.a << 24u, high.r | high.g << 8u | high.b << 16u | high.a << 24u);
	// (and none from the carried light's place on, which LampTiles is not given)
	if (count < 32)
		seen = uvec2(seen.x & ((1u << uint(count)) - 1u), 0u);
	else if (count < 64)
		seen.y &= (1u << uint(count - 32)) - 1u;
	while ((seen.x | seen.y) != 0u) {
		int i = seen.x != 0u ? findLSB(seen.x) : 32 + findLSB(seen.y);
		if (i < 32)
			seen.x &= seen.x - 1u;
		else
			seen.y &= seen.y - 1u;
#else
	for (int i = 0; i < count; i++) {
#endif
		// the stretch of the line within the lamp's reach (a lamp whose reach it misses costs only this)
		vec3 at = uLightPlace[i].xyz;
		float reach = uLightPlace[i].w;
		float along = dot(at, direction);
		float aside = max(dot(at, at) - along * along, 0.0);
		if (aside >= reach * reach)
			continue;
		// (nor does one it passes so far from that the most of its light anywhere on the line is next to nothing: by
		// its falloff at the nearest point, a light-giving block's or an added light's, whose blue is 128 marks and up)
		float left = 1.0 - sqrt(aside) / reach;
		if (left * left * left / (uLightColor[i].b >= 1024.0 ? 1.0 : 1.0 + 0.08 * aside) < 0.003)
			continue;
		float span = sqrt(reach * reach - aside);
		float from = max(along - span, 0.0), to = min(along + span, far);
		if (from >= to)
			continue;
		Lamp lamp = lampAt(i);
		if (lamp.portal)
			continue;
		// Far lamps have no glow in the air (docs/phases/16-far-lamps.md): a light being handed over to them at the edge of
		// the lights chosen (lampHandOver) has its glow faded out with its rays, so that it does not go out at once.
		float handed = lampHandOver(i);
		if (handed >= 1.0)
			continue;
		// its colour as a hue, and how bright it is: a light-giving block as strong as directBlockLight makes its own
		// light where rays say it reaches; an added light by its own colour's brightness
		vec3 colour;
		float bright;
		if (lamp.kind == LAMP_ADDED) {
			bright = dot(lamp.hue, LOOK_LUMA);
			colour = lamp.hue / max(bright, 1.0e-4);
		} else {
			colour = lampOwnColour(lamp.hue);
			bright = lamp.molten ? 1.7 * LAMP_HAZE_LAVA : 1.7;
		}
		if (bright <= 0.0)
			continue;
		// whether its light reaches this air: step by step from its shadow pictures where it has them and there are no
		// rays; otherwise once for the whole stretch
		bool pictured = !lamp.shadowless && !traced && lamp.pictures >= 0.0;
		float reaches = lamp.shadowless || pictured ? 1.0 : lampReachesAir(i, lamp, end, traced);
		if (reaches <= 0.0)
			continue;
		// the steps, an equal angle apart as seen from the lamp, for the 1 / (1 + 0.08 d²) of its falloff: over the
		// stretch that is 12.5 (angleTo - angleFrom) / wide, and each step weighs what is left of the falloff
		float wide = sqrt(aside + 12.5);
		float angleFrom = atan((from - along) / wide), angleTo = atan((to - along) / wide);
		float sum = 0.0;
		for (int k = 0; k < LAMP_STEPS; k++) {
			float t = along + wide * tan(mix(angleFrom, angleTo, (float(k) + grain) / float(LAMP_STEPS)));
			vec3 point = direction * t;
			vec3 fromLamp = point - lamp.at;
			float away = length(fromLamp);
			fromLamp /= max(away, 1.0e-3);
			float one = lampFalloff(lamp, away) * (1.0 + 0.08 * away * away) * lampThrown(lamp, fromLamp) * lampScatter(dot(fromLamp, -direction));
			if (pictured && one > 0.0)
				one *= lampPicture(lamp.pictures, point, lamp.at, lamp.reach);
			sum += one;
		}
		float caught = sum / float(LAMP_STEPS) * 12.5 * (angleTo - angleFrom) / wide;
		// how much of the glow the game's fog hides where the line passes the lamp
		float hidden = 1.0 - smoothstep(uFogParams.x, uFogParams.y, clamp(along, from, to)) * uFogColor.a;
		glow += colour * bright * caught * reaches * hidden * (1.0 - handed);
	}
	float brightness = dot(glow, LOOK_LUMA);
	if (brightness <= 0.0)
		return vec4(0.0);
	// How thick the air is: under water the water itself, thick and even; in air the haze's own, taken once for the line
	// a little way out (its drifts are tens of blocks across, and a lamp's glow is a few)
	brightness *= submerged ? 2.5 : hazeAt(direction * min(far, 12.0), eye);
	// How open to the sky it is here: the eye's sky light, and the sky light where the line ends. By day, open air is lit
	// by the sky far more than by any lamp, and a lamp's glow in it is next to nothing; in a cave or a house it is not.
	if (!end.read)
		readLineEnd(end, traced);
	float open = max(uLamps.y < 0.0 ? 1.0 : uLamps.y / 15.0, end.sky);
	// more in wet weather, as the shafts; as bright as the picture is made (uTime.z, the exposure); and by day in the open
	// next to nothing
	float wet = smoothstep(0.52, 0.85, uClouds.w);
	float strength = LAMP_HAZE * uDepthScale.z * uTime.z * (1.0 + 1.6 * wet) * (1.0 - 0.92 * lookDay() * open);
	float amount = min(1.0 - exp(-brightness * strength), submerged ? LAMP_MOST_UNDER_WATER : LAMP_MOST);
	// (laid over the picture at the lamps' own hue and full brightness, as the shafts are at the sun's)
	vec3 hue = pow(glow / max(max(glow.r, glow.g), max(glow.b, 1.0e-6)), vec3(1.0 / 2.2));
	if (submerged)
		hue *= vec3(0.62, 0.92, 1.0);
	return vec4(hue, amount);
}

void main() {
	// uDepthScale.z: how strong the effect is, 0 for off
	float strength = uDepthScale.z;
	if (strength <= 0.0 || uShadow.z < 0.5)
	{
		fragColor = vec4(0.0);
		return;
	}
	// (this is drawn at half the frame's size and laid over it, so the depth is found by place on the screen, not by pixel)
	float depth = texelFetch(uDepth, ivec2(vScreen * vec2(textureSize(uDepth, 0))), 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	float away = length(position);
	float far = min(away, REACH);
	vec3 direction = position / max(away, 1.0e-4);
	bool sky = depth >= 1.0;
	float eye = float(uCameraBlock.y) + uCameraFraction.y;

	// There are two things in the air. The first is a faint haze everywhere, lit from all round: it takes a little of the
	// colour of the horizon and lays it over what is far off, more the farther, so that distance can be seen and the
	// picture has depth. It is there in shade as in sun. (Not against the sky, which is already all air.)
	//
	vec3 toLight = uSunDirection.xyz;
	float low = 1.0 - smoothstep(0.1, 0.6, toLight.y);
	// It leads into the world's fog: it is the fog's own colour, and it thickens with distance all the way out to where
	// the fog begins, so that the far terrain passes from haze into fog with no line between them. (It first stopped
	// thickening 150 blocks out and was the horizon's colour, which is nearly but not quite the fog's.) Under ground the
	// game darkens its fog, and the haze with it.
	float thickHere = exp2(-max(eye + position.y * 0.5 - 63.0, 0.0) / 96.0);
	float toFog = clamp(away / max(uFogParams.x, 48.0), 0.0, 1.0);
	// With far terrain the fog stands a mile off, and haze that went on thickening evenly all the way to it left the far
	// hills washed out. There it gathers quickly at first and then ever more slowly: enough to set each ridge apart from
	// the one behind it, never enough to take the colour out of the farthest.
	if (uFar.y > 0.0)
		toFog = 0.72 * (1.0 - exp(-away / (0.45 * uFar.y)));
	float veil = sky ? 0.0 : strength * (0.44 + 0.12 * low) * pow(toFog, 0.9) * thickHere;
	vec3 veilColour = uFogColor.rgb;
	// (under water there is no haze of the air: the water's own is in lib/look.glsl, lookWater)
	bool submerged = lookSubmerged();
	if (submerged)
		veil = 0.0;
	if (!sky && !submerged) {
		// the look's haze: coloured by distance, and mist lying in far low ground (lib/look.glsl)
		float brightness = dot(veilColour, LOOK_LUMA);
		float towardsSun = lookTowardsSun(direction);
		lookHaze(away, towardsSun, veilColour, veil);
		float mist = lookMist(away, eye, eye + position.y, cameraWorldXZ(position)) * min(strength, 1.0);
		if (mist > 0.0) {
			float both = 1.0 - (1.0 - veil) * (1.0 - mist);
			veilColour = (veilColour * veil + mix(LOOK_MIST, vec3(1.0, 0.80, 0.60), uLook.x * lookTwilight() * (0.35 + 0.65 * towardsSun * towardsSun)) * (brightness / 0.86) * mist * (1.0 - veil)) / both;
			veil = both;
		}
		// At night haze and mist are dark: there is no light for them to catch, and what they do is take far ground out
		// of sight, into shapes against the sky. (In the horizon's colour, as by day, the farthest mountains at midnight
		// were paler than the sky behind them; the owner: "far away night mist should be dark, there's no light to
		// catch it".)
		// With the look they are indigo, a shade lighter the farther off: each ridge a little paler than the one before
		// it and all of them darker than the sky.
		veilColour = mix(veilColour, mix(veilColour * 0.22, mix(vec3(0.030, 0.034, 0.072), vec3(0.046, 0.044, 0.090), smoothstep(300.0, 1500.0, away)), uLook.x), lookDark());
	}

	// The second is the sun's or moon's own light caught in that haze on its way down: the air glows where the light
	// reaches it and is dark where something stands in the way, and the difference is the shafts. Haze scatters most
	// forwards, so the glow is strongest looking towards the light, but there is some of it at every angle.
	float towards = dot(direction, toLight);
	// (Henyey and Greenstein's rule for haze, which sends about three quarters of what it scatters forwards: some twenty
	// times as much towards the light as back from it, and a little at every angle between.)
	const float G = 0.76;
	float forwards = 0.09 + 0.36 * (1.0 - G * G) / pow(1.0 + G * G - 2.0 * G * towards, 1.5);
	// more haze when the sun is low, as there is at dawn and dusk
	// and more in wet weather (uClouds.w is how much of the sky is cloud, which is how the weather is known here)
	float wet = smoothstep(0.52, 0.85, uClouds.w);
	float haze = strength * (0.10 + 0.24 * low) * (1.0 + 1.6 * wet);

	// Each pixel starts its walk a different fraction of a step along, so the steps do not show as bands. The steps are
	// short near the eye and lengthen with distance, and the air near the eye counts for most: shafts are seen in the
	// few blocks of air under a tree or beside a wall, where light and shade lie close together. (Walked in even steps of
	// fourteen blocks, with all the air out to 112 blocks counting alike, as it first was, the gaps between leaves were
	// stepped over and the open air beyond the tree drowned what little was caught: no shafts at all.)
	// (a grain that is even over every small patch of pixels, so it reads as smoothness and not as speckle)
	float grain = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
	const float NEAR = 44.0;
	float lit = 0.0, before = 0.0;
	// As many steps as the line's length needs: the steps fall where they would on the longest line, and a line that
	// ends at a floor two blocks off stops there, where it used to crowd all its steps into those two blocks.
	int steps = clamp(int(ceil(float(STEPS) * pow(far / REACH, 1.0 / 3.0))), 4, STEPS);
	vec4 nearWay = uShadowViewProjection[0] * vec4(direction, 0.0), wideWay = uShadowViewProjection[1] * vec4(direction, 0.0);
#ifdef HAZE_DRIFT_ANCHORS
	// (the drifts read at the ends of the first stretches the line covers, and blended between for the steps within them)
	float anchors[DRIFT_ANCHORS];
	int anchored = submerged ? 0 : min(int(ceil(far / DRIFT_STEP)) + 1, DRIFT_ANCHORS);
	for (int k = 0; k < anchored; k++)
		anchors[k] = driftAt(direction * (float(k) * DRIFT_STEP));
	float anchoredTo = float(anchored - 1) * DRIFT_STEP;
#endif
	for (int i = 0; i < steps; i++) {
		float share = (float(i) + grain) / float(steps), next = (float(i) + 1.0) / float(steps);
		// (cubed: a third of the steps fall within the first eight blocks, where the gaps between leaves are)
		float along = far * share * share * share, until = far * next * next * next;
		vec3 point = direction * along;
		// under water what is lit is the water, in the columns the waves gather the sun into
#ifdef HAZE_DRIFT_ANCHORS
		float haze = 0.0;
		if (!submerged) {
			float drifts;
			if (along < anchoredTo) {
				float at = along / DRIFT_STEP;
				int k = min(int(at), anchored - 2);
				drifts = mix(anchors[k], anchors[k + 1], at - float(k));
			} else {
				drifts = driftAt(point);
			}
			haze = hazeLow(point, eye) * hazeDrifting(drifts);
		}
		lit += reaches(point, along, nearWay, wideWay) * (submerged ? 4.0 * lookWaterRays(point) : haze) * exp(-along / NEAR) * (until - before);
#else
		lit += reaches(point, along, nearWay, wideWay) * (submerged ? 4.0 * lookWaterRays(point) : hazeAt(point, eye)) * exp(-along / NEAR) * (until - before);
#endif
		before = until;
	}
	// how much lit haze the walk passed through, as a share of what a clear view has
	float glowing = lit / NEAR;
	// (Strongly: at half this the project owner had to "squint and move around to get a glimpse".)
	// Against the open sky a little less, or the sky towards a low sun goes white from edge to edge.
	float shafts = (1.0 - exp(-glowing * forwards * haze * 7.5)) * (sky ? 0.6 : 1.0);
	// Lit air is as bright as the light that lights it. The glow is laid on at full brightness (below), which is right
	// for the sun; for the moon, a thirtieth as strong, it was a white blaze over a third of the picture as the moon
	// rose (the owner, of the side away from a setting sun: "the lighting is weird"). So there is as much less of it
	// as the light is weaker than the full sun: under the moon a faint glow and no more.
	// (under water the shafts are never more than a part of the picture: light travels through the water, it does not
	// white it out. At full strength, looking up towards the sun was a white glare with the surface lost in it.)
	if (submerged)
		shafts = min(shafts, 0.42);
	shafts *= pow(clamp(max(uSunColor.r, max(uSunColor.g, uSunColor.b)) / 0.9, 0.0, 1.0), 0.6);

	// The third, the lamps' light caught in the same air (nothing at all while there are no lamps, and then what is laid
	// over the picture is exactly what it was without them)
	vec4 lamps = lampGlow(direction, far, eye, submerged, grain);

	float amount = 1.0 - (1.0 - veil) * (1.0 - shafts) * (1.0 - lamps.a);
	if (amount <= 0.003)
	{
		fragColor = vec4(0.0);
		return;
	}
	// the shafts in the light's own colour, fitted to the screen as everything else is
	// Lit air is bright: it is laid over the picture at the light's own hue and at full brightness, so that it lightens
	// whatever is behind it, the sky included. (At the brightness of a sunlit surface, as it first was, it was no brighter
	// than the sky it was drawn against, and a shaft seen against the sky was not seen at all.)
	vec3 shaftColour = pow(uSunColor.rgb / max(max(uSunColor.r, uSunColor.g), max(uSunColor.b, 1.0e-4)), vec3(1.0 / 2.2));
	if (submerged)
		shaftColour *= vec3(0.62, 0.92, 1.0);
	// (the shafts over the lamps' glow over the haze)
	fragColor = vec4((shaftColour * shafts + lamps.rgb * lamps.a * (1.0 - shafts) + veilColour * veil * (1.0 - shafts) * (1.0 - lamps.a)) / amount, amount);
}
