#version 460 core
// The engine's clouds, drawn over the finished solid world and loaded water and glass: for each pixel, where its line
// of sight passes through the cloud layer, how much cloud is there, and whether anything already drawn (including water
// this frame) is nearer.

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"
#include "lib/clouds.glsl"

// The depth of everything drawn so far: a copy of the game's own depth buffer. (A copy, because the clouds are drawn
// into the game's frame, and a pass may not read the depth buffer of the frame it is drawing into.)
layout(binding = 0) uniform sampler2D uDepth;

#ifndef CLOUDS_HASHED
// The clouds' pattern of drifts at each cell, worked out once (sky/cloud_pattern.frag): what cloudDrifts gives at a whole
// cell, read in place of its eight hashes (review SH10). It repeats every 256 cells, as the pattern does, so the cell is
// wrapped to it, below nought too.
layout(binding = 1) uniform sampler2D uCloudPattern;
float cellDrifts(vec2 cell) {
	return texelFetch(uCloudPattern, ivec2(cell) & 255, 0).r;
}
#ifdef CLOUD_SQUARES
// The greatest of those in each square of 4 by 4 cells, worked out once from the pattern's texture (sky/cloud_squares.frag;
// TerrainRenderer.CLOUD_SQUARES). Where even that is under this frame's threshold, no cell of the square is cloud.
layout(binding = 3) uniform sampler2D uCloudSquares;
#endif
#else
float cellDrifts(vec2 cell) {
	return cloudDrifts(cell);
}
#endif

// lib/clouds.glsl's cloudAt, the cell's drifts read as above.
float cloudAtCell(vec2 place) {
	vec2 cell = floor(place / CLOUD_CELL);
	if (cellDrifts(cell) < 1.0 - uClouds.w)
		return 0.0;
	return cloudThickness(place / CLOUD_CELL);
}

// Near by, the clouds are walked cell by cell; from CLOUD_BLEND_FROM to CLOUD_BLEND_TO blocks that gives way to reading
// their pattern smoothly, which carries them on to CLOUD_END.
const float CLOUD_BLEND_FROM = 700.0, CLOUD_BLEND_TO = 1100.0, CLOUD_END = 9000.0;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

