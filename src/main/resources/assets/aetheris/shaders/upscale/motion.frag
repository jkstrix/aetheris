#version 460 core
// Motion vectors (docs/architecture/13-upscaling-and-frame-generation.md, stage U2): for every pixel of the drawn world,
// where on the screen the surface it shows was last frame. Run once the world is drawn, before the hand.
//
// The world stands still and only the camera moves, so a surface's place last frame is found from its depth: the pixel's
// depth gives the point it shows, relative to this frame's camera; moved to last frame's camera and put through last
// frame's view, it gives the place it had then. Both places are without the frames' jitter, as an upscaler wants them.
// That is exact for the engine's own terrain, far terrain, water and glass. For what the game and other mods draw
// (creatures, block entities, Flywheel's and Sable's moving parts, particles) it is the camera's motion only, which is
// wrong wherever the thing itself moved: those pixels are marked, so the upscaler can trust their history less.

#include "lib/terrain_frame.glsl"

// the frame's depth, with everything in the world drawn into it
layout(binding = 0) uniform sampler2D uDepth;
// the engine's solid terrain and far terrain, as deep as they were drawn, and their colour (alpha above 0 where they are)
layout(binding = 1) uniform sampler2D uTerrainDepth;
layout(binding = 2) uniform sampler2D uAlbedo;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec2 size = vec2(textureSize(uDepth, 0));
	// the pixel's middle, where this frame's (shifted) projection sampled the surface
	vec2 screen = (vec2(pixel) + 0.5) / size;
	float depth = texelFetch(uDepth, pixel, 0).r;
	// the point the pixel shows, relative to this frame's camera: found with the view as drawn, shift and all, since that
	// is what wrote the depth (an empty pixel, depth 1, gives a point on the far plane, which moves as the sky does)
	vec4 clip = uInverseViewProjection * vec4(vec3(screen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	// where that point is on the screen this frame without the shift (the shift moves every point by uJitter.xy in clip
	// space, half that as a share of the screen), and where it was last frame, likewise without that frame's
	vec2 now = screen - uJitter.xy * 0.5;
	vec4 before = uMotionPrevious * vec4(position + uMotionFrame.xyz, 1.0);
	vec2 then = before.xy / before.w * 0.5 + 0.5;
	bool known = uMotionFrame.w > 0.5 && before.w > 0.0 && all(greaterThanEqual(then, vec2(0.0))) && all(lessThanEqual(then, vec2(1.0)));
	// The engine's own when the frame's depth is the terrain's (the two are one number kept two ways, and differ by less
	// than this), or when nothing was drawn at all. The engine's water and glass are not in the G-buffer and count with
	// the rest: water's surface moves of itself, so it is as well trusted less.
	// (the terrain's depth is cleared to 1 and written wherever the G-buffer is, so it says by itself where there is
	// terrain; the albedo's alpha was read only to ask the same: review SH7)
	float terrainDepth = texelFetch(uTerrainDepth, pixel, 0).r;
	bool own = depth >= terrainDepth - 3.0e-7;
	fragColor = vec4(known ? then - now : vec2(0.0), own ? 1.0 : 0.0, known ? 1.0 : 0.0);
}
