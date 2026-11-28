// One terrain vertex as the vertex shader receives it (TerrainVertex, and the layout in TerrainRenderer).
layout(location = 0) in uvec3 aPosition;
layout(location = 1) in uint aMaterial;
layout(location = 2) in vec2 aUv;
layout(location = 3) in vec4 aColor;
layout(location = 4) in uvec2 aLight;
layout(location = 5) in float aOcclusion;
layout(location = 6) in uint aFlags;
layout(location = 7) in vec2 aNormal;

// One entry per draw: where its section's corner is, relative to the camera.
struct Draw {
	vec4 origin;
};
layout(std430, binding = 1) readonly buffer Draws {
	Draw draws[];
};

// The vertex's position relative to the camera. 16 bits span -2 to 18 blocks within the section.
vec3 terrainPosition() {
	vec3 local = vec3(aPosition) * (20.0 / 65535.0) - 2.0;
	return local + draws[gl_BaseInstance].origin.xyz;
}
