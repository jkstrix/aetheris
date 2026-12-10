#version 460 core
// Far terrain (far/render): the world beyond the game's loaded chunks, as boxes with tops, undersides and sides,
// written into the same G-buffer as near terrain so that the same lighting, shadows, haze and fog fall on it.
//
// It hands the fragment shader only what changes across the quad (the place, where on the quad and where in the patch)
// and, unchanged, the quad's own four words and the patch's number; far/terrain.frag takes those apart itself and reads
// the patch's numbers from the patch's buffer (docs/phases/15-far-terrain-culling-and-shader.md). Far terrain's vertex
// work was what its time went on, on the card: twelve numbers a vertex where there were thirty-two, and the patch's
// fading numbers no longer read by every vertex. (The full hand-over of before, and the switches for measuring, were
// kept beside it to compare until review FAR19.)

#include "lib/terrain_frame.glsl"
#include "far/quad.glsl"

out vec3 vPosition;
// where on its quad, 0 to 1 each way
out vec2 vCorner;
// where in its patch, in columns
out vec2 vWithin;
// the quad's four words as FarMesher wrote them, and which patch of the draw it is in (farPatches)
flat out uvec4 vQuad;
flat out uint vPatch;

void main() {
#ifdef GL41
	FarPatch drawn = farPatch41(gl_BaseInstance);
	uvec4 quad = texelFetch(farQuads41, gl_VertexID >> 2);
#else
	FarPatch drawn = farPatches[gl_BaseInstance];
	uvec4 quad = farQuads[gl_VertexID >> 2];
#endif
	// (a fifth of a pixel: uPyramid.y is half the frame's height, and the view is about 1.4 times as high as it is far)
	vPosition = farVertex(quad, drawn, 0.14 / uPyramid.y, vCorner, vWithin);
	uint face = quad.x >> 25 & 7u;
	// The game draws water's surface a ninth of a block below the top of its block. Far water's top is drawn there too:
	// at the block's top it stood proud of the game's water where the two meet, and the step showed as a dark line
	// along the edge of the game's chunks.
	if (face == FAR_UP && (quad.z >> 24 & 1u) != 0u)
		vPosition.y -= 1.0 / 9.0;
	gl_Position = uViewProjection * vec4(vPosition, 1.0);
	vQuad = quad;
	vPatch = uint(gl_BaseInstance);
}
