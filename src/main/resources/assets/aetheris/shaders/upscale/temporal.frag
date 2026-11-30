#version 460 core
// The engine's own temporal upscaler (docs/architecture/13-upscaling-and-frame-generation.md, stage U4). Run once a
// frame at the window's size, after the world is drawn and before the hand. At a render scale of 100 it is temporal
// anti-aliasing.
//
// Every frame the world is drawn shifted by a different fraction of a pixel (the jitter), so over a few frames each
// pixel of the window has had samples from several places inside it. This keeps a picture at the window's size (the
// history) and, for each of its pixels:
//   1. gathers this frame's samples around the pixel's middle, each weighed by how near it fell to that middle, into
//      this frame's estimate, and notes the spread of colours there;
//   2. finds where the pixel's surface was last frame, by the motion vector of the nearest surface among those samples
//      (so an edge carries its own motion and not the background's), and reads the history there;
//   3. pulls that history into the range of colours this frame has around the pixel, so that what was there before and
//      is not any longer (a surface uncovered, a light switched off, a creature gone past) does not trail;
//   4. mixes this frame's estimate into the history by how much it says about this very pixel: much where one of its
//      samples fell near the pixel's middle, little where none did, and more where the history is worth less (the
//      engine's own surfaces keep up to twelve frames' worth, what the game and other mods drew, which has the camera's
//      motion only, three).
// It works on the colour as the frame has it, after tone mapping (docs/phases/11-upscaling.md says why).

layout(std140, binding = 0) uniform Upscale {
	// xy: the size the world was drawn at, zw: the size it is shown at, in pixels
	vec4 uSizes;
	// xy: this frame's jitter in pixels of the render size (how far its projection shifted the world), z: 1 when the
	// history is last frame's and may be read, w: unused (std140 rounds to four)
	vec4 uFrame;
};

// this frame's world at the render size, its motion vectors (upscale/motion.frag) and its depth
layout(binding = 0) uniform sampler2D uColour;
layout(binding = 1) uniform sampler2D uMotion;
layout(binding = 2) uniform sampler2D uDepth;
// the history at the window's size: colour, and in alpha how many frames' worth of weight it holds
layout(binding = 3) uniform sampler2D uHistory;

layout(location = 0) out vec4 fragColor;

// How many frames' worth of weight the history may hold for the engine's own surfaces, and for the rest.
const float MOST_OWN = 12.0, MOST_OTHERS = 3.0;
// How fast a sample's say falls off with its distance from a pixel's middle (the exponent of a bell curve, per window
// pixel squared): at 5 a sample half a pixel off counts 0.29 and one a whole pixel off 0.007. (2.29, the usual figure
// for anti-aliasing of this kind, left the picture soft at the window's own size.)
const float SHARPNESS = 5.0;

vec3 toYCoCg(vec3 c) {
	return vec3(dot(c, vec3(0.25, 0.5, 0.25)), dot(c, vec3(0.5, 0.0, -0.5)), dot(c, vec3(-0.25, 0.5, -0.25)));
}

vec3 fromYCoCg(vec3 c) {
	return vec3(c.x + c.y - c.z, c.x + c.z, c.x - c.y - c.z);
}

// A colour pulled straight towards the middle of a box until it is inside it.
vec3 clipToBox(vec3 colour, vec3 low, vec3 high) {
	vec3 middle = 0.5 * (low + high), half_ = 0.5 * (high - low) + 1.0e-4;
	vec3 offset = colour - middle;
	vec3 units = abs(offset / half_);
	float most = max(units.x, max(units.y, units.z));
	return most > 1.0 ? middle + offset / most : colour;
}

// The history read between its pixels with a Catmull-Rom curve, which keeps it sharp where a plain blend between
// four pixels would soften it a little more every frame: five readings, each blending four pixels by the hardware.
vec4 historyAt(vec2 place) {
	vec2 size = uSizes.zw;
	vec2 position = place * size;
	vec2 centre = floor(position - 0.5) + 0.5;
	vec2 f = position - centre;
	vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
	vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
	vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
	vec2 w3 = f * f * (-0.5 + 0.5 * f);
	vec2 w12 = w1 + w2;
	vec2 middle = (centre + w2 / w12) / size;
	vec2 before = (centre - 1.0) / size, after = (centre + 2.0) / size;
	vec4 sum = textureLod(uHistory, vec2(middle.x, before.y), 0.0) * (w12.x * w0.y) + textureLod(uHistory, vec2(before.x, middle.y), 0.0) * (w0.x * w12.y)
		+ textureLod(uHistory, middle, 0.0) * (w12.x * w12.y) + textureLod(uHistory, vec2(after.x, middle.y), 0.0) * (w3.x * w12.y)
		+ textureLod(uHistory, vec2(middle.x, after.y), 0.0) * (w12.x * w3.y);
	float total = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
	return max(sum / total, vec4(0.0));
}

