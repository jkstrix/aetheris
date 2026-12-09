#version 460 core
// The blended parts of moving structures (glass, water on board) drawn straight into the frame, as terrain/forward.vert
// draws the terrain's; terrain/forward.frag is used unchanged, and every output it reads must be given here as there.
// Water on a structure lies still: the swell is worked out from where water stands in the world, and a ship's water is
// not where the world's is.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"
#include "lib/structure_draw.glsl"

layout(binding = 1) uniform sampler2D uLightmap;

out vec2 vUv;
out vec4 vColor;
out vec3 vVanillaShade;
out float vOcclusion;
out vec2 vLight;
out vec3 vPosition;
flat out vec3 vNormal;
flat out vec3 vTangent;
flat out float vHandedness;
flat out uint vFlags;
flat out uint vMaterial;
// the part of the atlas the quad shows, for the fragment shaders to read inside it (lib/within_texture.glsl)
flat out vec4 vUvBounds;
flat out uint vAtlasFill;
out float vStill;
out float vOpen;

void main() {
	vPosition = structurePosition();
	vStill = 0.0;
	vOpen = 0.0;
	gl_Position = uViewProjection * vec4(vPosition, 1.0);
	vec3 normal = unpackNormal(terrainNormal());
	vTangent = structureDirection(terrainTangent(normal));
	vNormal = structureDirection(normal);
	vHandedness = (aFlags & FLAG_MIRRORED) != 0u ? -1.0 : 1.0;
	vColor = aColor;
	vOcclusion = aOcclusion;
	vec2 light = structureLight();
	// (at corners 1 and 3 with the normals of corners 2 and 0, the same for any quad whose corners share a normal:
	// lib/terrain_vertex.glsl, terrainNormal)
	vVanillaShade = aOcclusion * faceShade(vNormal, (aFlags & FLAG_UNSHADED) != 0u) * lightmapColor(uLightmap, light).rgb;
	vLight = light / 255.0;
	vUv = aUv;
	vUvBounds = terrainUvBounds();
	vAtlasFill = terrainAtlasFill();
	vFlags = aFlags;
	vMaterial = aMaterial;
}
