// One terrain vertex as the vertex shader receives it (TerrainVertex, and the layout in TerrainRenderer).
// Needs lib/terrain_frame.glsl first.
layout(location = 0) in uvec3 aPosition;
layout(location = 1) in uint aMaterial;
layout(location = 2) in vec2 aUv;
layout(location = 3) in vec4 aColor;
layout(location = 4) in uvec2 aLight;
layout(location = 5) in float aOcclusion;
layout(location = 6) in uint aFlags;
layout(location = 7) in vec2 aNormal;
// the angle of the tangent around the normal, 0 to 1 for a whole turn
layout(location = 8) in float aTangent;
// the atlas coordinates of the quad's diagonally opposite corner
layout(location = 9) in vec2 aOppositeUv;

#ifdef SECTION_TABLE
// Draws issued by the culling shader carry the section's slot in the section table.
#include "lib/section_table.glsl"

vec3 drawOrigin() {
	return sectionOrigin(sections[gl_BaseInstance]);
}
#else
// Draws issued by the CPU carry an index into a list of positions made for that pass.
struct Draw {
	vec4 origin;
};
layout(std430, binding = 1) readonly buffer Draws {
	Draw draws[];
};

vec3 drawOrigin() {
	return draws[gl_BaseInstance].origin.xyz;
}
#endif

// The direction along the surface in which the texture runs across, from the angle the vertex stores
// (TerrainVertex.unpackTangent; the two reference directions are those of TerrainVertex.tangentFrame).
vec3 terrainTangent(vec3 normal) {
	vec3 a = abs(normal.y) > 0.999 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
	vec3 first = normalize(cross(a, normal));
	vec3 second = cross(normal, first);
	// the byte holds 256ths of a turn, and arrives as itself over 255
	float angle = aTangent * (255.0 / 256.0) * 6.28318530718;
	return first * cos(angle) + second * sin(angle);
}

// The vertex's position relative to the camera. 16 bits span -2 to 18 blocks within the section.
vec3 terrainPosition() {
	vec3 local = vec3(aPosition) * (20.0 / 65535.0) - 2.0;
	return local + drawOrigin();
}
