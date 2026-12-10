#version 460 core
// Far terrain as the sun sees it, drawn into the far shadow map: depth only (far/render/FarTerrainRenderer.updateShadow).

#include "lib/terrain_frame.glsl"
#include "far/quad.glsl"

void main() {
	vec2 corner, within;
#ifdef GL41
	vec3 position = farVertex(texelFetch(farQuads41, gl_VertexID >> 2), farPatch41(gl_BaseInstance), 0.0, corner, within);
#else
	vec3 position = farVertex(farQuads[gl_VertexID >> 2], farPatches[gl_BaseInstance], 0.0, corner, within);
#endif
	gl_Position = uShadowFarBuilding * vec4(position, 1.0);
}