#ifdef SCENE_FLOAT
// (built for the float scene this is the pass's main, run by the one at the end of the file)
#define main cloudsMain
#endif
void main() {
	vec4 far = uInverseViewProjection * vec4(vec3(vScreen, 1.0) * 2.0 - 1.0, 1.0);
	vec3 direction = normalize(far.xyz / far.w);
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// How far in front of the camera whatever has been drawn here is: terrain, and entities and anything else the game or
	// another mod has drawn, from the game's own depth. A great distance where there is nothing. (Compared with the
	// engine's terrain alone, as it first was, clouds were drawn over every animal that stood against the sky.)
	float drawn = texelFetch(uDepth, pixel, 0).r;
	float terrain = drawn < 1.0 ? distanceAhead(vScreen, drawn) : 1.0e9;
	// how far in front of the camera a point along the line of sight is, per block travelled
	float aheadPer = (uViewProjection * vec4(direction, 0.0)).w;

	// The clouds are blocks: cells 16 blocks square and 4 thick, each cloud or not. The line of sight is walked through
	// the layer a cell at a time, so a cloud has sides as well as a top and an underside, and the face the line comes in
	// by decides how brightly it is lit. (The first version drew only the layer's two flat faces; the project owner's
	// verdict: "the clouds now have no sides and look wrong".)
	float under = uClouds.x, top = uClouds.x + CLOUD_THICK;
	// the stretch of the line that lies within the layer's height
	float from = 0.0, leaves = CLOUD_END;
	if (abs(direction.y) > 1.0e-5) {
		float a = under / direction.y, b = top / direction.y;
		from = max(min(a, b), 0.0);
		leaves = min(max(a, b), leaves);
	} else if (under > 0.0 || top < 0.0) {
		discard;
	}
	// nothing to draw where the line never reaches the layer, or where something already drawn is nearer than the layer
	if (leaves <= from || from * aheadPer > terrain)
		discard;
	// the walk by cells goes no farther than where it has faded out
	float to = min(leaves, CLOUD_BLEND_TO);

	vec2 start = cloudPlace(direction * from);
	vec2 cell = floor(start / CLOUD_CELL);
	vec2 way = vec2(direction.x >= 0.0 ? 1.0 : -1.0, direction.z >= 0.0 ? 1.0 : -1.0);
	// how far along the line to the next cell wall each way, and from one wall to the next
	vec2 perCell = CLOUD_CELL / max(abs(direction.xz), vec2(1.0e-6));
	vec2 next = from + ((cell + max(way, 0.0)) * CLOUD_CELL - start) / vec2(direction.x == 0.0 ? 1.0e-6 : direction.x, direction.z == 0.0 ? 1.0e-6 : direction.z);
	// the face come in by: 0 the top or underside, 1 a side facing east or west, 2 a side facing north or south
	int face = 0;
	// (seen: the distance of what was seen, weighed by how much of it there was)
	float along = from, cover = 0.0, lit = 0.0, seen = 0.0;
	bool inside = false;
	float entered = 1.0;
#if defined(CLOUD_SQUARES) && !defined(CLOUDS_HASHED)
	// (the square of cells last read, and whether it has no cloud)
	ivec2 square = ivec2(-1);
	bool clear = false;
#endif
	// (stopped where the line meets terrain: beyond it a cloud cell would only end the walk, and an empty one adds nothing,
	// so walking on through the empty cells behind a hill was work for nothing: review SH5)
	for (int i = 0; i < 64 && along < to && cover < 0.98 && along * aheadPer <= terrain; i++) {
		// whether this cell is cloud is decided for the cell; how thick its cloud is, at the very place the line is
#if defined(CLOUD_SQUARES) && !defined(CLOUDS_HASHED)
		// A cell of a square with no cloud is no cloud, as cloudAtCell would find it, so its drifts are not read. The walk
		// still goes cell by cell, by the same sums, so it comes to the next cloud at the same place and by the same face.
		ivec2 cellSquare = (ivec2(cell) & 255) >> 2;
		if (cellSquare != square) {
			square = cellSquare;
			clear = texelFetch(uCloudSquares, square, 0).r < 1.0 - uClouds.w;
		}
		float isCloud = clear ? 0.0 : cloudAtCell((cell + 0.5) * CLOUD_CELL);
#else
		float isCloud = cloudAtCell((cell + 0.5) * CLOUD_CELL);
#endif
		float out_ = min(min(next.x, next.y), to);
		if (isCloud > 0.0) {
			float thickness = cloudAtCell(cloudPlace(direction * (along + out_) * 0.5));
			thickness = thickness > 0.0 ? thickness : isCloud;
			float fade = 1.0 - smoothstep(CLOUD_BLEND_FROM, CLOUD_BLEND_TO, along);
			if (!inside) {
				// coming into cloud from clear air: a face, lit by which way it points. Seen from below the underside
				// is in shade and the sides half lit; from above the top is in full light
				entered = face == 0 ? (direction.y > 0.0 ? 0.70 : 1.0) : (face == 1 ? 0.88 : 0.80);
				float adds = thickness * 0.75 * fade * (1.0 - cover);
				lit += adds * entered;
				cover += adds;
				seen += adds * along;
			}
			// and on through it: thicker the farther the line goes through cloud, with no step from one cell to the
			// next, so a bank of cloud is seamless inside
			float adds = (1.0 - exp(-(out_ - along) * thickness / 60.0)) * fade * (1.0 - cover);
			lit += adds * entered;
			cover += adds;
			seen += adds * along;
			inside = true;
		} else {
			inside = false;
		}
		if (next.x < next.y) {
			along = next.x;
			next.x += perCell.x;
			cell.x += way.x;
			face = 1;
		} else {
			along = next.y;
			next.y += perCell.y;
			cell.y += way.y;
			face = 2;
		}
	}

	// Far clouds. Their cells are smaller than a pixel one way and their layer is seen all but edge-on, so walking them
	// cell by cell would cost a great many steps and shimmer; and at that distance nobody can see that they are blocks.
	// So the pattern is read smoothly at a few places along the stretch of the line that is inside the layer, each
	// reading standing for its share of the stretch. They carry on over far terrain's hills to the horizon, and thin
	// away there. (The walk by cells alone stopped at 1,900 blocks and had faded by half at 1,400: with far terrain's
	// hills 1,500 blocks off, the clouds ended well short of them, in the middle of the sky.)
	float farFrom = max(from, CLOUD_BLEND_FROM);
	if (leaves > farFrom && cover < 0.98) {
		const int FAR_STEPS = 4;
		// spaced by a constant ratio, so that a long stretch (seen from inside the layer) is read more closely near by
		float ratio = pow(leaves / farFrom, 1.0 / float(FAR_STEPS));
		// which face is come in by: seen from below the underside, in shade; from above the top, in full light; and the
		// more level the line, the more of what is seen is sides
		float entered = mix(0.84, direction.y > 0.0 ? 0.70 : 1.0, smoothstep(0.0, 0.12, abs(direction.y)));
		float begins = farFrom;
		for (int i = 0; i < FAR_STEPS && cover < 0.98; i++) {
			float ends = begins * ratio, at = (begins + ends) * 0.5;
			if (at * aheadPer > terrain)
				break;
			// the drifts' edges are softened as they get smaller on the screen
			float amount = cloudSmooth(cloudPlace(direction * at) / CLOUD_CELL, 0.035 + at * 0.00002);
			float fade = smoothstep(CLOUD_BLEND_FROM, CLOUD_BLEND_TO, at) * (1.0 - smoothstep(CLOUD_END * 0.55, CLOUD_END, at));
			// as near by: a face's worth of cloud on coming in (shared out among the readings), and more the farther the
			// line goes through it
			float adds = (1.0 - (1.0 - amount * 0.75 / float(FAR_STEPS)) * exp(-(ends - begins) * amount / 60.0)) * fade * (1.0 - cover);
			lit += adds * entered;
			cover += adds;
			seen += adds * at;
			begins = ends;
		}
	}
	float cloud = cover;
	if (cloud <= 0.002)
		discard;
	float brightness = lit / cloud;
	seen /= cloud;

	// A cloud is water in the air, and light goes into it. What comes out depends on how much cloud it went through:
	//  - through thin cloud, most of the light comes on forwards, so thin cloud between the eye and the sun is bright,
	//    and the thin edge of a thick cloud is brighter still: the silver lining;
	//  - through thick cloud, little comes out the far side, so a thick cloud seen from under, the sun above it, is grey
	//    beneath: it shades itself;
	//  - and all of it is lit by the sky as well.
	vec3 lightWay = uSunDirection.xyz;
	// The sun's light through the air as it reaches the clouds, and the moon's, the same for the whole frame and worked out
	// once from the same numbers by the same sums (terrain.SkyModel.throughAir; review SH6), as they were here:
	//   sunlight = exp(-air * skyAirmass(sun.y) * 0.9) * exp(-vec3(0.010, 0.045, 0.003) * skyAirmass(sun.y)) * SKY_SUN * 0.75
	//     * smoothstep(-0.1, 0.05, sun.y)
	//   moonlight = vec3(0.6, 0.7, 1.0) * SKY_MOON * 3.0 * (1.0 + 3.0 * uLook.x) * smoothstep(-0.1, 0.05, -sun.y)
	// with air SKY_AIR + SKY_HAZE and sun uSky.xyz. (With the look, clouds take more of the moon: silver-blue, and their thin
	// edges towards it bright.)
	vec3 sunAndMoon = uCloudLight.rgb;
	float towards = dot(direction, lightWay);
	// how much of the light gets through the cloud on this line of sight, by how much cloud the line passed
	float through = exp(-cloud * 2.6);
	// sent on forwards: strongly within a few degrees of the light, a little out to a right angle
	float forwards = min(0.36 / pow(1.64 - 1.6 * towards, 1.5) * 0.07, 3.5) * through;
	// shading itself: seen from the side away from the light, the thicker the darker
	float lee = smoothstep(0.2, -0.6, towards * sign(lightWay.y) * (direction.y > 0.0 ? -1.0 : 1.0));
	float shaded = mix(1.0, mix(1.0, 0.45, smoothstep(0.35, 0.95, cloud)), direction.y > 0.0 && lightWay.y > 0.0 ? 1.0 : lee);
	// (the air straight overhead, skyAtmosphere(vec3(0.0, 1.0, 0.0)), is the frame's uSkyOverhead, as lib/lighting.glsl reads it)
	vec3 light = sunAndMoon * (brightness * shaded + forwards) + uSkyOverhead.rgb * 1.2;
	vec3 colour = pow(1.0 - exp(-light * uTime.z), vec3(1.0 / 2.2));
	// at sunrise and sunset the clouds take the sun's gold and rose, most on the side towards it
	colour = mix(colour, colour * vec3(1.14, 0.90, 0.74) + vec3(0.05, 0.012, 0.0), uLook.x * lookTwilight() * (0.4 + 0.6 * lookTowardsSun(direction)));
	// Far clouds sit in the air as far hills do: they take the horizon's colour with distance, and thin away into it.
	float hazed = 1.0 - exp(-max(seen - 600.0, 0.0) / 6000.0);
	fragColor = vec4(mix(colour, uFogColor.rgb, hazed * 0.7), cloud * (1.0 - hazed * 0.5));
}
#ifdef SCENE_FLOAT
#undef main
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT): what the pass writes is held to the range the
// game's eight-bit frame held it to, so that it is laid over the picture as it was.
// Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), the pass draws into it reading its own pixel
// (TerrainRenderer says so to the device first), and lays its colour over the picture fitted to the screen, in finished
// colour as the frame's blending did, keeping the result as light (lib/screen_fit.glsl, sceneOver): its look is as it
// was. Where it lays nothing over the picture, the pixel is left as it is.
#ifdef SCENE_LIGHT
layout(binding = 2) uniform sampler2D uScene;
#include "lib/screen_fit.glsl"
#endif
void main() {
	cloudsMain();
	fragColor = clamp(fragColor, 0.0, 1.0);
#ifdef SCENE_LIGHT
	if (fragColor.a <= 0.0)
		discard;
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
	fragColor = vec4(sceneOver(scene.rgb, fragColor), scene.a);
#endif
}
#endif
