#version 460 core
// See gbuffer.vert. The layers written here are read by terrain/resolve.frag; the two must be changed together.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uAtlas;

in vec2 vUv;
in vec4 vColor;
in float vOcclusion;
flat in vec2 vNormal;
in vec2 vLight;
flat in uint vFlags;

// base colour; alpha 1 marks a pixel the engine's terrain covers (the layer is cleared to 0)
layout(location = 0) out vec4 oAlbedo;
// xy: the normal, octahedral, moved from -1..1 into 0..1; alpha: 1 for a surface the game does not shade by direction
layout(location = 1) out vec4 oNormal;
// x: roughness, y: metallic, z: ambient occlusion
layout(location = 2) out vec4 oMaterial;
// x: block light, y: sky light, each 0 to 240 over 255
layout(location = 3) out vec4 oLight;
// the depth this fragment was drawn at
layout(location = 4) out float oDepth;

void main() {
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	vec4 color = (noMips ? textureLod(uAtlas, vUv, 0.0) : texture(uAtlas, vUv)) * vColor;
	if ((vFlags & FLAG_CUTOUT) != 0u && color.a < (noMips ? 0.1 : 0.5))
		discard;

	oAlbedo = vec4(color.rgb, 1.0);
	oNormal = vec4(vNormal * 0.5 + 0.5, 0.0, (vFlags & FLAG_UNSHADED) != 0u ? 1.0 : 0.0);
	// until materials exist (phase 2) every surface is fully rough and not metal, which is how the game's own
	// shading treats them
	oMaterial = vec4(1.0, 0.0, vOcclusion, 0.0);
	oLight = vec4(vLight, 0.0, 0.0);
	oDepth = gl_FragCoord.z;
}
