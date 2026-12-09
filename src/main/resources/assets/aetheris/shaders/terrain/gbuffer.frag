#version 460 core
// See gbuffer.vert. The layers written here are read by terrain/resolve.frag; the two must be changed together.
//
// Built twice. With NO_DISCARD it throws no fragment away, and draws the quads that need none thrown away (no holes, not
// the End portal's surface: mesh.TerrainVertex.mayDiscard, which must agree with the two tests below). A shader that can
// discard keeps most cards from testing depth before it runs, and this one is dear; built without, every fragment
// hidden behind what is already drawn is dropped before it is shaded. Without NO_DISCARD it draws the rest. With
// ROUGHNESS_AS_GIVEN the roughness is written as the specular map gives it, not widened where the normal map turns within
// a pixel (review SH20, below).

#include "lib/terrain_frame.glsl"
#include "lib/rift.glsl"
#include "lib/glass.glsl"
#include "lib/endvoid.glsl"
#include "lib/pixel_number.glsl"
#include "lib/within_texture.glsl"

layout(binding = 0) uniform sampler2D uAtlas;
// the same layout as the atlas, holding each texture's LabPBR maps (PbrAtlases)
layout(binding = 1) uniform sampler2D uNormalAtlas;
layout(binding = 2) uniform sampler2D uSpecularAtlas;
#ifdef TEXTURE_LIGHTS
// and, in the same layout again, the light each texture's glowing parts lend the rest of it (material.TextureGlow): the
// square root of a third of it. One black pixel while nothing lends any.
layout(binding = 3) uniform sampler2D uLentAtlas;
#endif

in vec2 vUv;
in vec4 vColor;
in float vOcclusion;
in vec2 vLight;
flat in vec3 vNormal;
flat in vec3 vTangent;
flat in float vHandedness;
flat in uint vFlags;
flat in uint vMaterial;
flat in vec4 vUvBounds;
flat in uint vAtlasFill;
in vec3 vPosition;

// base colour; alpha 1 marks a pixel the engine's terrain covers (the layer is cleared to 0)
layout(location = 0) out vec4 oAlbedo;
// xy: the normal, octahedral, moved from -1..1 into 0..1; alpha: 1 for a surface the game does not shade by direction
layout(location = 1) out vec4 oNormal;
// x: roughness, y: reflectance as LabPBR codes it (230 of 255 and above name a metal), z: ambient occlusion,
// w: porosity and subsurface scattering as LabPBR codes them
layout(location = 2) out vec4 oMaterial;
// x: block light, y: sky light, each 0 to 240 over 255; z: light the surface gives off; w: how much of the sun's light
// reaches the surface past its own face and its own relief (1 for all of it)
layout(location = 3) out vec4 oLight;
// the depth this fragment was drawn at (the layer is cleared to 1, the far end of the view, which reads as "no terrain")
// the depth, and beside it the distance ahead, exact at any range (review SH3: a layer of one float, as by default, keeps
// the depth alone; TerrainRenderer.LINEAR_DISTANCE)
layout(location = 4) out vec2 oDepth;

// How far below its face a texture's relief can reach, in blocks (LabPBR: a height of 0 is a quarter of a block down).
const float RELIEF_DEPTH = 0.25;
// Beyond this many blocks from the camera relief is not drawn; it fades out over the last two fifths of the way.
const float RELIEF_RANGE = 48.0;
const int RELIEF_STEPS = 32, REFINE_STEPS = 6, SHADOW_STEPS = 16;
// What the normal and specular atlases hold wherever a texture has no map of its own, at every level (material.PbrAtlases:
// DEFAULT_NORMAL, and NO_SPECULAR as the specular atlas is drawn from): the numbers a reading there gives, put in without
// the reading for a quad marked as showing only that (vAtlasFill; material.AtlasFill).
const vec4 NORMAL_FILL = vec4(128.0 / 255.0, 128.0 / 255.0, 1.0, 1.0), SPECULAR_FILL = vec4(0.0, 10.0 / 255.0, 0.0, 0.0);

// Keeps a texture coordinate inside the part of the atlas this quad shows, by repeating that part (and off its very edge:
// lib/within_texture.glsl).
vec2 withinQuad(vec2 uv) {
	vec2 size = max(vUvBounds.zw - vUvBounds.xy, vec2(1.0e-6));
	return withinTexture(vUvBounds.xy + mod(uv - vUvBounds.xy, size), vUvBounds, vec2(textureSize(uAtlas, 0)));
}

