#version 460 core
// The engine's clouds, drawn over the finished solid world and under the water and glass: for each pixel, where its
// line of sight passes through the cloud layer's underside and its top, how much cloud is there, and whether the
// anything already drawn is in front of it.

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"
#include "lib/clouds.glsl"

// the depth of everything drawn so far (the game's own depth buffer)
layout(binding = 0) uniform sampler2D uDepth;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	vec4 far = uInverseViewProjection * vec4(vec3(vScreen, 1.0) * 2.0 - 1.0, 1.0);
	vec3 direction = normalize(far.xyz / far.w);
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// How far in front of the camera whatever has been drawn here is: terrain, and entities and anything else the game or
	// another mod has drawn, from the game's own depth. A great distance where there is nothing. (Compared with the
	// engine's terrain alone, as it first was, clouds were drawn over every animal that stood against the sky.)
	float drawn = texelFetch(uDepth, pixel, 0).r;
	float terrain = drawn < 1.0 ? uDepthScale.y / (drawn * 2.0 - 1.0 + uDepthScale.x) : 1.0e9;
	// how far in front of the camera a point along the line of sight is, per block travelled
	float aheadPer = (uViewProjection * vec4(direction, 0.0)).w;

	// The clouds are blocks: cells 16 blocks square and 4 thick, each cloud or not. The line of sight is walked through
	// the layer a cell at a time, so a cloud has sides as well as a top and an underside, and the face the line comes in
	// by decides how brightly it is lit. (The first version drew only the layer's two flat faces; the project owner's
	// verdict: "the clouds now have no sides and look wrong".)
	float under = uClouds.x, top = uClouds.x + CLOUD_THICK;
	// the stretch of the line that lies within the layer's height
	float from = 0.0, to = 1900.0;
	if (abs(direction.y) > 1.0e-5) {
		float a = under / direction.y, b = top / direction.y;
		from = max(min(a, b), 0.0);
		to = min(max(a, b), to);
	} else if (under > 0.0 || top < 0.0) {
		discard;
	}
	if (to <= from)
		discard;

	vec2 start = cloudPlace(direction * from);
	vec2 cell = floor(start / CLOUD_CELL);
	vec2 way = vec2(direction.x >= 0.0 ? 1.0 : -1.0, direction.z >= 0.0 ? 1.0 : -1.0);
	// how far along the line to the next cell wall each way, and from one wall to the next
	vec2 perCell = CLOUD_CELL / max(abs(direction.xz), vec2(1.0e-6));
	vec2 next = from + ((cell + max(way, 0.0)) * CLOUD_CELL - start) / vec2(direction.x == 0.0 ? 1.0e-6 : direction.x, direction.z == 0.0 ? 1.0e-6 : direction.z);
	// the face come in by: 0 the top or underside, 1 a side facing east or west, 2 a side facing north or south
	int face = 0;
	float along = from, cover = 0.0, lit = 0.0;
	bool inside = false;
	float entered = 1.0;
	for (int i = 0; i < 64 && along < to && cover < 0.98; i++) {
		// whether this cell is cloud is decided for the cell; how thick its cloud is, at the very place the line is
		float isCloud = cloudAt((cell + 0.5) * CLOUD_CELL);
		float leaves = min(min(next.x, next.y), to);
		if (isCloud > 0.0) {
			if (along * aheadPer > terrain)
				break;
			float thickness = cloudAt(cloudPlace(direction * (along + leaves) * 0.5));
			thickness = thickness > 0.0 ? thickness : isCloud;
			float fade = 1.0 - smoothstep(900.0, 1900.0, along);
			if (!inside) {
				// coming into cloud from clear air: a face, lit by which way it points. Seen from below the underside
				// is in shade and the sides half lit; from above the top is in full light
				entered = face == 0 ? (direction.y > 0.0 ? 0.70 : 1.0) : (face == 1 ? 0.88 : 0.80);
				float adds = thickness * 0.75 * fade * (1.0 - cover);
				lit += adds * entered;
				cover += adds;
			}
			// and on through it: thicker the farther the line goes through cloud, with no step from one cell to the
			// next, so a bank of cloud is seamless inside
			float adds = (1.0 - exp(-(leaves - along) * thickness / 60.0)) * fade * (1.0 - cover);
			lit += adds * entered;
			cover += adds;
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
	float cloud = cover;
	if (cloud <= 0.002)
		discard;
	float brightness = lit / cloud;

	// A cloud is water in the air, and light goes into it. What comes out depends on how much cloud it went through:
	//  - through thin cloud, most of the light comes on forwards, so thin cloud between the eye and the sun is bright,
	//    and the thin edge of a thick cloud is brighter still: the silver lining;
	//  - through thick cloud, little comes out the far side, so a thick cloud seen from under, the sun above it, is grey
	//    beneath: it shades itself;
	//  - and all of it is lit by the sky as well.
	vec3 air = SKY_AIR + SKY_HAZE;
	vec3 sun = uSky.xyz, lightWay = uSunDirection.xyz;
	vec3 sunlight = exp(-air * skyAirmass(sun.y) * 0.9) * exp(-vec3(0.010, 0.045, 0.003) * skyAirmass(sun.y)) * SKY_SUN * 0.75 * smoothstep(-0.1, 0.05, sun.y);
	vec3 moonlight = vec3(0.6, 0.7, 1.0) * SKY_MOON * 3.0 * smoothstep(-0.1, 0.05, -sun.y);
	float towards = dot(direction, lightWay);
	// how much of the light gets through the cloud on this line of sight, by how much cloud the line passed
	float through = exp(-cloud * 2.6);
	// sent on forwards: strongly within a few degrees of the light, a little out to a right angle
	float forwards = min(0.36 / pow(1.64 - 1.6 * towards, 1.5) * 0.07, 3.5) * through;
	// shading itself: seen from the side away from the light, the thicker the darker
	float lee = smoothstep(0.2, -0.6, towards * sign(lightWay.y) * (direction.y > 0.0 ? -1.0 : 1.0));
	float shaded = mix(1.0, mix(1.0, 0.45, smoothstep(0.35, 0.95, cloud)), direction.y > 0.0 && lightWay.y > 0.0 ? 1.0 : lee);
	vec3 light = (sunlight + moonlight) * (brightness * shaded + forwards) + skyAtmosphere(vec3(0.0, 1.0, 0.0)) * 1.2;
	vec3 colour = pow(1.0 - exp(-light * uTime.z), vec3(1.0 / 2.2));
	fragColor = vec4(colour, cloud);
}
