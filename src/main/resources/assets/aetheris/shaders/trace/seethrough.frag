#version 460 core
// The depth of the nearest see-through surface of the terrain (water, stained glass, ice), for the tracer's late rays to
// start from (trace/late.comp), and for terrain/forward.frag to know which of the surfaces it draws is that nearest one.
// The blended terrain is drawn after the solid world is lit and is not in the G-buffer, so where it is has to be found
// apart: its quads are drawn here with terrain/forward.vert (so they lie exactly where they are drawn later), leaving
// out what forward.frag leaves out, and nothing else is done.
//
// Beside the depth, in a second picture where the renderer gives one (FrameRays.traceLate, with mirrored late rays):
// which way the surface mirrors, where it is smooth and not water (stained glass, ice), for its mirrored ray to be sent
// with the late rays. One more than the way squeezed as trace/mirror.comp squeezes it (two numbers of eleven bits, a
// whole number a 32-bit float holds exactly), and 0 where the surface is not to be given one. Water mirrors what the
// frame's own mirrored rays found (trace/mirror.comp), and is given none here.

#include "lib/terrain_frame.glsl"
#include "lib/within_texture.glsl"

layout(binding = 0) uniform sampler2D uAtlas;
// the pack's normal and specular maps, read as terrain/forward.frag reads them
layout(binding = 2) uniform sampler2D uNormalAtlas;
layout(binding = 3) uniform sampler2D uSpecularAtlas;

in vec2 vUv;
in vec3 vPosition;
flat in vec3 vNormal;
flat in vec3 vTangent;
flat in float vHandedness;
flat in uint vFlags;
// the part of the atlas the quad shows (lib/terrain_vertex.glsl, terrainUvBounds)
flat in vec4 vUvBounds;
// whether that part is only the normal atlas's fill (bit 0) and the specular atlas's (bit 1) (lib/terrain_vertex.glsl)
flat in uint vAtlasFill;

layout(location = 0) out float oDepth;
layout(location = 1) out float oMirror;

void main() {
	// (read inside the quad's own texture, at the mip levels its coordinates choose: lib/within_texture.glsl)
	vec2 uv = withinTexture(vUv, vUvBounds, vec2(textureSize(uAtlas, 0))), uvAcross = dFdx(vUv), uvDown = dFdy(vUv);
	// a Nether portal is drawn as a look of its own and is lit by nothing (lib/rift.glsl): what is behind it keeps its answer
	if ((vFlags & FLAG_RIFT) != 0u)
		discard;
	// the game's thresholds, as forward.frag has them: 0.1 for "cutout", 0.5 for "cutout mipped"
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	if ((vFlags & FLAG_CUTOUT) != 0u) {
		float alpha = noMips ? textureLod(uAtlas, uv, 0.0).a : textureGrad(uAtlas, uv, uvAcross, uvDown).a;
		if (alpha < (noMips ? 0.1 : 0.5))
			discard;
	}
	oDepth = gl_FragCoord.z;
	oMirror = 0.0;
	// (with the engine's lighting only, as forward.frag mirrors anything only then)
	if ((vFlags & FLAG_FLUID) != 0u || uDebug.y < 0.5)
		return;
	// (where the quad shows only the specular atlas's fill, it is wholly rough, and given no ray below: lib/terrain_vertex.glsl)
	if ((vAtlasFill & 2u) != 0u)
		return;
	// The surface as forward.frag has it: the way the pack's normal map tilts it, turned to face the viewer where it is
	// seen from behind, and how rough its specular map says it is. (Only the normal atlas's fill, the numbers a reading
	// there gives, without the reading: terrain/gbuffer.frag.)
	vec4 normalMap = vec4(128.0 / 255.0, 128.0 / 255.0, 1.0, 1.0);
	if ((vAtlasFill & 1u) == 0u)
		normalMap = noMips ? textureLod(uNormalAtlas, uv, 0.0) : textureGrad(uNormalAtlas, uv, uvAcross, uvDown);
	vec4 specularMap = noMips ? textureLod(uSpecularAtlas, uv, 0.0) : textureGrad(uSpecularAtlas, uv, uvAcross, uvDown);
	vec2 tilt = clamp((normalMap.xy * 255.0 - 128.0) / 127.0, -1.0, 1.0);
	vec3 down = cross(vNormal, vTangent) * vHandedness;
	vec3 normal = normalize(vTangent * tilt.x + down * tilt.y + vNormal * sqrt(max(0.0, 1.0 - dot(tilt, tilt))));
	vec3 toCamera = normalize(-vPosition);
	if (dot(normal, toCamera) < 0.0)
		normal = reflect(normal, toCamera) * -1.0;
	float roughness = 1.0 - specularMap.r, smoothness = specularMap.r;
	// How strongly it mirrors, as forward.frag reckons it (lib/lighting.glsl, reflectance; a metal's taken as half or
	// more): a ray only where forward.frag would look for what is mirrored at all, and only where the surface is as smooth
	// as a solid block must be to be given one (trace/mirror.comp).
	float f0 = int(specularMap.g * 255.0 + 0.5) >= 230 ? 0.5 : specularMap.g;
	float mirrored = (f0 + (1.0 - f0) * pow(1.0 - max(dot(normal, toCamera), 0.0), 5.0)) * smoothness * smoothness;
	vec3 way = reflect(-toCamera, normal);
	if (roughness >= 0.45 || mirrored <= 0.05 || dot(way, normal) <= 0.01)
		return;
	vec2 squeezed = floor((packNormal(way) * 0.5 + 0.5) * 2047.0 + 0.5);
	oMirror = 1.0 + squeezed.x + squeezed.y * 2048.0;
}
