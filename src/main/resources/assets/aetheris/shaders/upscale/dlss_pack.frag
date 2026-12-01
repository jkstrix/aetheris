#version 460 core
// What DLSS is given each frame, written into three pictures on memory shared with Vulkan (integration.DlssUpscaling):
// the world as drawn, its depth as a plain number, and its motion in pixels of the render size. One pass, three outputs.
//
// The pictures keep OpenGL's rows (the first row is the bottom of the screen) and so does everything about them: the
// motion, and the jitter DLSS is told. To DLSS that is one picture consistently upside down, which it cannot tell from
// one the right way up, and its output comes back the same way round.

layout(std140, binding = 0) uniform Upscale {
	// xy: the size the world was drawn at, zw: the size it is shown at, in pixels
	vec4 uSizes;
	vec4 uFrame;
};

layout(binding = 0) uniform sampler2D uColour;
layout(binding = 1) uniform sampler2D uMotion;
layout(binding = 2) uniform sampler2D uDepth;

layout(location = 0) out vec4 oColour;
layout(location = 1) out float oDepth;
layout(location = 2) out vec2 oMotion;

void main() {
	ivec2 at = ivec2(gl_FragCoord.xy);
	// (the pictures may be larger than the render size, kept from a larger one: DLSS reads only the corner it is told of,
	// and beyond it there is nothing of the world's to read)
	if (at.x >= int(uSizes.x) || at.y >= int(uSizes.y)) {
		oColour = vec4(0.0);
		oDepth = 0.0;
		oMotion = vec2(0.0);
		return;
	}
	oColour = vec4(texelFetch(uColour, at, 0).rgb, 1.0);
	oDepth = texelFetch(uDepth, at, 0).r;
	// (upscale/motion.frag gives where the surface was last frame less where it is, as a share of the screen)
	oMotion = texelFetch(uMotion, at, 0).xy * uSizes.xy;
}
