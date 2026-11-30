#version 460 core
// What DLSS Frame Generation is given of the world each frame (integration.FrameGenerating), written into two pictures
// on memory shared with Vulkan, at the render size: the depth, as a plain number, and the motion, in pixels of the
// render size. One pass, two outputs.
//
// Unlike what DLSS is given (upscale/dlss_pack.frag, which keeps OpenGL's rows), both are turned over, so that their first
// row is the top of the screen, as are the presented frame and the frame before the interface that frame generation is
// given beside them (the presenter's copy turns those over too): every picture of frame generation's the right way up,
// as its guide's pixel co-ordinates are (gfx.vk.GenerationCamera says what that means for the matrices).
//
// The depth is the world's as it was before the hand was drawn (kept at the end of the world pass, since the game clears
// the depth before the hand), with whatever was drawn after the world and nearer than it, the hand, on top. Where that
// is so, the motion is none: the hand moves with the camera and stays where it is on the screen. Elsewhere it is the
// engine's motion (upscale/motion.frag), last frame's place less this frame's as a share of the screen with y up, turned
// into render pixels with y down.

layout(std140, binding = 0) uniform Upscale {
	// xy: the size the world was drawn at, zw: the size it is shown at, in pixels
	vec4 uSizes;
	// x: 1 when the world's depth was kept this frame, 0 when it was not (then the frame's depth is taken as it is)
	vec4 uFrame;
};

layout(binding = 0) uniform sampler2D uWorldDepth;
layout(binding = 1) uniform sampler2D uFrameDepth;
layout(binding = 2) uniform sampler2D uMotion;

layout(location = 0) out float oDepth;
layout(location = 1) out vec2 oMotion;

void main() {
	ivec2 at = ivec2(gl_FragCoord.xy);
	// (row r written here is row r from the top of the screen: OpenGL's row height - 1 - r)
	ivec2 from = ivec2(at.x, int(uSizes.y) - 1 - at.y);
	float frame = texelFetch(uFrameDepth, from, 0).r;
	bool kept = uFrame.x > 0.5;
	float world = kept ? texelFetch(uWorldDepth, from, 0).r : frame;
	bool drawnAfter = kept && frame < world;
	oDepth = min(world, frame);
	vec2 share = texelFetch(uMotion, from, 0).xy;
	oMotion = drawnAfter ? vec2(0.0) : vec2(share.x, -share.y) * uSizes.xy;
}
