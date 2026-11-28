#version 460 core
// Solid and cutout terrain as the sun sees it, drawn into the shadow map: depth only.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"

out vec2 vUv;
flat out uint vFlags;

void main() {
	gl_Position = uShadowViewProjection * vec4(terrainPosition(), 1.0);
	vUv = aUv;
	vFlags = aFlags;
}
