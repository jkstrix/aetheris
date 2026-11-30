// What every pass of motion blur is told (blur.MotionBlur writes it once a frame, at the end of the world pass, and
// every pass of that frame reads the same numbers). std140; blur.MotionBlur.UNIFORM_BYTES must be its size.

layout(std140, binding = 0) uniform MotionBlur {
	// this frame's view as drawn, its jitter in it, inverted: from the depth at a pixel to the point it shows, relative to
	// the camera
	mat4 uInverseView;
	// the view the blur measures against, without its jitter: the camera at the last moment of game time before this one
	// (blur.ShutterClock says which moment that is)
	mat4 uReference;
	// xyz: where the camera is now less where it was at that moment, in blocks; w: 1 when there is such a moment, 0 when
	// not (no blur then)
	vec4 uMoved;
	// xy: the size the world was drawn at, zw: the size the picture is shown at, in pixels
	vec4 uSizes;
	// x: what a pixel's movement on the screen since that moment is multiplied by to give half its streak (half the
	// shutter, as a share of the step, halved again while frame generation shows a frame between each two); y: the longest
	// half-streak, z: a tile's side, both in pixels of the shown picture; w: unused (std140 rounds to four)
	vec4 uBlur;
	// xy: this frame's jitter in clip space for each unit of w, zw: how many tiles across and up
	vec4 uJitter;
};

// A pixel of the blur's velocity picture (blur/velocity.frag) with this distance or less was drawn after the world (the
// hand): it is never blurred and never smears over anything.
const float HAND_DISTANCE = 0.0;