void main() {
	vec2 renderSize = uSizes.xy, outputSize = uSizes.zw;
	// this pixel's middle on the screen as it is without the jitter
	vec2 place = gl_FragCoord.xy / outputSize;
	// that point among this frame's samples, in pixels of the render size: the sample whose middle is at i + 0.5 shows the
	// point at i + 0.5 less the jitter, so the point is found at its place plus the jitter
	vec2 at = place * renderSize + uFrame.xy;
	ivec2 centre = ivec2(floor(at));
	ivec2 last = ivec2(renderSize) - 1;
	vec2 outputPerRender = outputSize / renderSize;

	vec3 sum = vec3(0.0), low = vec3(1.0e9), high = vec3(-1.0e9);
	float total = 0.0, nearestDepth = 2.0, closest = 1.0e9;
	ivec2 nearestSurface = clamp(centre, ivec2(0), last);
	for (int y = -1; y <= 1; y++) {
		for (int x = -1; x <= 1; x++) {
			ivec2 texel = clamp(centre + ivec2(x, y), ivec2(0), last);
			vec3 colour = toYCoCg(texelFetch(uColour, texel, 0).rgb);
			// How far the sample's point is from this pixel's middle, in pixels of the WINDOW's size: a sample speaks for the
			// output pixels it fell on or beside, and for no others. (Measured in pixels of the render size, as it first
			// was, every output pixel was a blend of the samples a render pixel or more away: at half size a blur a whole
			// output pixel wide, laid on before anything was gathered over the frames, so that nothing finer than the
			// render size could ever come of gathering. Seen on the card: no sharper than a plain stretch.)
			vec2 away = (vec2(texel) + 0.5 - at) * outputPerRender;
			float weight = exp(-SHARPNESS * dot(away, away));
			sum += colour * weight;
			total += weight;
			low = min(low, colour);
			high = max(high, colour);
			float depth = texelFetch(uDepth, texel, 0).r;
			if (depth < nearestDepth) {
				nearestDepth = depth;
				nearestSurface = texel;
			}
			closest = min(closest, length(away));
		}
	}
	vec3 current = sum / max(total, 1.0e-5);
	// The history is kept within the whole range of the neighbourhood. (A tighter box, the mean and a spread and a
	// quarter either side, was tried first: on textures whose detail is a pixel wide, as this game's are, it pulled what
	// had been gathered back towards the neighbourhood's average every frame, and the grain of grass and stone went soft.)
	vec3 boxLow = low, boxHigh = high;
	// how much this frame says about this very pixel: much when a sample fell near its middle (distance in window pixels)
	float confidence = max(exp(-SHARPNESS * closest * closest), 0.02);

	vec4 motion = texelFetch(uMotion, nearestSurface, 0);
	bool own = texelFetch(uMotion, clamp(centre, ivec2(0), last), 0).b > 0.5;
	vec2 then = place + motion.xy;
	bool usable = uFrame.z > 0.5 && motion.a > 0.5 && all(greaterThanEqual(then, vec2(0.0))) && all(lessThanEqual(then, vec2(1.0)));
	if (!usable) {
		// nothing to build on: this frame's estimate, holding only as much weight as it has
		fragColor = vec4(clamp(fromYCoCg(current), 0.0, 1.0), confidence);
		return;
	}
	vec4 past = historyAt(then);
	vec3 pastColour = clipToBox(toYCoCg(past.rgb), boxLow, boxHigh);
	// what moved fast across the screen keeps less of its history: its samples there are of other surfaces
	float movedPixels = length(motion.xy * outputSize);
	float most = mix(own ? MOST_OWN : MOST_OTHERS, 1.0, clamp(movedPixels / 64.0, 0.0, 1.0));
	float held = min(past.a, most);
	float weight = held + confidence;
	vec3 result = mix(pastColour, current, confidence / weight);
	fragColor = vec4(clamp(fromYCoCg(result), 0.0, 1.0), min(weight, most));
}
