#version 460 core
// Far terrain as the sun sees it, drawn into the far shadow map: depth only (far/render/FarTerrainRenderer.updateShadow).

#include "lib/terrain_frame.glsl"
#include "far/quad.glsl"

void main() {
	vec2 corner, within;
	vec3 position = farVertex(farQuads[gl_VertexID >> 2], farPatches[gl_BaseInstance], 0.0, corner, within);
	gl_Position = uShadowFarBuilding * vec4(position, 1.0);
}
