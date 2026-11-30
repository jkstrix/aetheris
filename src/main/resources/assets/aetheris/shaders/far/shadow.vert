#version 460 core
// Far terrain as the sun sees it, drawn into the far shadow map: depth only (far/render/FarTerrainRenderer.updateShadow).

#include "lib/terrain_frame.glsl"
#include "far/quad.glsl"

void main() {
	vec2 corner, within;
	FarPatch drawn = farPatches[gl_BaseInstance];
	vec3 position = farVertex(farQuad(drawn, gl_VertexID >> 2), drawn, 0.0, corner, within);
	gl_Position = uShadowFarBuilding * vec4(position, 1.0);
}
