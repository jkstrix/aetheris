// The parts of moving structures (terrain.MovingStructures): Sable's sub-levels and Create's contraptions. Each draw is
// one part, a 16-block cube of a structure's own space meshed as a terrain section is, placed in the world by a matrix
// of its own; the draw's base instance says which. Needs lib/terrain_frame.glsl and lib/terrain_vertex.glsl first.
struct StructureDraw {
	// from the part's own blocks (a terrain vertex's position, -2 to 18) to camera-relative world position
	mat4 model;
	// x: how much of its sky light the structure keeps (a Sable sub-level's sky light scale, as Sable's own shaders
	// take it; 1 for all of it)
	vec4 extra;
};
layout(std430, binding = 3) readonly buffer StructureDraws {
	StructureDraw structureDraws[];
};

// Where the vertex is within its part, in blocks.
vec3 structureLocal() {
	return vec3(aPosition) * (20.0 / 65535.0) - 2.0;
}

// The vertex's position relative to the camera.
vec3 structurePosition() {
	return (structureDraws[gl_BaseInstance].model * vec4(structureLocal(), 1.0)).xyz;
}

// A direction of the part's own (a normal, a tangent) as it points in the world. The turn may scale, alike on every
// axis for the structures there are; the length is put back to one.
vec3 structureDirection(vec3 direction) {
	return normalize(mat3(structureDraws[gl_BaseInstance].model) * direction);
}

// The vertex's block and sky light, 0 to 240, with the structure's share of sky light taken.
vec2 structureLight() {
	return vec2(float(aLight.x), float(aLight.y) * structureDraws[gl_BaseInstance].extra.x);
}
