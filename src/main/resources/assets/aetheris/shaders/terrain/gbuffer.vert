#version 460 core
// Solid and cutout terrain written into the G-buffer: what each surface is, with no lighting applied.
// terrain/resolve.frag turns the G-buffer into the picture.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"

out vec2 vUv;
out vec4 vColor;
out float vOcclusion;
out vec2 vLight;
// the surface's own frame, the same at every corner of a quad: its normal, the direction its texture runs across,
// and whether its texture runs down the surface the usual way round (1) or mirrored (-1)
flat out vec3 vNormal;
flat out vec3 vTangent;
flat out float vHandedness;
flat out uint vFlags;
flat out uint vMaterial;
// the part of the atlas the quad shows: its least u and v, then its greatest
flat out vec4 vUvBounds;
// whether that part is only the normal atlas's fill (bit 0) and the specular atlas's (bit 1) (lib/terrain_vertex.glsl)
flat out uint vAtlasFill;
// where the surface is, relative to the camera
out vec3 vPosition;

void main() {
	vPosition = terrainPosition();
	gl_Position = uViewProjection * vec4(vPosition, 1.0);
	vUvBounds = terrainUvBounds();
	vAtlasFill = terrainAtlasFill();
	vUv = aUv;
	vColor = aColor;
	vOcclusion = aOcclusion;
	vNormal = unpackNormal(terrainNormal());
	vTangent = terrainTangent(vNormal);
	vHandedness = (aFlags & FLAG_MIRRORED) != 0u ? -1.0 : 1.0;
	// light is 0 to 240; the G-buffer stores it as that over 255
	vLight = vec2(aLight) / 255.0;
	vFlags = aFlags;
	vMaterial = aMaterial;
}
