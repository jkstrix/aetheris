// A quad of far terrain, as far/render/FarMesher writes it and as both of far terrain's passes read it: sixteen bytes,
// fetched by the vertex's number, four vertices to a quad. Needs lib/terrain_frame.glsl first.
//
// Nothing is stored per vertex. A patch of far terrain is tens of thousands of quads, and at four full vertices each
// the meshes were four times the size to build, to send and to keep.

// A draw call is given up to four of the buffers far terrain keeps its quads in (far/render/FarTerrainRenderer.GROUP),
// so that the patches can be drawn nearest first in a call or two whichever buffer each patch's quads are in; each patch
// says which of the four holds its own (FarPatch.cells.w).
layout(std430, binding = 3) readonly buffer FarQuads {
	uvec4 farQuads[];
};
layout(std430, binding = 6) readonly buffer FarQuads1 {
	uvec4 farQuads1[];
};
layout(std430, binding = 7) readonly buffer FarQuads2 {
	uvec4 farQuads2[];
};
layout(std430, binding = 8) readonly buffer FarQuads3 {
	uvec4 farQuads3[];
};

// One of these for each patch drawn; a draw's base instance says which.
struct FarPatch {
	// xyz: the block the patch's quads are measured from, relative to the block the camera is in, w: the patch's level
	// of detail (a column is two to that power blocks wide)
	ivec4 origin;
	// x: nearer the camera than this many blocks a finer patch takes over where it has ground (and through a band beyond
	// it the two dissolve into one another), y: farther than this a coarser patch takes over likewise, z: how far this
	// patch has faded in since it arrived, 0 to 1
	vec4 fade;
	// xy: which eighths of the patch, 8 by 8, a finer patch has ground for (bit z * 8 + x, x in the low word first),
	// z: how far each of the four finer patches has faded in, eight bits each, w: which of the draw's buffers of quads
	// holds the patch's quads, 0 to 3
	uvec4 cells;
	// x: switches for finding on the card where far terrain's time goes (FarTerrainRenderer.SHADER_*; 0 unless asked for),
	// y: the lowest block curtains reach this frame (with the switch for short curtains, the world's floor)
	ivec4 more;
};
layout(std430, binding = 4) readonly buffer FarPatches {
	FarPatch farPatches[];
};

// The quad of this number in the patch's buffer.
uvec4 farQuad(FarPatch drawn, int index) {
	uint holder = drawn.cells.w;
	if (holder == 0u)
		return farQuads[index];
	if (holder == 1u)
		return farQuads1[index];
	if (holder == 2u)
		return farQuads2[index];
	return farQuads3[index];
}

const uint FAR_UP = 0u, FAR_DOWN = 1u, FAR_EAST = 2u, FAR_WEST = 3u, FAR_SOUTH = 4u, FAR_NORTH = 5u;
const vec3 FAR_NORMALS[6] = vec3[6](vec3(0.0, 1.0, 0.0), vec3(0.0, -1.0, 0.0), vec3(1.0, 0.0, 0.0), vec3(-1.0, 0.0, 0.0), vec3(0.0, 0.0, 1.0),
	vec3(0.0, 0.0, -1.0));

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
	vec3 position = vec3(drawn.origin.xyz + ivec3(place.x << drawn.origin.w, place.y, place.z << drawn.origin.w)) - uCameraFraction.xyz;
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
		position += vec3(sign(place * 2 - corner0 - far_)) * grow * (uViewProjection * vec4(position, 1.0)).w;
	}
	return position;
}
