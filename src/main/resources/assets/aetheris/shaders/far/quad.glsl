// A quad of far terrain, as far/render/FarMesher writes it and as both of far terrain's passes read it: sixteen bytes,
// fetched by the vertex's number, four vertices to a quad. Needs lib/terrain_frame.glsl first.
//
// Nothing is stored per vertex. A patch of far terrain is tens of thousands of quads, and at four full vertices each
// the meshes were four times the size to build, to send and to keep.

#ifdef GL41
// (OpenGL 4.1 has no storage buffers: the quads are read as a buffer texture, a quad a texel: farQuad41)
layout(binding = 51) uniform usamplerBuffer farQuads41;
#else
layout(std430, binding = 3) readonly buffer FarQuads {
	uvec4 farQuads[];
};
#endif

// One of these for each patch drawn; a draw's base instance says which.
struct FarPatch {
	// xyz: the block the patch's quads are measured from, relative to the block the camera is in, w: the patch's level
	// of detail (a column is two to that power blocks wide) in its low eight bits (the rest 0)
	ivec4 origin;
	// x: nearer the camera than this many blocks a finer patch takes over where it has ground (and through a band beyond
	// it the two dissolve into one another), y: farther than this a coarser patch takes over likewise, z: how far this
	// patch has faded in since it arrived, 0 to 1, w: the lowest block curtains reach (the bottom of all far terrain can
	// hold; not read by the shaders)
	vec4 fade;
	// xy: which eighths of the patch, 8 by 8, a finer patch has ground for (bit z * 8 + x, x in the low word first),
	// z: how far each of the four finer patches has faded in, eight bits each
	uvec4 cells;
};
#ifdef GL41
// (and the patches likewise, three texels a patch, read as whole numbers: the fading numbers' bits are a float's)
layout(binding = 52) uniform isamplerBuffer farPatches41;
FarPatch farPatch41(int which) {
	return FarPatch(texelFetch(farPatches41, which * 3), intBitsToFloat(texelFetch(farPatches41, which * 3 + 1)), uvec4(texelFetch(farPatches41, which * 3 + 2)));
}
#else
layout(std430, binding = 4) readonly buffer FarPatches {
	FarPatch farPatches[];
};
#endif

const uint FAR_UP = 0u, FAR_DOWN = 1u, FAR_EAST = 2u, FAR_WEST = 3u, FAR_SOUTH = 4u, FAR_NORTH = 5u;
const vec3 FAR_NORMALS[6] = vec3[6](vec3(0.0, 1.0, 0.0), vec3(0.0, -1.0, 0.0), vec3(1.0, 0.0, 0.0), vec3(-1.0, 0.0, 0.0), vec3(0.0, 0.0, 1.0),
	vec3(0.0, 0.0, -1.0));

// (a fragment shader that reads the quads and patches, far/terrain.frag, has no vertex's number: it defines
// FAR_FRAGMENT before this)
#ifndef FAR_FRAGMENT
// Where this vertex is, relative to the camera, and where it is on its quad (0 or 1 each way).
//   within  where it is within its patch, in columns
//   grow    how far each edge of the quad is moved outwards, as a share of the vertex's distance in front of the camera
//           (0 for not at all)
vec3 farVertex(uvec4 quad, FarPatch drawn, float grow, out vec2 corner, out vec2 within) {
	int which = gl_VertexID & 3;
	// the corners go round: (0, 0), (0, 1), (1, 1), (1, 0)
	ivec2 at = ivec2(which >> 1, (which + 1) >> 1 & 1);
	corner = vec2(at);
	uint face = quad.x >> 25 & 7u;
	ivec3 place = ivec3(quad.x & 63u, int(quad.x >> 12 & 8191u) - 4096, quad.x >> 6 & 63u);
	ivec3 corner0 = place;
	int along = int(quad.y & 63u) + 1, across = int(quad.y >> 6 & 8191u);
	if (face == FAR_UP)
		place.xz += ivec2(at.x * along, at.y * across);
	else if (face == FAR_DOWN)
		place.xz += ivec2(at.y * along, at.x * across);
	else if (face == FAR_EAST)
		place += ivec3(1, at.y * across, at.x * along);
	else if (face == FAR_WEST)
		place += ivec3(0, at.y * across, along - at.x * along);
	else if (face == FAR_SOUTH)
		place += ivec3(along - at.x * along, at.y * across, 1);
	else
		place += ivec3(at.x * along, at.y * across, 0);
	within = vec2(place.xz);
	// whole blocks are taken from whole blocks before anything becomes a float, so nothing is lost far from the origin
	int level = drawn.origin.w & 255;
	vec3 position = vec3(drawn.origin.xyz + ivec3(place.x << level, place.y, place.z << level)) - uCameraFraction.xyz;
	if (grow > 0.0) {
		// Merged quads meet at places where one long edge runs past the corners of several short ones, and there the
		// rasteriser can leave a pixel to neither: a speck of sky in the middle of a hillside. Every quad is therefore
		// drawn a fraction of a pixel larger all round, in its own plane, so that neighbours overlap by a hair.
		// (Outwards is away from the quad's middle: twice the corner's place less the two ends of its diagonal.)
		ivec3 far_ = corner0;
		if (face == FAR_UP || face == FAR_DOWN)
			far_.xz += ivec2(along, across);
		else if (face == FAR_EAST)
			far_ += ivec3(1, across, along);
		else if (face == FAR_WEST)
			far_ += ivec3(0, across, along);
		else if (face == FAR_SOUTH)
			far_ += ivec3(along, across, 1);
		else
			far_ += ivec3(along, across, 0);
		if (face == FAR_EAST)
			corner0.x += 1;
		if (face == FAR_SOUTH)
			corner0.z += 1;
		// (the distance in front of the camera is the matrix's fourth row alone, not the whole product: review FAR17)
		vec4 ahead = vec4(uViewProjection[0][3], uViewProjection[1][3], uViewProjection[2][3], uViewProjection[3][3]);
		position += vec3(sign(place * 2 - corner0 - far_)) * grow * dot(ahead, vec4(position, 1.0));
	}
	return position;
}
#endif
