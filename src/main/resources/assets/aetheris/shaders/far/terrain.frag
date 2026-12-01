#version 460 core
// See far/terrain.vert. Writes the layers terrain/gbuffer.frag writes, for terrain/resolve.frag to light.
//
// Built twice. As it stands, for patches some of whose fragments are left out (in the game's chunks, along curtains, in
// the bands where one level of detail dissolves into the next, at far terrain's end). With FAR_WHOLE, for the patches
// none of whose fragments can be (far/render/FarTerrainRenderer.mayDiscard): nothing is left out, and the depth test is
// made before the shader runs, so that what nearer ground hides is never shaded. A shader that may leave fragments out
// cannot have its depth written until it has run, and the graphics driver may then test depth only afterwards too. Every
// fragment either one keeps is written exactly as the other would write it.

#ifdef FAR_WHOLE
layout(early_fragment_tests) in;
#endif

#include "lib/terrain_frame.glsl"
#define FAR_FRAGMENT
#include "far/quad.glsl"

// Which chunks the game's own terrain is drawn for, a bit a chunk, 128 chunks by 128, each chunk at its own
// coordinates' lowest seven bits (far/render/FarTerrainRenderer).
layout(std430, binding = 5) readonly buffer FarCover {
	uint farCover[512];
};

in vec3 vPosition;
in vec2 vCorner;
in vec2 vWithin;
#ifdef FAR_LEAN
flat in uvec4 vQuad;
flat in uint vPatch;
// What far/terrain.vert hands over as it stands, worked out here from the quad's words and the patch's numbers with the
// very same sums (see takeApart).
vec3 vNormal, vColour, vBed;
uvec4 vKind;
vec4 vLight, vFade;
uvec4 vCells;

// far/terrain.vert's taking apart of the quad and the patch, done here (FAR_LEAN).
void takeApart() {
	FarPatch drawn = farPatches[vPatch];
	uvec4 quad = vQuad;
	uint face = quad.x >> 25 & 7u;
	vNormal = FAR_NORMALS[min(face, 5u)];
	vColour = vec3(quad.z >> 16 & 255u, quad.z >> 8 & 255u, quad.z & 255u) / 255.0;
	uint bed = quad.w >> 12 & 65535u;
	vBed = vec3(bed >> 11 & 31u, bed >> 5 & 63u, bed & 31u) / vec3(31.0, 63.0, 31.0);
	vKind = uvec4(quad.z >> 24 | (quad.y >> 27 & 7u) << 8, quad.y >> 19 & 255u, face, uint(drawn.origin.w));
	float across = float(quad.y >> 6 & 8191u);
	vLight = vec4(float(quad.w & 15u) / 15.0, float(quad.w >> 4 & 15u) / 15.0, float(quad.w >> 8 & 15u) / 15.0,
		face >= FAR_EAST ? across : across * float(1 << (drawn.origin.w & 255)));
	vFade = drawn.fade;
	vCells = drawn.cells;
}
#else
flat in vec3 vNormal;
flat in vec3 vColour;
flat in vec3 vBed;
flat in uvec4 vKind;
flat in vec4 vLight;
flat in vec4 vFade;
flat in uvec4 vCells;
#endif

layout(location = 0) out vec4 oAlbedo;
layout(location = 1) out vec4 oNormal;
layout(location = 2) out vec4 oMaterial;
layout(location = 3) out vec4 oLight;
layout(location = 4) out float oDepth;

// FarTile.MATERIAL_*
const uint WATER = 1u, FOLIAGE = 2u, SNOW = 4u;

// Whether the game's own terrain is drawn for the chunk a place is in (a place relative to the block the camera is in).
bool covered(vec2 place) {
	ivec2 chunk = (ivec2(floor(place)) + uCameraBlock.xz) >> 4 & 127;
	int bit = chunk.y * 128 + chunk.x;
	return (farCover[bit >> 5] >> (bit & 31) & 1u) != 0u;
}

float grainHash(vec3 cell) {
	cell = mod(cell, 1024.0);
	cell = fract(cell * vec3(0.1031, 0.1030, 0.0973));
	cell += dot(cell, cell.yzx + 33.33);
	return fract((cell.x + cell.y) * cell.z);
}

// One of the two-bit numbers of the quad's corners, blended across the quad: 0 to 1.
float acrossCorners(uint corners) {
	vec4 each = vec4(corners & 3u, corners >> 2 & 3u, corners >> 4 & 3u, corners >> 6 & 3u) / 3.0;
	return mix(mix(each.x, each.w, vCorner.x), mix(each.y, each.z, vCorner.x), vCorner.y);
}

