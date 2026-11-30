#version 460 core
// Motion blur, its first pass (docs/phases/13-motion-blur.md): for every pixel of the drawn world, how far and which way
// its streak runs. Run once a frame at the render size, at the end of the world pass, before the game clears the depth
// for the hand.
//
// Like the motion vectors (upscale/motion.frag) the world is taken to stand still and only the camera to move: the
// pixel's depth gives the point it shows; moved to the camera of the moment the blur measures against and put through
// that moment's view, it gives where the point was then. Unlike the motion vectors, that moment is not simply the last
// frame drawn but the last moment of game time before this one (blur.ShutterClock): a frame drawn again at the same
// moment (a paused game, a video export waiting for terrain) keeps the blur of the step that led to it, and the streak
// always covers the same share of a step of game time, however many frames the step was drawn in.
//
// Written: red, green, half the streak in pixels of the shown picture (centred on the pixel: the surface was there half
// a streak ago and will be half a streak on), no longer than the longest allowed; blue, the distance to the surface in
// blocks, which the gather compares surfaces by; alpha 1.

#include "lib/motion_blur.glsl"

// the frame's depth, with everything in the world drawn into it
layout(binding = 0) uniform sampler2D uDepth;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	// the pixel's middle, where this frame's (shifted) projection sampled the surface
	vec2 screen = (vec2(pixel) + 0.5) / uSizes.xy;
	float depth = texelFetch(uDepth, pixel, 0).r;
	// the point the pixel shows, relative to this frame's camera, found with the view as drawn, since that wrote the depth
	// (an empty pixel, depth 1, gives a point on the far plane, which moves as the sky does)
	vec4 clip = uInverseView * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	vec2 streak = vec2(0.0);
	if (uMoved.w > 0.5) {
		// where it is on the screen now without this frame's shift, and where it was at the moment measured against
		vec2 now = screen - uJitter.xy * 0.5;
		vec4 before = uReference * vec4(position + uMoved.xyz, 1.0);
		if (before.w > 1.0e-4) {
			vec2 then = before.xy / before.w * 0.5 + 0.5;
			streak = (then - now) * uSizes.zw * uBlur.x;
			float reach = length(streak);
			if (reach > uBlur.y)
				streak *= uBlur.y / reach;
		}
	}
	// (a 16-bit float holds up to 65504; the far plane can be farther than that while far terrain is drawn)
	fragColor = vec4(streak, min(length(position), 60000.0), 1.0);
}
