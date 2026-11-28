#version 460 core
// Terrain drawn straight into the game's frame, shaded as the game shades it. Used for blended geometry (water, glass),
// which cannot go through the G-buffer because more than one surface shows in a pixel.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"

layout(binding = 1) uniform sampler2D uLightmap;

out vec2 vUv;
out vec4 vColor;
out float vFogDistance;
flat out uint vFlags;

void main() {
	vec3 position = terrainPosition();
	gl_Position = uViewProjection * vec4(position, 1.0);

	float shade = faceShade(unpackNormal(aNormal), (aFlags & FLAG_UNSHADED) != 0u);
	vColor = vec4(aColor.rgb * aOcclusion * shade, aColor.a) * lightmapColor(uLightmap, vec2(aLight));
	vUv = aUv;
	vFogDistance = fogDistance(position);
	vFlags = aFlags;
}