void main() {
	// (for measuring, far/render/FarTerrainRenderer.SHADER_PLAIN: one plain colour at once, nothing else worked out)
#ifdef FAR_LEAN
	takeApart();
#endif
	if ((vKind.w >> 8 & 8u) != 0u) {
		oAlbedo = vec4(0.5, 0.5, 0.5, 1.0);
		oNormal = vec4(0.5, 1.0, 0.0, 0.0);
		oMaterial = vec4(0.9, 0.04, 1.0, 0.0);
		oLight = vec4(0.0, 0.94, 0.0, 1.0);
		oDepth = gl_FragCoord.z;
		return;
	}
	float away = length(vPosition.xz);
	uint level = vKind.w & 255u;
	float scale = float(1u << level);
	// a point just inside the box this face belongs to: which block, which column, which chunk it is, with no doubt at
	// the face's own edges
	vec3 inside = vPosition + uCameraFraction.xyz - vNormal * 0.03;

	// (a patch drawn with FAR_WHOLE has no curtains drawn)
	bool curtain = (vKind.x & 0x400u) != 0u;
	// Water's cut face is drawn as more of its surface, facing up. The game's water goes on from where far water
	// stops, and rises and falls a little with its swell, so slivers of the cut show along the join: shaded as a
	// side they were a dark line across a lake, and left out they were specks of the lake's bed.
	bool waterCut = curtain && (vKind.x & WATER) != 0u;
#ifndef FAR_WHOLE
	// Where the game's own terrain is drawn, far terrain is not. Chunk by chunk, not by distance: a chunk the game has
	// not yet built is still far terrain's to show, so nothing is missing while chunks load, and the two never lie over
	// one another to fight.
	if (away < uFar.x) {
		if (covered(inside.xz))
			discard;
		// A curtain is the cut face of the ground along a chunk's edge. It is shown only where the ground is cut there:
		// where the chunk it faces is the game's to draw and its own is not.
		if (curtain && !covered(inside.xz + vNormal.xz * 0.5))
			discard;
	} else if (curtain) {
		discard;
	}

	// Levels of detail change through a band of distance in which the finer one thins out as a scatter of pixels and the
	// coarser one shows in exactly the pixels the finer has left: one number a pixel, the same for both, decides which
	// of them has it. Each level is whole under the other throughout the band, so there is no edge between them to
	// crack, and nothing changes at once.
	float pixelNumber = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
	float mine = vFade.z * (1.0 - smoothstep(vFade.y, vFade.y * (1.0 + uFar.w), away));
	if (pixelNumber >= mine)
		discard;
	if (vFade.x > 0.0) {
		ivec2 cell = clamp(ivec2(floor((vWithin - vNormal.xz * 0.03) / 8.0)), ivec2(0), ivec2(7));
		int bit = cell.y * 8 + cell.x;
		if (((bit < 32 ? vCells.x >> bit : vCells.y >> (bit - 32)) & 1u) != 0u) {
			int quarter = (cell.x >> 2) | (cell.y >> 2) << 1;
			float arrived = float(vCells.z >> (quarter * 8) & 255u) / 255.0;
			float theirs = arrived * (1.0 - smoothstep(vFade.x, vFade.x * (1.0 + uFar.w), away));
			// (both are drawn in a few pixels in the middle of the band: the two levels' surfaces are not at quite the same
			// distance there, and a pixel neither drew would be a hole)
			if (pixelNumber < theirs - 0.8 * theirs * (1.0 - theirs))
				discard;
		}
	}
	// and at the very end of far terrain it thins out into the sky behind it, so there is no edge against the sky
	if (away > uFar.z && pixelNumber > 1.0 - smoothstep(uFar.z, uFar.y, away))
		discard;
#endif

	uint flags = vKind.x;
	bool water = (flags & WATER) != 0u, foliage = (flags & FOLIAGE) != 0u, snow = (flags & SNOW) != 0u;
	bool top = vKind.z == 0u || waterCut, underside = vKind.z == 1u;

	// How open to the light from all round this point is. On a top: darker towards corners where taller columns stand.
	// On a side: darker in the block above the ground it stands on and in the block under an overhang. An underside is
	// in its own shade.
	float open = 1.0;
	if (top && !water) {
		open = mix(0.62, 1.0, acrossCorners(vKind.y));
	} else if (underside) {
		open = 0.5;
	} else if (!top) {
		float height = vCorner.y * vLight.w;
		if ((flags & 0x100u) != 0u)
			open *= 1.0 - 0.45 * exp(-height / (0.7 * scale));
		if ((flags & 0x200u) != 0u)
			open *= 1.0 - 0.35 * exp(-(vLight.w - height) / (0.7 * scale));
	}

	// Blocks have textures, and a field of blocks of one flat colour each reads as melted wax. So each block is given
	// the grain of a texture: sixteen specks across a face, patches four specks wide, a shade of its own, and drifts of
	// shade several blocks wide. Each of those is shown only while it is more than a pixel or two across: finer than
	// that it would shimmer as the camera moves. So near ground has a texture's grain, and the farthest ridge still has
	// the drifts.
	vec3 place = inside + vec3(uCameraBlock.xyz);
	float pixel = max(length(fwidth(vPosition)), 1.0e-4);
	// (and each is worked out only where it shows: most of far terrain is too far off for the finest two)
	float specks = pixel < 0.05 ? (grainHash(floor(place * 16.0)) - 0.5) * (1.0 - smoothstep(0.02, 0.05, pixel)) : 0.0;
	float patches = pixel < 0.2 ? (grainHash(floor(place * 4.0) + 71.0) - 0.5) * (1.0 - smoothstep(0.08, 0.2, pixel)) : 0.0;
	float blockShade = pixel < 0.8 ? (grainHash(floor(place) + 19.0) - 0.5) * (1.0 - smoothstep(0.35, 0.8, pixel)) : 0.0;
	float drifts = pixel < 3.2 ? (grainHash(floor(place / 4.0) + 43.0) - 0.5) * (1.0 - smoothstep(1.4, 3.2, pixel)) : 0.0;
	float wide = grainHash(floor(place / 16.0) + 57.0) - 0.5;
	vec3 colour = vColour;
	float roughness = 0.92, reflects = 10.0 / 255.0;
	// for a water top, how shallow it is: 1 at the shore, 0 in deep water
	float shallows = 0.0;
	if (water) {
		// Far water is the engine's water seen from far off. Near water is looked through: what colours it is the depth
		// of water under the surface, which takes the red out of the light first and leaves blue. Here the surface is all
		// there is, so it is given the colour deep water comes out as: its own tint darkened, red most and blue least.
		// (Drawn in the tint itself, lit like a painted floor, the owner's lake was a pale sheet the colour of the sky.)
		// In the shallows the bed shows through, greener and lighter. It mirrors the sky only at a glancing angle, as
		// water does: smooth enough for that, not so smooth that the whole lake is sky.
		// (Since then its top is lit by terrain/resolve.frag exactly as near water is, from the water's own colour, so
		// that a lake does not change where the game's chunks end; the darkening of depth is done there.)
		float shallow = acrossCorners(vKind.y);
		if (top)
			shallows = waterCut ? 0.0 : shallow;
		else
			colour *= vec3(0.30, 0.48, 0.72);
		roughness = 0.28;
		reflects = 5.0 / 255.0;
	} else if (foliage) {
		// Leaves are not a green box. Every block of them is its own shade, a good deal more than stone's blocks differ,
		// with gaps of deep shade between the leaves near by; a crown is darker low down and inside than on top, where
		// the light falls; and whole trees differ a little from their neighbours.
		float gaps = pixel < 0.05 ? (grainHash(floor(place * 16.0) + 5.0) < 0.3 ? -0.38 : 0.06) * (1.0 - smoothstep(0.02, 0.05, pixel)) : 0.0;
		colour *= 1.0 + gaps + 0.20 * patches + 0.34 * blockShade + 0.22 * drifts + 0.12 * wide;
		colour = mix(colour, colour * vec3(1.10, 1.04, 0.80), clamp(0.5 + blockShade + wide, 0.0, 1.0) * 0.5);
		if (!top && !underside)
			open *= mix(0.70, 1.0, smoothstep(0.0, 2.5 * scale, vCorner.y * vLight.w));
	} else {
		colour *= 1.0 + 0.14 * specks + 0.10 * patches + 0.09 * blockShade + 0.07 * drifts + 0.05 * wide;
		if (snow) {
			roughness = 0.55;
			reflects = 8.0 / 255.0;
		}
	}

	oAlbedo = vec4(colour * mix(1.0, open, 0.35), 1.0);
	// (the third number marks a water top, which terrain/resolve.frag lights as water)
	oNormal = vec4(packNormal(waterCut ? vec3(0.0, 1.0, 0.0) : vNormal) * 0.5 + 0.5, water && top ? 1.0 : 0.0, 0.0);
	oMaterial = vec4(roughness, reflects, open, shallows);
	// How much it glows. The most there is means lava to the lighting (lib/lighting.glsl), which then draws it as near
	// lava is drawn; a far tile says only how much light its block gives and what colour it is, so lava is known here
	// by both: the strongest light, and lava's deep orange. Anything else that gives the strongest light (glowstone, a
	// sea lantern) glows a shade under the most. (A jack o'lantern is near enough lava's orange to be taken for it.)
	float glows = vLight.z;
	bool molten = glows > 0.97 && colour.r > 0.4 && colour.g < colour.r * 0.52 && colour.b < colour.r * 0.3;
	if (!molten)
		glows = min(glows, 0.96);
	oLight = vec4(vLight.y * 240.0 / 255.0, vLight.x * 240.0 / 255.0, glows, 1.0);
	oDepth = gl_FragCoord.z;
}
