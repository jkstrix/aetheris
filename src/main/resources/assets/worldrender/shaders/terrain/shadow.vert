#version 460 core
// Solid and cutout terrain as the sun sees it, drawn into the shadow map: depth only.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"

out vec2 vUv;
flat out uint vFlags;

void main() {
	// which shadow map is being drawn rides in the culling pass's number
	// (2 and 3 are the sun's two maps; 4 is a picture of a light source's shadows)
	gl_Position = (uCull.w >= 4 ? uLightFace : uShadowViewProjection[uCull.w - 2]) * vec4(terrainPosition(), 1.0);
	vUv = aUv;
	vFlags = aFlags;
}
