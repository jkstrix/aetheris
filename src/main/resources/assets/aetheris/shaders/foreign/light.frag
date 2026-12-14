#version 460 core
// Relights what the game and other mods drew over the engine's terrain since the terrain was lit (entities, block
// entities, anything a mod draws with its own shader), so that it sits in the same
// light as the terrain: the sun and its shadows, less light from the sky, and the same fitting to the screen.
//
// Those pixels arrive already lit by whoever drew them. Their own colour is not known, only the lit result, so the
// game's lighting is divided out as nearly as it can be estimated and the engine's put in its place. The estimate uses
// the light levels of the terrain behind the pixel, which for a creature standing on the ground are near enough its own;
// where there is no terrain behind (something against the sky) full sky light is assumed. The game's own shading by
// direction stays in the colour; it is mild and gives shape.

#include "lib/terrain_frame.glsl"

// The frame being drawn into, and its depth: each pixel reads its own colour and depth and writes the colour back
// relit (TerrainRenderer.relightForeign says so to the device first). With FOREIGN_COPY defined these are instead
// the copies foreign/copy.frag made, whose colour has alpha 1 where a pixel is to be relit.
layout(binding = 0) uniform sampler2D uForeign;
layout(binding = 1) uniform sampler2D uForeignDepth;
#ifndef FOREIGN_COPY
// the engine's terrain, as deep as it was drawn
layout(binding = 4) uniform sampler2D uTerrainDepth;
// the picture as it stood just before the hand was drawn
layout(binding = 9) uniform sampler2D uBeforeHand;
#endif
layout(binding = 2) uniform sampler2D uAlbedo;
layout(binding = 3) uniform sampler2D uLight;
layout(binding = 5) uniform sampler2D uLightmap;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;
// the light sources' shadow pictures; bound only when some light has them
layout(binding = 8) uniform sampler2DShadow uLightShadows;
// which light sources matter in each cell of the space round the camera; bound only when uLightGrid.w says so
layout(binding = 11) uniform sampler2D uLightCells;

// the tracer's late rays (lib/late_rays.glsl); bound only when uDepthScale.w says there are such answers this frame
layout(binding = 12) uniform sampler2D uLateRays;
#ifdef LIGHT_AROUND
// the terrain's light levels round about, averaged once a frame (foreign/light_around.frag): read blended at the pixel
layout(binding = 10) uniform sampler2D uLightAround;
#endif

