#version 460 core
// Far terrain (far/render): the world beyond the game's loaded chunks, as boxes with tops, undersides and sides,
// written into the same G-buffer as near terrain so that the same lighting, shadows, haze and fog fall on it.
//
// Built two ways. As it stands, it hands the fragment shader everything already taken apart: about thirty numbers a
// vertex. With FAR_LEAN (the default; docs/phases/15-far-terrain-culling-and-shader.md) it hands over only what changes
// across the quad (the place, where on the quad and where in the patch) and, unchanged, the quad's own four words and the
// patch's number; far/terrain.frag takes those apart itself, with the very same sums, and reads the patch's numbers from
// the patch's buffer. Far terrain's vertex work was what its time went on, on the card: twelve numbers a vertex where there
// were thirty-two, and the patch's fading numbers no longer read by every vertex.

#include "lib/terrain_frame.glsl"
#include "far/quad.glsl"

out vec3 vPosition;
// where on its quad, 0 to 1 each way
out vec2 vCorner;
// where in its patch, in columns
out vec2 vWithin;
#ifdef FAR_LEAN
// the quad's four words as FarMesher wrote them, and which patch of the draw it is in (farPatches)
flat out uvec4 vQuad;
flat out uint vPatch;
#else
flat out vec3 vNormal;
flat out vec3 vColour;
// for water, its bed's colour
flat out vec3 vBed;
// x: the material's flags and, from bit 8, the side's own (1 its foot is on ground, 2 its head is under an overhang,
// 4 it is a curtain),
// y: the corners' shading, two bits each, z: the face, w: the patch's level (and, from bit 8, the switches)
flat out uvec4 vKind;
// x: sky light, y: block light, z: light given off, each 0 to 1; w: how many blocks the quad is across its second way
flat out vec4 vLight;
flat out vec4 vFade;
flat out uvec4 vCells;
#endif

// FarTerrainRenderer.SHADER_*
const uint SHADER_VERTICES_ONLY = 1u, SHADER_NO_WATER = 2u, SHADER_SHORT_CURTAINS = 4u;

void main() {
	FarPatch drawn = farPatches[gl_BaseInstance];
	uvec4 quad = farQuads[gl_VertexID >> 2];
	// (a fifth of a pixel: uPyramid.y is half the frame's height, and the view is about 1.4 times as high as it is far)
	vPosition = farVertex(quad, drawn, 0.14 / uPyramid.y, vCorner, vWithin);
	uint face = quad.x >> 25 & 7u;
	// The game draws water's surface a ninth of a block below the top of its block. Far water's top is drawn there too:
	// at the block's top it stood proud of the game's water where the two meet, and the step showed as a dark line
	// along the edge of the game's chunks.
	if (face == FAR_UP && (quad.z >> 24 & 1u) != 0u)
		vPosition.y -= 1.0 / 9.0;
	uint switches = uint(drawn.origin.w) >> 8;
	// With the switch for short curtains, a curtain's foot is at the world's floor and not at the bottom of all that far
	// terrain can hold: from above the floor the game's own ground hides everything under it. Where it is on its quad goes
	// with it, so that what is shaded by it is the same.
	if ((switches & SHADER_SHORT_CURTAINS) != 0u && (quad.y >> 29 & 1u) != 0u && vCorner.y == 0.0) {
		int bottom = int(quad.x >> 12 & 8191u) - 4096, foot = int(drawn.fade.w), height = int(quad.y >> 6 & 8191u);
		if (foot > bottom && height > 0) {
			vPosition.y += float(min(foot, bottom + height) - bottom);
			vCorner.y = float(min(foot, bottom + height) - bottom) / float(height);
		}
	}
	gl_Position = uViewProjection * vec4(vPosition, 1.0);
	// (for measuring: every vertex, or every vertex of water, outside the view, after all of its work is done)
	if ((switches & SHADER_VERTICES_ONLY) != 0u || (switches & SHADER_NO_WATER) != 0u && (quad.z >> 24 & 1u) != 0u)
		gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
#ifdef FAR_LEAN
	vQuad = quad;
	vPatch = uint(gl_BaseInstance);
#else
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
#endif
}
