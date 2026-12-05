#version 460 core
// What DLSS Ray Reconstruction is told of the surfaces each frame, beside what DLSS is given (upscale/dlss_pack.frag),
// written into three pictures on memory shared with Vulkan (integration.DlssUpscaling): the diffuse albedo, the
// specular albedo, and the normals with roughness in alpha (NVIDIA's "DLSS-RR Integration Guide", 3.4.1 to 3.4.4, packed
// normals and roughness). One pass at the render size, from the G-buffer (terrain/gbuffer.frag says what each layer
// holds).
//
// Where the engine drew no terrain of its own (creatures, block entities, particles, other mods' parts, drawn by the
// game) nothing traced lit the pixel, and the G-buffer says nothing of it: the albedo given is the pixel's own colour, so
// ray reconstruction takes it as lit evenly and keeps its detail, with no specular part, a normal towards the camera and
// roughness 1. The sky has a mid grey albedo, no specular part and no normal, as the guide asks.
//
// The specular hit distance (RR guide 3.4.9; RR plan step 5), in a fourth picture: how far the pixel's mirrored ray went
// before it met something, in blocks, as the tracer gives it beside its answer (vk/traced_light.comp, mirrored: 1 + blocks
// / 8192 in alpha), so ray reconstruction moves a reflection by where the mirrored thing is, not with the surface. Given
// only where the ray started from the surface the G-buffer holds, which the depth and motion ray reconstruction is given
// are of: under water, glass or ice (the nearest see-through surface, trace/water.frag and trace/seethrough.frag) the ray
// started from that surface instead, and nothing is said of it. Where nothing is known, and for a ray that went into the
// sky, the sky's 65504: what is mirrored there moves as what is far off does.
//
// The pictures keep OpenGL's rows, as dlss_pack.frag's do.

layout(std140, binding = 0) uniform Guides {
	// xy: the size the world was drawn at, zw: the size it is shown at, in pixels
	vec4 uSizes;
	// from clip space to the world round the camera (the camera at the origin), without the jitter
	mat4 uInverseViewProjection;
	// x: 1 where there are mirrored rays' answers this frame, y: 1 where there is a see-through depth
	vec4 uHave;
};

layout(binding = 0) uniform sampler2D uAlbedo;
layout(binding = 1) uniform sampler2D uNormal;
layout(binding = 2) uniform sampler2D uMaterial;
layout(binding = 3) uniform sampler2D uColour;
layout(binding = 4) uniform sampler2D uDepth;
// the tracer's answers to the mirrored rays, how far each went in alpha; the depth of the nearest see-through surface
layout(binding = 5) uniform sampler2D uMirrored;
layout(binding = 6) uniform sampler2D uSeeThrough;

layout(location = 0) out vec4 oDiffuse;
layout(location = 1) out vec4 oSpecular;
layout(location = 2) out vec4 oNormal;
layout(location = 3) out float oHitDistance;

// the sky's hit distance, and what is given where none is known (RR guide 3.4.9)
const float NO_HIT = 65504.0;

// How far the pixel's mirrored ray went, where it started from the G-buffer's surface and met something; else NO_HIT.
float hitDistance(ivec2 at, float depth) {
	if (uHave.x < 0.5)
		return NO_HIT;
	if (uHave.y > 0.5) {
		float seeThrough = texelFetch(uSeeThrough, at, 0).r;
		if (seeThrough < 1.0 && seeThrough <= depth + 1.0e-6)
			return NO_HIT;
	}
	float answer = texelFetch(uMirrored, at, 0).a;
	return answer > 0.5 && answer < 1.5 ? max(answer - 1.0, 0.0) * 8192.0 : NO_HIT;
}

// The normal stored as two numbers, octahedral (as lib/terrain_frame.glsl's unpackNormal).
vec3 unpackNormal(vec2 e) {
	vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
	if (n.z < 0.0)
		n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
	return normalize(n);
}

// What a surface reflects seen straight on, from LabPBR's code, and whether it names a metal (lib/lighting.glsl).
vec3 reflectance(float code, vec3 albedo, out bool metal) {
	int value = int(code * 255.0 + 0.5);
	metal = value >= 230;
	if (!metal)
		return vec3(code);
	switch (value) {
		case 230: return vec3(0.56, 0.57, 0.58);
		case 231: return vec3(1.00, 0.71, 0.29);
		case 232: return vec3(0.91, 0.92, 0.92);
		case 233: return vec3(0.55, 0.55, 0.55);
		case 234: return vec3(0.95, 0.64, 0.54);
		case 235: return vec3(0.63, 0.63, 0.66);
		case 236: return vec3(0.67, 0.64, 0.59);
		case 237: return vec3(0.95, 0.93, 0.88);
		default: return albedo;
	}
}

// The specular albedo's scale and bias for an angle and roughness (Karis's fit, which the RR guide's appendix gives).
vec2 environmentBrdf(float facing, float roughness) {
	const vec4 c0 = vec4(-1.0, -0.0275, -0.572, 0.022);
	const vec4 c1 = vec4(1.0, 0.0425, 1.04, -0.04);
	vec4 r = roughness * c0 + c1;
	float a004 = min(r.x * r.x, exp2(-9.28 * facing)) * r.x + r.y;
	return vec2(-1.04, 1.04) * a004 + r.zw;
}

void main() {
	ivec2 at = ivec2(gl_FragCoord.xy);
	if (at.x >= int(uSizes.x) || at.y >= int(uSizes.y)) {
		oDiffuse = vec4(0.0);
		oSpecular = vec4(0.0);
		oNormal = vec4(0.0);
		oHitDistance = 0.0;
		return;
	}
	float depth = texelFetch(uDepth, at, 0).r;
	if (depth >= 1.0) {
		oDiffuse = vec4(0.5, 0.5, 0.5, 1.0);
		oSpecular = vec4(0.0);
		oNormal = vec4(0.0);
		oHitDistance = NO_HIT;
		return;
	}
	// the way from the camera to the pixel, in the world
	vec2 ndc = (vec2(at) + 0.5) / uSizes.xy * 2.0 - 1.0;
	vec4 near = uInverseViewProjection * vec4(ndc, -1.0, 1.0), far = uInverseViewProjection * vec4(ndc, 1.0, 1.0);
	vec3 toPixel = normalize(far.xyz / far.w - near.xyz / near.w);
	vec4 albedo = texelFetch(uAlbedo, at, 0);
	if (albedo.a < 0.5) {
		vec3 colour = texelFetch(uColour, at, 0).rgb;
		oDiffuse = vec4(clamp(colour / max(max(colour.r, max(colour.g, colour.b)), 1.0), 0.0, 1.0), 1.0);
		oSpecular = vec4(0.0);
		oNormal = vec4(-toPixel, 1.0);
		oHitDistance = NO_HIT;
		return;
	}
	vec3 base = pow(albedo.rgb, vec3(2.2));
	vec4 material = texelFetch(uMaterial, at, 0);
	bool metal;
	vec3 f0 = reflectance(material.y, base, metal);
	vec3 normal = unpackNormal(texelFetch(uNormal, at, 0).xy * 2.0 - 1.0);
	float roughness = clamp(material.x, 0.0, 1.0);
	vec2 brdf = environmentBrdf(clamp(dot(normal, -toPixel), 0.0, 1.0), roughness);
	oDiffuse = vec4(metal ? vec3(0.0) : base, 1.0);
	oSpecular = vec4(clamp(f0 * brdf.x + brdf.y, 0.0, 1.0), 1.0);
	oNormal = vec4(normal, roughness);
	oHitDistance = hitDistance(at, depth);
}
