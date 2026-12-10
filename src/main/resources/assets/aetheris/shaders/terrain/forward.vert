#version 460 core
// Terrain drawn straight into the game's frame. Used for blended geometry (water, glass), which cannot go through the
// G-buffer because more than one surface shows in a pixel. See forward.frag for the two ways it is lit.

#include "lib/terrain_frame.glsl"
#include "lib/terrain_vertex.glsl"
#include "lib/water.glsl"
#ifdef LIVING_WATER
#include "lib/living_water.glsl"
#endif

layout(binding = 1) uniform sampler2D uLightmap;

out vec2 vUv;
// the vertex's own colour (a biome's tint, a stain), and what the game's shading multiplies it by
out vec4 vColor;
out vec3 vVanillaShade;
out float vOcclusion;
out vec2 vLight;
// where the surface is, relative to the camera
out vec3 vPosition;
flat out vec3 vNormal;
flat out vec3 vTangent;
flat out float vHandedness;
flat out uint vFlags;
flat out uint vMaterial;
// the part of the atlas the quad shows, for the fragment shaders to read inside it (lib/within_texture.glsl)
flat out vec4 vUvBounds;
// whether that part is only the normal atlas's fill (bit 0) and the specular atlas's (bit 1) (lib/terrain_vertex.glsl)
flat out uint vAtlasFill;
// 1 at a vertex of still water's surface, 0 elsewhere: a face is still water's top when it is 1 all over
out float vStill;
// how open the water is at a vertex of still water's surface, 0 at the shore to 1 well out
out float vOpen;
#ifdef LIVING_WATER
// Living water (lib/living_water.glsl): the way the water flows at the vertex and how fast, east and south; how stirred it
// is there, 0 to 1; and the face's switches, as its record carries them (0 where the mesher wrote none: water as it was)
out vec2 vFlow;
out float vEnergy;
flat out uint vLiving;
// how close a fall's landing is, 0 to 1, and how much foam there is, 0 to 1 (lib/living_water.glsl)
out float vImpact;
out float vFoam;
#endif

void main() {
	vPosition = terrainPosition();
	vStill = 0.0;
	vOpen = 0.0;
	// Still water's surface rises and falls with the swell. A vertex is moved when it is at the height still water's
	// surface lies at (8/9 of the way up its block): the top face's vertices and the upper ones of its sides alike, so the
	// faces stay joined. Flowing and falling water is left alone. (Moving every vertex in the upper half of its block,
	// tried first, moved the block-top vertices of falling water too: waves across the middle of a waterfall.) At the
	// shore the swell rises less than the gap between still water and the top of its block, so it never comes up through it.
	if ((aFlags & FLAG_FLUID) != 0u && uDebug.y > 0.5 && uTime.y > 0.0
		&& abs(fract(float(uCameraBlock.y & 1023) + uCameraFraction.y + vPosition.y) - 0.8889) < 0.02) {
		vec2 slope;
		// how far the vertex is from the shore came with it from the mesher (ShoreDistance), in eighths of 255 a block
#ifdef LIVING_WATER
		// (its low byte: the high one carries the flow, where living water is on)
		vOpen = clamp((float(aMaterial & 0xFFu) / 255.0 * 8.0 - 1.0) / 6.0, 0.0, 1.0);
		if ((aMaterial & 0xFFu) != 1u)
			vPosition.y += waterSwell(waterPlace(vPosition), uTime.x, slope) * waterSwellSize(vOpen) * uTime.y;
#else
		vOpen = clamp((float(aMaterial) / 255.0 * 8.0 - 1.0) / 6.0, 0.0, 1.0);
		// (1 marks water with something lying on it, ice or a lily pad: it does not rise and fall at all, or its
		// waves hung down below the ice as a sheet of their own)
		if (aMaterial != 1u)
			vPosition.y += waterSwell(waterPlace(vPosition), uTime.x, slope) * waterSwellSize(vOpen) * uTime.y;
#endif
		vStill = 1.0;
	}
	gl_Position = uViewProjection * vec4(vPosition, 1.0);

	vNormal = unpackNormal(terrainNormal());
	vTangent = terrainTangent(vNormal);
	vHandedness = (aFlags & FLAG_MIRRORED) != 0u ? -1.0 : 1.0;
	vColor = aColor;
	vOcclusion = aOcclusion;
	// (at corners 1 and 3 with the normals of corners 2 and 0, the same for any quad whose corners share a normal:
	// lib/terrain_vertex.glsl, terrainNormal)
	vVanillaShade = aOcclusion * faceShade(vNormal, (aFlags & FLAG_UNSHADED) != 0u) * lightmapColor(uLightmap, vec2(aLight)).rgb;
	// light is 0 to 240; the lighting takes it as that over 255
	vLight = vec2(aLight) / 255.0;
	vUv = aUv;
	vUvBounds = terrainUvBounds();
	vAtlasFill = terrainAtlasFill();
	vFlags = aFlags;
	vMaterial = aMaterial;
#ifdef LIVING_WATER
	vFlow = vec2(0.0);
	vEnergy = 0.0;
	vLiving = 0u;
	vImpact = 0.0;
	vFoam = 0.0;
	// (water only, and only where the mesher wrote it: lava's material is its fall's mark)
	if ((aFlags & (FLAG_FLUID | FLAG_EMITS_WHOLE)) == FLAG_FLUID) {
		uint record = quadRecord().y;
		vLiving = (record >> 8) & 0xFFu;
		uint flow = aMaterial >> 8;
		if (flow != 0u)
			vFlow = (vec2(float(flow & 15u), float(flow >> 4)) - 8.0) / 7.0;
		vEnergy = float((record >> (16u + 4u * uint(gl_VertexID & 3))) & 15u) / 15.0;
		// With landings or foam on, water's occlusion (which it has none of) carries them (ShoreDistance,
		// livingOcclusion): the landing's closeness in its low five bits, the foam in its high three.
		if ((vLiving & (LIVING_IMPACTS | LIVING_FOAM)) != 0u) {
			uint carried = uint(round(aOcclusion * 255.0));
			vImpact = float(carried & 31u) / 31.0;
			vFoam = float(carried >> 5) / 7.0;
			vOcclusion = 1.0;
			vVanillaShade = faceShade(vNormal, (aFlags & FLAG_UNSHADED) != 0u) * lightmapColor(uLightmap, vec2(aLight)).rgb;
		}
	}
#endif
}