// the lightmap's two fixed places come from the full-screen triangle, built with this (lib/fullscreen.vert; review SH6)
#define LIGHTMAP_ENDS 5
#include "lib/lighting.glsl"
#include "lib/late_rays.glsl"
#include "lib/pixel_number.glsl"

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;
#ifdef SCENE_FLOAT
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT), and never with FOREIGN_COPY: what is relit is
// written into the game's frame as ever and into the float scene beside it (held to the range the frame holds it to),
// and what was drawn into the frame alone over the terrain or the sky and is not relit (a round shadow, a block's cracks,
// a sky the game draws) is taken back into the float scene as the frame has it (lib/scene_take_back.glsl). The float scene
// is read here at each pixel, as the frame is.
layout(location = 1) out vec4 sceneColor;
layout(binding = 14) uniform sampler2D uScene;
#include "lib/screen_grain.glsl"
#ifdef SCENE_LIGHT
// (where the float scene holds light, SCENE_LIGHT: review SH15, stage 2; what is written into it is the light the colour
// stands for, lib/screen_fit.glsl, and it is fitted to the screen before it is compared with the frame)
#include "lib/screen_fit.glsl"
#endif
#include "lib/scene_take_back.glsl"
#endif

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// a light from outside that Veil also draws on these pixels is left to Veil here (lib/lighting.glsl, sharedLightsFall)
	sharedLightsFall = false;
	// where the surface is, and which way it faces, from the depth it was drawn at
	float depth = texelFetch(uForeignDepth, pixel, 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	vec3 faceNormal = normalize(cross(dFdx(position), dFdy(position)));
	// (A small thing far off is a pixel or two, and no direction can be had from one pixel: the sum above is then no
	// number at all, and everything worked out from it. Such a thing is taken to face the eye. Left as it was, bats
	// and spiders seen against lit walls were drawn black, and flickered as they moved from pixel to pixel.)
	if (any(isnan(faceNormal)) || any(isinf(faceNormal)))
		faceNormal = -normalize(position);
	if (dot(faceNormal, position) > 0.0)
		faceNormal = -faceNormal;
#ifdef FOREIGN_COPY
	vec4 drawn = texelFetch(uForeign, pixel, 0);
	if (drawn.a == 0.0)
		discard;
	float marked = drawn.a;
#else
	// A pixel is someone else's when the frame's depth there is nearer than the terrain's. The hand is drawn after the
	// world: it is whatever is not as the picture stood just before the hand was drawn. (The game clears the frame's
	// depth before the hand, and the hand was once taken to be whatever had a depth at all; but the frame's depth may be
	// neither cleared nor written by the hand, and then that was the whole picture.)
	if (uPyramid.w > 0.5) {
		vec3 changed = abs(texelFetch(uForeign, pixel, 0).rgb - texelFetch(uBeforeHand, pixel, 0).rgb);
		if (max(changed.r, max(changed.g, changed.b)) < 1.5 / 255.0)
			discard;
	}
	// (the terrain's depth is cleared to 1 and written wherever the G-buffer is, so it says by itself where there is
	// terrain; the albedo's alpha was read only to ask the same: review SH7)
	float terrainDepth = texelFetch(uTerrainDepth, pixel, 0).r;
	// the two depths of a terrain pixel are the same number kept two ways, and differ by less than this
#ifdef SCENE_FLOAT
	if (uPyramid.w < 0.5 && depth >= terrainDepth - 3.0e-7) {
		vec4 frame = texelFetch(uForeign, pixel, 0);
		if (!takenBack(frame, texelFetch(uScene, pixel, 0)))
			discard;
		fragColor = frame;
#ifdef SCENE_LIGHT
		sceneColor = vec4(screenUnfit(frame.rgb), frame.a);
#else
		sceneColor = frame;
#endif
		return;
	}
#else
	if (uPyramid.w < 0.5 && depth >= terrainDepth - 3.0e-7)
		discard;
#endif
	vec4 drawn = texelFetch(uForeign, pixel, 0);
	float marked = drawn.a;
	drawn.a = 1.0;
#endif
	// an outline pixel has a neighbour on another surface, and no direction can be had from it: it is lit as if it
	// faced half towards the sun
	bool outline = abs(dFdx(depth)) + abs(dFdy(depth)) > 0.002 * (1.0 - depth) + 1.0e-5;

	// The hand is lit as the place the player stands is lit, and shadowed if that place is. It is drawn with a view of
	// its own, so its position and direction as worked out above are not to be trusted: it is lit as if it faced half
	// towards the sun, with a little of its shape kept.
	bool hand = uPyramid.w > 0.5;
	// The light levels where the creature is are not known; those of the terrain round about on the screen stand in for
	// them. Taken from a wide spread of places and averaged, not from the one pixel behind: read pixel by pixel, the
	// outline of whatever stood behind a creature was printed onto it, bright post and dark gap alike, and the creature
	// looked as if it could be seen through. Places with no terrain (the sky) are left out; with none at all, full sky
	// light is assumed.
	vec2 levels;
	if (hand) {
		levels = vec2(uSunDirection.w, uSunColor.w);
	} else {
#ifdef LIGHT_AROUND
		// (the same average made once a frame and read once here, in place of the 25 places below: review SH12)
		levels = texture(uLightAround, vScreen).xy * 255.0;
#else
		ivec2 size = textureSize(uLight, 0);
		float reach = float(max(size.y / 14, 8));
		// Each pixel looks at places a little differently spread (turned by an amount that differs from pixel to pixel),
		// so that where one of the places crosses the edge of something, the change falls on scattered pixels and not
		// along a line.
		// (still, or moving while a temporal filter is on: lib/pixel_number.glsl)
		float turn = pixelNumberNow() * 6.28318530718;
		mat2 spread = mat2(cos(turn), sin(turn), -sin(turn), cos(turn)) * reach;
		vec2 sum = vec2(0.0);
		for (int dy = -2; dy <= 2; dy++)
			for (int dx = -2; dx <= 2; dx++) {
				ivec2 place = clamp(pixel + ivec2(spread * vec2(dx, dy)), ivec2(0), size - 1);
				// A place with no terrain is open sky, and counts as that: full sky light and no block light. (Left out
				// of the count, as such places first were, a creature seen against the sky was lit by the one or two
				// places that did find terrain, and the estimate jumped each time one of them crossed a block's edge:
				// the block's outline showed as a band across the creature.)
				sum += texelFetch(uAlbedo, place, 0).a > 0.0 ? texelFetch(uLight, place, 0).xy : vec2(0.0, 240.0 / 255.0);
			}
		levels = sum / 25.0 * 255.0;
#endif
	}
	// The things that are treated apart (integration.EntityLightBoxes): which box this pixel is in, if any. A boat on deep
	// water, or something swimming in it, is given the light levels the game drew it in: the terrain round about it on the
	// screen is the lake's bed, seen through water that is drawn only later, whose sky light the water above it has taken
	// down, and in that stand-in for its light a boat in the sun was drawn far brighter than its place could make it, and
	// glowed as though it were a lamp.
	int boxMarks = 0;
	if (!hand) {
		int boxes = int(uEntityBoxCount.x + 0.5);
		for (int i = 0; i < boxes; i++) {
			vec3 low = uEntityBoxes[i * 2].xyz, high = uEntityBoxes[i * 2 + 1].xyz;
			if (all(greaterThanEqual(position, low)) && all(lessThanEqual(position, high))) {
				// (boxes may overlap, a rider's and its boat's: what any of them says holds, and the nearest's light levels)
				int marks = int(uEntityBoxes[i * 2].w + 0.5);
				if ((marks & ENTITY_BOX_OWN_LIGHT) != 0 && (boxMarks & ENTITY_BOX_OWN_LIGHT) == 0) {
					float own = uEntityBoxes[i * 2 + 1].w;
					float block = floor((own + 0.5) / 16.0);
					levels = vec2(block, own - block * 16.0) * 16.0;
				}
				boxMarks |= marks;
			}
		}
	}
	vec3 fromBlocks = toLinear(lightmapColor(uLightmap, vec2(levels.x, 0.0)).rgb);
	// (the place's own lightmap texel, read once for the three uses below: review SH6)
	vec3 placeTexel = lightmapColor(uLightmap, levels).rgb;
	vec3 gameLight = toLinear(placeTexel);
	// (the sky's share is worked out without the block light, as lib/lighting.glsl's surfaceLight does and for its reason)
	vec3 fromSky = max(toLinear(lightmapColor(uLightmap, vec2(0.0, levels.y)).rgb) - lightmapNone(), 0.0);
	// A light carried in the hand lights the hand, and the thing itself glows: the game draws both in the light of the
	// place the player stands, so in the dark a torch in the hand was as dark as the hand. With a light carried
	// (uPyramid.w says how strong, above the 1 that says this is the hand) the hand is lit by block light of that level.
	// (and which side of the screen it is held on, twice that added: 1 right, 2 left, 3 both)
	// (four times the side a torch is held on is added to that again, for bloom/composite.frag)
	float heldSides = hand ? mod(floor((floor(uPyramid.w) - 1.0) * 0.5 + 0.5), 4.0) : 0.0;
	float held = hand ? fract(uPyramid.w) * 256.0 : 0.0;
	if (held > levels.x)
		fromBlocks = toLinear(lightmapColor(uLightmap, vec2(held, 0.0)).rgb);

	// Softer than terrain's: a creature is not made of flat faces, and the direction worked out from depth is coarse.
	// A surface turned from the sun still takes a little of it, so no side of a creature goes flat black.
	float towards = dot(faceNormal, uSunDirection.xyz);
	float facing = outline ? 0.5 : mix(max(towards, 0.0), towards * 0.5 + 0.5, 0.5);
	if (hand) {
		facing = mix(0.5, facing, 0.4);
		position = vec3(0.0);
		faceNormal = uSunDirection.xyz;
	}
	// With rays, a thing drawn over the terrain was given a ray of its own towards the sun once it was drawn (the late
	// rays), read here in place of the shadow maps, with the colour stained glass on its way gave the light. Not the hand,
	// which is drawn later still and is lit as the place the player stands is lit: from the maps, which with rays are the
	// sun's maps traced by rays (the renderer binds them in the drawn maps' place). Nor what is seen through water or
	// glass, whose ray went from the water or glass: it reads the traced maps too.
#ifdef GL41
	// (no rays on OpenGL 4.1, and so no late rays to read: lib/lighting.glsl, tracedSun)
#else
	if (!hand && uDepthScale.w > 0.5) {
		vec3 tint;
		float arrives = lateSun(uLateRays, pixel, 1.0, tint);
		if (arrives >= 0.0) {
			tracedSun = arrives;
			tracedSunTint = tint;
		}
	}
#endif
	// (the far shadow map, where this pass reads it, is looked up off the face the creature's surface most nearly is)
	farShadowNormal = faceNormal;
	vec3 sun = uSunColor.rgb * facing * sunArrives(position, faceNormal, vec4(levels / 255.0, 0.0, 1.0)) * tracedSunTint;
	// Light sources light a creature from where they are, as they do the terrain, and a light the player carries lights
	// it too. Not the hand: where the hand is and how it faces are not known well enough (see above).
	if (!hand) {
		vec3 gleam = vec3(0.0), carried;
		directBlockLight(fromBlocks, levels.x / 16.0, position, faceNormal, faceNormal, normalize(-position), 1.0, vec3(0.04), gleam, carried);
		fromBlocks += carried;
		// With rays the terrain near a lamp takes the lamp's light directly and is a good deal brighter for it than the
		// game's level alone made it (lib/lighting.glsl, directBlockLight); no rays are sent for creatures, so they are
		// given as much more by rule, or a pig under a street lamp stands dark against a bright wall.
#ifndef GL41
		if (uEntityShadow.y > 0.5)
			fromBlocks *= 1.8;
#endif
	}
	vec3 engineLight = fromBlocks + fromSky * SKY_FILL + sun;
	// never more than a few times brighter than drawn: in deep darkness the game's light is nearly nothing to divide by
	// (the hand with a light in it, more: in the dark it is the one bright thing)
	vec3 change = min(engineLight / max(gameLight, vec3(0.02)), vec3(held > levels.x ? 30.0 : 6.0));
	vec3 relit = toScreen(toLinear(drawn.rgb) * change);
#ifdef SCENE_LIGHT
	sceneCore = toLinear(drawn.rgb) * change;
#endif
	// under water a creature is seen through the water as the terrain is (the game's own fog is put out of sight then);
	// not the hand, which is at the eye
	if (lookSubmerged() && !hand)
		relit = lookWater(relit, position);
	// What gives off light of its own: a lamp's lit lens, lava in a tank, a creature's glowing eyes. Its maker draws it
	// at full brightness whatever the light where it is, and what is drawn so carries a mark in the frame's alpha (239
	// of 255 by the game's shaders, 251 by Flywheel's: mixin.LightTextureMixin, AetherisClient.FULL_BRIGHT_MARK). It is left as bright as it was drawn, and marked in this frame's alpha for
	// bloom to spread (bloom/bright.frag); its darker parts less, so that a fitting drawn with its lens does not shine.
	// (Its being drawn brighter than the light of the place could make it tells nothing: the place is lit by the thing
	// itself. Nor does its being inside a light-giving block: a lamp's head may hang a block away from what gives the
	// light. Both were tried, and the owner's lamps stayed painted, or glowed in part.)
	float most = max(drawn.r, max(drawn.g, drawn.b));
	float glows = !hand && marked * 255.0 > 236.5 && marked * 255.0 < 252.5 ? smoothstep(0.3, 0.65, most) : 0.0;
	// how bright the light of the place could make anything drawn here, as the game draws it
	vec3 placeLight = placeTexel;
	float could = max(placeLight.r, max(placeLight.g, placeLight.b));
	// How much of the pixel is left as it was drawn, where that is not how much it glows (glowing eyes, below), and what
	// it is left as.
	float kept = -1.0;
	vec3 asDrawn = drawn.rgb;
	// Glowing eyes (a spider's, an enderman's, a phantom's), a breeze's eyes, a warden's glowing parts, the drowned's
	// eyes and mouth and a glow squid's bright parts (integration.GlowMarks, GlowLayer): they carry a mark of their own,
	// 230 of 255, left in the frame's alpha as they were drawn (a texel partly clear leaves more, which falls in the
	// full-brightness mark's range above and glows by it). They are left as drawn, in the light of the place or none: the
	// game draws them at full brightness over the creature, and relit as the creature is they were put back into its light
	// and did not glow by day. Bloom spreads them less where the place is bright: the same glow is a smaller part of a
	// bright day than of the night, and spread as strongly as a lamp's lens it would blur the creature's face.
	if (!hand && marked * 255.0 > 226.5 && marked * 255.0 <= 236.5) {
		kept = 1.0;
		glows = mix(0.8, 0.35, smoothstep(0.35, 0.6, could));
		// (under water seen through the water as the creature is: a drowned's eyes fade into the murk with it)
		if (lookSubmerged())
			asDrawn = lookWater(asDrawn, position);
	}
	// (and, for what is drawn in a way that loses the mark: what is bright and inside a block that is a light source. Not a
	// creature, a boat or a thing lying there that stands in such a block, integration.EntityLightBoxes: the owner's
	// "entities standing in torches glow and bloom", the bright part of a creature in a torch's block taken for its lens.)
	if (!hand && glows == 0.0 && most > 0.45 && (boxMarks & ENTITY_BOX_IN_LAMP) == 0) {
		int count = int(uLightInfo.x + 0.5);
		for (int i = 0; i < count; i++) {
			if (uLightColor[i].w > 0.5 && uLightColor[i].w < 1.5)
				continue;
			// (nor a light from outside the engine, which is no block: terrain.AddedLights, marks of 128 and up)
			if (uLightColor[i].b >= 8.0 * 128.0)
				continue;
			vec3 from = abs(position - uLightPlace[i].xyz);
			// (a beacon's beam: what is bright and stands in the column over a beacon, however high. A beacon's light is
			// marked, 32 in the steps of 8 its blue carries: McTerrainSource.BEAM)
			if (lampIsBeacon(uLightColor[i].b) && max(from.x, from.z) < 0.45 && position.y > uLightPlace[i].y) {
				glows = 0.8;
				break;
			}
			if (max(from.x, max(from.y, from.z)) < 0.56) {
				glows = smoothstep(0.45, 0.8, most);
				break;
			}
		}
		// (and the far lamps' blocks likewise, in the cell of their grid this is in: docs/phases/16-far-lamps.md)
		if (glows == 0.0)
			glows = farFittingGlow(position, most);
	}
	// And what glows of a creature drawn without the mark above (a mod's glowing parts drawn its own way): in the dark it
	// is known by being drawn far brighter than anything the light of the place could show. (That rule tells nothing where
	// a lamp lights its own surroundings, which is why lamps are not known by it; and nothing by day, where the mark is
	// what tells.)
	if (!hand && glows == 0.0)
		glows = 0.8 * smoothstep(could * 1.3 + 0.25, could * 1.3 + 0.5, most) * (1.0 - smoothstep(0.35, 0.6, could));
	if (hand) {
		// A light carried glows too: the brightest parts of what is held on the side of the screen a light is held on
		// (its flame, not its stick; not the arm that holds it; and not the sword in the other hand). How bright a part
		// is in itself is what the game drew of it over the light the game drew it in. It is lit already, by its own
		// light; it is made a little brighter and marked for bloom.
		bool right = gl_FragCoord.x > 0.5 * float(textureSize(uForeign, 0).x);
		vec3 drawnIn = placeTexel;
		float own = most / max(max(drawnIn.r, max(drawnIn.g, drawnIn.b)), 0.08);
		// What is drawn brighter than the light of the place could make it, or carries the mark of full brightness, was
		// drawn lit by whoever drew it (a mod that draws a held torch or lantern as giving light): it is left as drawn,
		// not lit again, which made a held torch a white shape; and how bright it is in itself is how bright it is.
		bool drawnLit = own > 1.2 || marked * 255.0 > 236.5 && marked * 255.0 < 252.5;
		if (drawnLit) {
			relit = drawn.rgb;
			own = most;
		}
		if (held > 0.0 && (heldSides > 2.5 || (right ? heldSides > 0.5 && heldSides < 1.5 : heldSides > 1.5)))
			glows = smoothstep(0.8, 0.97, own);
		relit *= 1.0 + 0.25 * glows;
	} else
		relit = kept >= 0.0 ? mix(relit, asDrawn, kept) : mix(relit, drawn.rgb, glows);
	// and whatever else may go wrong in the sums, a thing is never painted out: it keeps the colour it was drawn in
	if (any(isnan(relit)) || any(isinf(relit)))
		relit = drawn.rgb;
	fragColor = vec4(relit, 1.0 - 0.9 * glows);
#ifdef SCENE_FLOAT
	sceneColor = clamp(fragColor, 0.0, 1.0);
#ifdef SCENE_LIGHT
	// (with the light above what the screen can show of the light it was relit by: lib/screen_fit.glsl)
	sceneColor.rgb = sceneLight(sceneColor.rgb, sceneCore);
#endif
#endif
}
