#version 460 core
// Solid and cutout terrain written into the G-buffer: what each surface is, with no lighting applied.
// terrain/resolve.frag turns the G-buffer into the picture.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"

out vec2 vUv;
out vec4 vColor;
out float vOcclusion;
flat out vec2 vNormal;
out vec2 vLight;
flat out uint vFlags;

void main() {
	gl_Position = uViewProjection * vec4(terrainPosition(), 1.0);
	vUv = aUv;
	vColor = aColor;
	vOcclusion = aOcclusion;
	// every corner of a quad has the same normal, so it is passed on as stored
	vNormal = aNormal;
	// light is 0 to 240; the G-buffer stores it as that over 255
	vLight = vec2(aLight) / 255.0;
	vFlags = aFlags;
}
