#version 460 core
// The solid and cut-out parts of moving structures as a light sees them, drawn into the sun's shadow maps and the light
// sources' shadow pictures: terrain/shadow.vert with each vertex placed by its part's own matrix. terrain/shadow.frag is
// used unchanged.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"
#include "lib/structure_draw.glsl"

out vec2 vUv;
flat out uint vFlags;
// the part of the atlas the quad shows, for terrain/shadow.frag to read inside it (lib/within_texture.glsl)
flat out vec4 vUvBounds;

void main() {
	// which picture is being drawn rides in the culling pass's number, as for the terrain
	// (2 and 3 are the sun's two maps; 4 is a picture of a light source's shadows)
	gl_Position = (uCull.w >= 4 ? uLightFace : uShadowViewProjection[uCull.w - 2]) * vec4(structurePosition(), 1.0);
	vUv = aUv;
	vUvBounds = terrainUvBounds();
	vFlags = aFlags;
}
