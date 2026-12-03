#version 460 core
// The table the look's grade is undone by where the float scene holds light (review SH15's cost; terrain.LookTable,
// lib/screen_fit.glsl, lookUngradeTable): drawn once a frame, before the first pass that reads it, into a texture 32 wide
// and 32 x 32 high, each texel the first three steps of undoing the grade (lookUngradeOpen) for the colour it stands for:
// red its column, green its row within its band of 32 rows, blue the band, each from nought to one over the 32. Built
// with SCENE_FLOAT, SCENE_LIGHT and LOOK_TABLE_FILL, which leaves out the table's own sampler.

#include "lib/terrain_frame.glsl"
#include "lib/screen_fit.glsl"

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 texel = ivec2(gl_FragCoord.xy);
	vec3 graded = vec3(texel.x, texel.y % LOOK_TABLE_SIZE, texel.y / LOOK_TABLE_SIZE) / float(LOOK_TABLE_SIZE - 1);
	fragColor = vec4(lookUngradeOpen(graded, uLook.x * lookSky(), lookDay()), 1.0);
}
