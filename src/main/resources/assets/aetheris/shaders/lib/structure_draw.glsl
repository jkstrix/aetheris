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
#ifdef GL41
// (OpenGL 4.1 has no storage buffers: the draws are read as a buffer texture, four numbers a texel, five texels a draw)
layout(binding = 51) uniform samplerBuffer structureDraws41;
mat4 structureModel41() {
	int at = gl_BaseInstance * 5;
	return mat4(texelFetch(structureDraws41, at), texelFetch(structureDraws41, at + 1), texelFetch(structureDraws41, at + 2),
		texelFetch(structureDraws41, at + 3));
}
#else
layout(std430, binding = 3) readonly buffer StructureDraws {
	StructureDraw structureDraws[];
};
#endif

// Where the vertex is within its part, in blocks.
vec3 structureLocal() {
	return vec3(aPosition) * (20.0 / 65535.0) - 2.0;
}

// The vertex's position relative to the camera.
vec3 structurePosition() {
#ifdef GL41
	return (structureModel41() * vec4(structureLocal(), 1.0)).xyz;
#else
	return (structureDraws[gl_BaseInstance].model * vec4(structureLocal(), 1.0)).xyz;
#endif
}

// A direction of the part's own (a normal, a tangent) as it points in the world. The turn may scale, alike on every
// axis for the structures there are; the length is put back to one.
vec3 structureDirection(vec3 direction) {
#ifdef GL41
	return normalize(mat3(structureModel41()) * direction);
#else
	return normalize(mat3(structureDraws[gl_BaseInstance].model) * direction);
#endif
}

// The vertex's block and sky light, 0 to 240, with the structure's share of sky light taken.
vec2 structureLight() {
#ifdef GL41
	return vec2(float(aLight.x), float(aLight.y) * texelFetch(structureDraws41, gl_BaseInstance * 5 + 4).x);
#else
	return vec2(float(aLight.x), float(aLight.y) * structureDraws[gl_BaseInstance].extra.x);
#endif
}
