// One terrain vertex as the vertex shader receives it (TerrainVertex, and the layout in TerrainRenderer), and its quad's
// record. Needs lib/terrain_frame.glsl first.
layout(location = 0) in uvec3 aPosition;
layout(location = 1) in uint aMaterial;
layout(location = 2) in vec2 aUv;
layout(location = 3) in vec4 aColor;
layout(location = 4) in uvec2 aLight;
layout(location = 5) in float aOcclusion;
layout(location = 6) in uint aFlags;

// Each quad's record (TerrainVertex): four words, the normals of its corners 0 and 2, its tangent, and the least and
// greatest atlas coordinates of its four corners. The draw binds those of the mesh buffer it draws from here
// (TerrainVertex.RECORDS_BINDING), as many as that buffer has room for quads. The ranges in it start at whole quads, so
// gl_VertexID (the index plus the draw's base vertex) over four is the quad's number in the buffer.
#ifdef GL41
// OpenGL 4.1 (a Mac's) has no storage buffers: its device binds the same buffer as a buffer texture, a record a texel,
// at unit 48 plus the storage binding (gfx.gl41.Gl41Device). What is read is the same four words.
layout(binding = 52) uniform usamplerBuffer quadRecords41;

uvec4 quadRecord() {
	return texelFetch(quadRecords41, gl_VertexID >> 2);
}
#else
layout(std430, binding = 4) readonly buffer QuadRecords {
	uvec4 quadRecords[];
};

uvec4 quadRecord() {
	return quadRecords[gl_VertexID >> 2];
}
#endif

// The vertex's normal as two numbers from -1 to 1 (unpackNormal makes it a direction). Each output taken from the normal
// is flat, and is taken from corner 2 of a quad's first triangle and corner 0 of its second (OpenGL's last-vertex
// convention, with the quads' indices 0, 1, 2 and 2, 3, 0): corners 1 and 2 are given corner 2's normal, and 3 and 0
// corner 0's, so every flat output is as each corner's own normal would make it. The one smooth use of it, the game's
// shading of blended terrain (vVanillaShade), sees at corners 1 and 3 the normals of corners 2 and 0; for a quad whose
// corners share a normal, as every block's and fluid's do, that is the same. Read as the attribute it once was: two
// signed bytes, x first, each over 127 and no less than -1.
vec2 terrainNormal() {
	int corner = gl_VertexID & 3;
	uint word = quadRecord().x >> (corner == 1 || corner == 2 ? 16 : 0);
	ivec2 bytes = ivec2(int(word << 24) >> 24, int(word << 16) >> 24);
	return max(vec2(bytes) / 127.0, vec2(-1.0));
}

// The angle of the tangent around the normal, 0 to 1 for a whole turn: the byte over 255, as the attribute it once was.
float terrainTangentAngle() {
	return float(quadRecord().y & 0xFFu) / 255.0;
}

// The part of the atlas the quad shows: its least u and v, then its greatest (16 bits each, over 65535).
vec4 terrainUvBounds() {
	uvec4 record = quadRecord();
	return vec4(uvec4(record.z & 0xFFFFu, record.z >> 16, record.w & 0xFFFFu, record.w >> 16)) / 65535.0;
}

// Whether all the quad's texture that can be read is the normal atlas's fill (bit 0) and the specular atlas's (bit 1), at
// every level (material.AtlasFill): marked in its record's second word with the build of the atlases the marks were taken
// against, and given only while that build is the one bound (uSkyColor.w). Water's record carries living water's bits
// there instead, and water is given neither.
uint terrainAtlasFill() {
	uint word = quadRecord().y;
	return (aFlags & FLAG_FLUID) == 0u && (word >> 10) == uint(uSkyColor.w) ? (word >> 8) & 3u : 0u;
}

#ifdef SECTION_TABLE
// Draws issued by the culling shader carry the section's slot in the section table.
#ifdef GL41
// (and so do those the CPU lists for OpenGL 4.1, which reads the table as a buffer texture. Its device draws all of a
// mesh buffer's sections in one call, which gives no draw a base instance of its own: the slot is read instead from the
// slots written beside the mesh buffer when each section was stored, a whole number a quad and four quads a texel, at unit
// 48 plus TerrainVertex.SLOTS_BINDING, by the quad's number as quadRecord reads its record: TerrainStreamer.meshSlots)
#include "lib/section_table41.glsl"
layout(binding = 53) uniform usamplerBuffer quadSlots41;

vec3 drawOrigin() {
	int quad = gl_VertexID >> 2;
	return sectionOrigin41(int(texelFetch(quadSlots41, quad >> 2)[quad & 3]));
}
#else
#include "lib/section_table.glsl"

vec3 drawOrigin() {
	return sectionOrigin(sections[gl_BaseInstance]);
}
#endif
#else
// Draws issued by the CPU carry an index into a list of positions made for that pass.
#ifdef GL41
// (the list of positions as a buffer texture, a position a texel: see quadRecords41)
layout(binding = 49) uniform samplerBuffer draws41;

vec3 drawOrigin() {
	return texelFetch(draws41, gl_BaseInstance).xyz;
}
#else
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
#endif

// The direction along the surface in which the texture runs across, from the angle the quad's record stores
// (TerrainVertex.unpackTangent; the two reference directions are those of TerrainVertex.tangentFrame).
vec3 terrainTangent(vec3 normal) {
	vec3 a = abs(normal.y) > 0.999 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
	vec3 first = normalize(cross(a, normal));
	vec3 second = cross(normal, first);
	// the byte holds 256ths of a turn, and is read as itself over 255
	float angle = terrainTangentAngle() * (255.0 / 256.0) * 6.28318530718;
	return first * cos(angle) + second * sin(angle);
}

// The vertex's position relative to the camera. 16 bits span -2 to 18 blocks within the section.
vec3 terrainPosition() {
	vec3 local = vec3(aPosition) * (20.0 / 65535.0) - 2.0;
	return local + drawOrigin();
}