// How far below the face the texture's surface is at a point, 0 at the face to 1 at the deepest.
float reliefDepth(vec2 uv) {
	return 1.0 - textureLod(uNormalAtlas, withinQuad(uv), 0.0).a;
}

void main() {
	// The End portal's surface: a face the mesher lays just over the game's own portal (McTerrainSource), which with the
	// look on is the cosmic ocean of lib/endvoid.glsl and with it off is not drawn, so that the game's shows.
	if (vMaterial == 32u && (vFlags & FLAG_FLUID) == 0u) {
#ifndef NO_DISCARD
		if (uLook.x <= 0.0)
			discard;
#endif
		oAlbedo = vec4(endOcean(vPosition, vNormal), 1.0);
		oNormal = vec4(packNormal(vNormal) * 0.5 + 0.5, 0.0, 0.0);
		oMaterial = vec4(1.0, 0.04, 1.0, 0.0);
		// (253 of 255 in the glow: "its own colour and nothing else" to the lighting, lib/lighting.glsl)
		oLight = vec4(vLight, 253.0 / 255.0, 0.0);
		oDepth = vec2(gl_FragCoord.z, 1.0 / gl_FragCoord.w);
		return;
	}
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	bool engineLit = uDebug.y > 0.5;
	// how the texture coordinates and the position change across the screen, taken before anything branches
	vec2 uvAcross = dFdx(vUv), uvDown = dFdy(vUv);
	vec3 positionAcross = dFdx(vPosition), positionDown = dFdy(vPosition);
	vec3 down = cross(vNormal, vTangent) * vHandedness;

	vec2 uv = vUv;
	float sunReaches = 1.0;
	if (engineLit) {
		// the sun's direction in the surface's own frame: across the texture, down it, and out of the face
		vec3 sun = vec3(dot(uSunDirection.xyz, vTangent), dot(uSunDirection.xyz, down), dot(uSunDirection.xyz, vNormal));
		// a face turned from the sun gets none of it, whatever its normal map says
		// Plants and the like, which the game does not shade by direction, are thin cards standing upright: lit by which
		// way a card faces, half of each plant would be black. They take the sun whichever way they face.
		sunReaches = (vFlags & FLAG_UNSHADED) != 0u ? 1.0 : smoothstep(0.0, 0.08, sun.z);

		float fade = 1.0 - smoothstep(RELIEF_RANGE * 0.6, RELIEF_RANGE, length(vPosition));
		vec3 toCamera = normalize(-vPosition);
		vec3 view = vec3(dot(toCamera, vTangent), dot(toCamera, down), dot(toCamera, vNormal));
		if (uDebug.z > 0.0 && fade > 0.0 && view.z > 0.0 && (vFlags & FLAG_FLUID) == 0u) {
			// how much of the atlas one block along the surface covers, across and down the texture
			vec2 alongTangent = vec2(dot(positionAcross, vTangent), dot(positionDown, vTangent));
			vec2 alongDown = vec2(dot(positionAcross, down), dot(positionDown, down));
			vec2 uvPerBlock = vec2(dot(vec2(uvAcross.x, uvDown.x), alongTangent) / max(dot(alongTangent, alongTangent), 1.0e-12),
				dot(vec2(uvAcross.y, uvDown.y), alongDown) / max(dot(alongDown, alongDown), 1.0e-12));
			// Seen nearly edge-on, relief is eased away: the line of sight then crosses many texels for each step of depth,
			// more than the steps can follow, and what should be relief comes out as lines across the surface.
			float glancing = smoothstep(0.06, 0.32, view.z);
			vec2 uvPerDepth = uvPerBlock * RELIEF_DEPTH * uDebug.z * fade * glancing;

			// Follow the line of sight down into the texture until it meets the relief. The line is held to a least
			// steepness so that faces seen edge-on do not smear.
			vec2 sightSlope = -view.xy / max(view.z, 0.2) * uvPerDepth;
			float stride = 1.0 / float(RELIEF_STEPS);
			// Each pixel begins its steps a different fraction of a step down. Begun alike, every pixel's steps fall at the
			// same depths, and the depths show as bands (the project owner saw them as horizontal lines on a floor).
			// (still, or moving while a temporal filter is on: lib/pixel_number.glsl)
			float depth = -stride * pixelNumberNow();
			// (the normal atlas's fill is at the surface: its alpha is 1)
			float surface = (vAtlasFill & 1u) != 0u ? 0.0 : reliefDepth(vUv);
			// A point at the very top of the relief cannot be passed by the line of sight, nor shaded by relief: and that
			// is every point of a texture that has no height map at all, which used to cost eight readings here, and
			// twenty-four in the sun, to learn nothing.
			bool sunk = surface > 0.0;
			for (int i = 0; sunk && i < RELIEF_STEPS && depth < surface; i++) {
				depth += stride;
				surface = reliefDepth(vUv + sightSlope * depth);
			}
			if (sunk && depth > 0.0) {
				// the meeting point is within the last stride: halve down onto it
				float above = max(depth - stride, 0.0), below = depth;
				for (int i = 0; i < REFINE_STEPS; i++) {
					float middle = (above + below) * 0.5;
					if (middle < reliefDepth(vUv + sightSlope * middle))
						above = middle;
					else
						below = middle;
				}
				depth = below;
				vec2 found = vUv + sightSlope * depth;
				uv = withinQuad(found);

				// From there, look back up towards the sun: relief standing in the way shades the point.
				if (uDebug.w > 0.5 && sunReaches > 0.0 && uSunColor.r + uSunColor.g + uSunColor.b > 0.0) {
					vec2 sunSlope = sun.xy / max(sun.z, 0.1) * uvPerDepth;
					float lit = 1.0;
					for (int i = 1; i <= SHADOW_STEPS; i++) {
						float risen = depth * float(i) / float(SHADOW_STEPS);
						float buried = (depth - risen) - reliefDepth(found + sunSlope * risen);
						lit = min(lit, 1.0 - clamp((buried - 0.01) * 24.0, 0.0, 1.0));
					}
					sunReaches *= mix(1.0, lit, fade);
				}
			}
		}
	}

	// The maps are read where the line of sight met the relief, but with the mip level the flat face would use: the
	// found coordinates jump where the texture repeats, and a level chosen from them would show as seams.
	// (glass with the same glass beside it has no frame along that side: lib/glass.glsl)
	if ((vFlags & FLAG_FLUID) == 0u)
		uv = joinedGlass(uv, vPosition, vNormal, vMaterial);
	// (and never from the texture beside the quad's in the atlas: lib/within_texture.glsl)
	uv = withinTexture(uv, vUvBounds, vec2(textureSize(uAtlas, 0)));
	vec4 color = (noMips ? textureLod(uAtlas, uv, 0.0) : textureGrad(uAtlas, uv, uvAcross, uvDown)) * vColor;
#ifndef NO_DISCARD
	if ((vFlags & FLAG_CUTOUT) != 0u && color.a < (noMips ? 0.1 : 0.5))
		discard;
#endif
	vec4 normalMap = NORMAL_FILL, specularMap = SPECULAR_FILL;
	if ((vAtlasFill & 1u) == 0u)
		normalMap = noMips ? textureLod(uNormalAtlas, uv, 0.0) : textureGrad(uNormalAtlas, uv, uvAcross, uvDown);
	if ((vAtlasFill & 2u) == 0u)
		specularMap = noMips ? textureLod(uSpecularAtlas, uv, 0.0) : textureGrad(uSpecularAtlas, uv, uvAcross, uvDown);

	// the map's normal is given across and down the texture, centred on 128 of 255; turn it into the world's
	// directions with the surface's own frame
	vec2 tilt = clamp((normalMap.xy * 255.0 - 128.0) / 127.0, -1.0, 1.0);
	// The map's tilt is drawn stronger than it is given. With the sun and the light from all round balanced to vanilla's
	// levels, the sun is a smaller share of the light than a shader pack gives it, and the map's shading with it; the
	// project owner found the relief's shading had been lost.
	// Drawn stronger only up to a lean of 0.8, or the map's own where that is more. Clamped across and down apart, as it
	// was, a texel leaning more than about 0.6 came out lying flat in the face: the bevelled edges and domes of SPBR's
	// maps (a melon's rim, the corners of bricks, cobblestone's stones) then mirrored the sky edge-on and caught a low sun
	// side-on, in lines along the edges of every block (the owner: "the strangeness happening with the watermelon and
	// edges of the blocks"). Below that lean (most maps, all over) nothing changes.
	if (engineLit) {
		vec2 stronger = tilt * 1.6;
		float lean = length(stronger), most = max(length(tilt), 0.8);
		tilt = lean > most ? stronger * (most / lean) : stronger;
	}
	float out_ = sqrt(max(0.0, 1.0 - dot(tilt, tilt)));
	vec3 normal = normalize(vTangent * tilt.x + down * tilt.y + vNormal * out_);

	// Shaded as the game shades, a surface is shaded by the way its face points and by nothing else: a resource pack's
	// normal map must not tilt it, or "as vanilla" is bumpier than vanilla.
	if (!engineLit)
		normal = vNormal;

	// and they are lit as the ground they grow from is: as if they faced up
	if (engineLit && (vFlags & FLAG_UNSHADED) != 0u)
		normal = vec3(0.0, 1.0, 0.0);

	oAlbedo = vec4(color.rgb, 1.0);
	oNormal = vec4(packNormal(normal) * 0.5 + 0.5, 0.0, (vFlags & FLAG_UNSHADED) != 0u ? 1.0 : 0.0);
#ifdef LAVA_FALL
	// Lava that is not still (integration.terrain.LavaFalls marks it, with -Daetheris.lavaFall=true; otherwise nothing is
	// marked), for the lighting to draw it on the move (lib/lava.glsl): in the normal's spare number, as a whole number of
	// its 1023 steps, clear of the rift's mark (a quarter) and far water's (over a half). A side face: where its fall
	// begins, from LAVA_FALL_STEPS up. A top: the way it flows, from LAVA_FLOW_STEPS up, which is the way the game turned
	// its flowing texture to run (down the texture: the game's flowing lava runs down its texture).
	if ((vFlags & (FLAG_FLUID | FLAG_EMITS_WHOLE)) == (FLAG_FLUID | FLAG_EMITS_WHOLE) && vMaterial != 0u) {
		if (abs(vNormal.y) < 0.5) {
			oNormal.z = float(LAVA_FALL_STEPS + (vMaterial - 1u) % uint(LAVA_FALL_REPEAT)) / 1023.0;
		} else if (dot(down.xz, down.xz) > 1.0e-4) {
			int turns = int(mod(floor(atan(down.z, down.x) / 6.2831853 * float(LAVA_FLOW_TURNS) + 0.5), float(LAVA_FLOW_TURNS)));
			oNormal.z = float(LAVA_FLOW_STEPS + turns) / 1023.0;
		}
	}
#endif
	float roughness = 1.0 - specularMap.r;
#if defined(NO_DISCARD) && !defined(ROUGHNESS_AS_GIVEN)
	// Seen from far off, several texels of a normal map that tilt differently fall in one pixel. The mip level averages them
	// into a flatter normal and the roughness does not rise to make up for it, so a polished block with a normal map glitters
	// as the camera moves: its highlight is drawn as narrow as one texel's, at whichever tilt the pixel happens on (review
	// SH20). The usual cure (Tokuyoshi and Kaplanyan's, as Filament has it): widen the highlight by how fast the mapped normal
	// turns across the screen, the change from this pixel to the next standing for the spread of normals within it, its
	// variance added to the square of GGX's roughness (the square of this perceptual roughness: lib/lighting.glsl) and held
	// to a fifth. Only where a pixel covers a texel or more of the map: magnified, the map's texels are drawn whole, and the
	// change at a texel's edge is no spread within a pixel. Where the normal does not turn (a texture with no normal map, as
	// every vanilla one) nothing changes, to the bit. Only in the variant that throws no fragment away, so that the change
	// is taken with all four pixels of a square alive: the solid blocks, where polished stone and metal are.
	vec3 normalAcross = dFdxFine(normal), normalDown = dFdyFine(normal);
	vec2 texels = vec2(textureSize(uNormalAtlas, 0));
	float covered = smoothstep(0.5, 1.0, max(length(uvAcross * texels), length(uvDown * texels)));
	float spread = min(2.0 * 0.15 * (dot(normalAcross, normalAcross) + dot(normalDown, normalDown)), 0.2) * covered;
	if (engineLit && (vFlags & FLAG_UNSHADED) == 0u && spread > 0.0)
		roughness = sqrt(sqrt(clamp(roughness * roughness * roughness * roughness + spread, 0.0, 1.0)));
#endif
	// (the normal map's own occlusion belongs to the engine's lighting only, for the same reason)
	oMaterial = vec4(roughness, specularMap.g, vOcclusion * (engineLit ? normalMap.b : 1.0), specularMap.b);
	// LabPBR: alpha 255 means the surface gives off no light; below that it is the strength
	// What gives off light of its own: what the pack's map says, and the bright parts of a block that is a light (its
	// bulb, lens or flame, not its dark fitting). Without the second a lit lamp was a painted shape, lit like the wall
	// behind it (the owner: "lights don't seem bright, they are just a flat colour, like they are painted").
	float glows = specularMap.a > 0.999 ? 0.0 : specularMap.a;
#ifdef TEXTURE_GLOW_BLOOM
	// (what the pack's map alone says: see the mark below)
	float paintedGlow = glows;
#endif
	if ((vFlags & FLAG_EMITS) != 0u) {
		float bright = max(color.r, max(color.g, color.b));
		glows = max(glows, 0.55 * smoothstep(0.55, 0.9, bright));
	}
#ifdef TEXTURE_LIGHTS
	// Glowing Textures Give Light: what the texture's glowing parts lend this point of it, by the texture's own relief (a
	// vein of lava painted low into a rock lights the walls of its crack), worked out when the atlases were built. It is
	// light to be scattered by the surface's own colour, and of a colour of its own; the G-buffer has one number for light
	// given off, which the lighting draws in the surface's colour. So the brightest part of the lent light goes into that
	// number, and its colour into the surface's: the surface's colour is turned towards the lent light's by as much as that
	// light outweighs what else is on the surface, reckoned roughly and on the generous side from the game's light levels
	// and the sun. In the dark the point shows its colour by the lent light exactly; in daylight it is all but as it was.
	// With the setting off nothing is read and nothing changes: the frame's block says whether it is on, in uRayShares.w
	// (TerrainRenderer.writeUniforms), which nothing else reads.
	if (uRayShares.w > 0.5 && engineLit && (vFlags & FLAG_FLUID) == 0u) {
		vec3 kept = (noMips ? textureLod(uLentAtlas, uv, 0.0) : textureGrad(uLentAtlas, uv, uvAcross, uvDown)).rgb;
		vec3 lent = kept * kept * 3.0;
		float most = max(lent.r, max(lent.g, lent.b));
		if (most > 0.0) {
			vec2 levels = vLight * (255.0 / 240.0);
			// (and what the point gives off itself, which is drawn in its own colour too: a glowing pixel keeps its colour)
			float other = 1.5 * levels.x * levels.x + levels.y * levels.y * (0.1 + max(uSunColor.r, max(uSunColor.g, uSunColor.b))) + glows * 3.0;
			oAlbedo.rgb *= pow((other + lent) / (other + most), vec3(1.0 / 2.2));
			glows = max(glows, min(glows + most / 3.0, 0.9));
		}
	}
#endif
	// (a face its model says gives off light glows all over: nothing about it is guessed)
	// (and a fluid that gives light, lava, is nothing but its own light: the most there is, which the lighting takes to
	// mean that nothing else lights it)
	if ((vFlags & FLAG_EMITS_WHOLE) != 0u)
		glows = (vFlags & FLAG_FLUID) != 0u ? 1.0 : max(glows, 0.55);
	// The obsidian that holds a Nether portal, with the look on: cracked and marked by what it holds (lib/rift.glsl).
	if ((vFlags & FLAG_RIFT) != 0u && uLook.x > 0.0) {
		vec4 torn = riftFrame(vPosition, vNormal);
		float shows = torn.a * uLook.x;
		oAlbedo.rgb = mix(oAlbedo.rgb, clamp(sqrt(torn.rgb * 0.5), 0.0, 1.0), shows);
		glows = max(glows, 0.6 * shows);
		// (marked, a quarter in the normal's spare number, so that what is seen beside it can be made to waver:
		// terrain/resolve.frag)
		oNormal.z = 0.25;
	}
	// The End portal's frame, round an open portal, with the look on (lib/endvoid.glsl).
	if (vMaterial == 33u && (vFlags & FLAG_FLUID) == 0u && uLook.x > 0.0) {
		vec4 old = endFrame(vPosition, vNormal);
		float shows = old.a * uLook.x;
		oAlbedo.rgb = mix(oAlbedo.rgb, old.rgb, shows);
		glows = max(glows, 0.6 * shows);
	}
#ifdef TEXTURE_GLOW_BLOOM
	// A point that glows because the pack's map says so, and for no other reason (not a lamp's bulb or flame, a face its
	// model says gives light, lava, a portal: each of those makes it glow more than the map does), is marked: three
	// quarters in the albedo's alpha, which is otherwise 1 and is only ever asked whether it is more than nought or a half.
	// Bloom spreads half as much of such a point's light (bloom/bright.frag; the owner, 2026-12-08, of glowing ores: "I
	// would lower the bloom on emissive textures"). What the point itself shows is as it was.
	if (paintedGlow > 0.0 && glows < 0.988 && glows < paintedGlow + 0.12)
		oAlbedo.a = 0.75;
#endif
	oLight = vec4(vLight, glows, sunReaches);
	oDepth = vec2(gl_FragCoord.z, 1.0 / gl_FragCoord.w);
}
