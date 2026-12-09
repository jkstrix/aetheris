#version 460 core
// The solid and cut-out parts of moving structures written into the G-buffer, as terrain/gbuffer.vert writes the
// terrain's; terrain/gbuffer.frag is used unchanged, and must be given what that one gives it. The difference is where a
// vertex is: placed by its part's own matrix (lib/structure_draw.glsl), with its normal and tangent turned with it.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"
#include "lib/structure_draw.glsl"

out vec2 vUv;
out vec4 vColor;
out float vOcclusion;
out vec2 vLight;
flat out vec3 vNormal;
flat out vec3 vTangent;
flat out float vHandedness;
flat out uint vFlags;
flat out uint vMaterial;
flat out vec4 vUvBounds;
flat out uint vAtlasFill;
out vec3 vPosition;

void main() {
	vPosition = structurePosition();
	gl_Position = uViewProjection * vec4(vPosition, 1.0);
	vUvBounds = terrainUvBounds();
	vAtlasFill = terrainAtlasFill();
	vUv = aUv;
	vColor = aColor;
	vOcclusion = aOcclusion;
	vec3 normal = unpackNormal(terrainNormal());
	// (the tangent is worked out in the part's own frame, where the mesher made it, and turned with the normal)
	vTangent = structureDirection(terrainTangent(normal));
	vNormal = structureDirection(normal);
	// a turn keeps the way round a texture runs: the structures there are are turned and moved, never mirrored
	vHandedness = (aFlags & FLAG_MIRRORED) != 0u ? -1.0 : 1.0;
	vLight = structureLight() / 255.0;
	vFlags = aFlags;
	vMaterial = aMaterial;
}
