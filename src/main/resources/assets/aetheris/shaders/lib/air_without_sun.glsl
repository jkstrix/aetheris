// The light in the air in a dimension without a sun or moon (work list O4's N3, the Nether; O6's E2, the End, to come):
// sky/volumetric.frag built with AIR_WITHOUT_SUN. Under a sun the pass walks each line of sight asking the sun's shadow
// maps whether its light reaches the air; where there is no sun there are no maps and nothing to ask, and the pass was not
// drawn at all (TerrainRenderer.drawVolumetric). Here it is drawn as it is under a sun, at half the frame's size and laid
// over the frame as before (sky/air_over.frag), with the same line from the eye to whatever it meets and the same grain to
// begin each walk; but nothing of the sun is read (its maps need not be bound), and what lights and fills the air is the
// dimension's own, from the file it is built with, which defines
//   vec4 dimensionAir(AirLine line)  rgb: the air's colour as the screen shows it; alpha: how much of the picture it is
// (lib/nether_air.glsl, built with NETHER_AIR). Needs what sky/volumetric.frag declares before it includes this: uDepth,
// vScreen, fragColor, and lib/screen_grain.glsl and lib/pixel_number.glsl.

// One line of sight through the air, as the walk sees it.
struct AirLine {
	// where the line ends, relative to the camera; how far that is; and the way it goes
	vec3 position;
	float away;
	vec3 direction;
	// whether it ends on nothing drawn (past everything), and how high the eye is in the world
	bool sky;
	float eye;
	// where the walk's steps begin, 0 to 1 of a step: even over every small patch of pixels (lib/pixel_number.glsl)
	float grain;
	// the pixel of the frame whose depth gave the line its end, for reading the G-buffer's marks there
	ivec2 frame;
};

vec4 dimensionAir(AirLine line);

// The pass's work, in place of the walk under a sun: the line found as there, the dimension's air laid over the picture.
// uDepthScale.z: how strong the light in the air is (the setting), 0 for none.
void airWithoutSun() {
	if (uDepthScale.z <= 0.0) {
		fragColor = vec4(0.0);
		return;
	}
	// (drawn at half the frame's size, so the depth is found by place on the screen, not by pixel)
	ivec2 size = textureSize(uDepth, 0);
	AirLine line;
	line.frame = min(ivec2(vScreen * vec2(size)), size - 1);
	float depth = texelFetch(uDepth, line.frame, 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	line.position = clip.xyz / clip.w;
	line.away = length(line.position);
	line.direction = line.position / max(line.away, 1.0e-4);
	line.sky = depth >= 1.0;
	line.eye = float(uCameraBlock.y) + uCameraFraction.y;
	line.grain = pixelNumberNow();
	vec4 air = dimensionAir(line);
	// (with the screen's grain, as the walk under a sun has it)
	fragColor = air.a <= 0.003 ? vec4(0.0) : vec4(air.rgb, air.a) + screenGrain();
}
