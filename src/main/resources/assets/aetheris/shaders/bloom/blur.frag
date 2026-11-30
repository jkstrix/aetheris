#version 460 core
// Bloom, second step: the glow spread out, one way across the picture at a time (HORIZONTAL defined for across,
// else up and down). Run several times over, each time wider.

layout(binding = 0) uniform sampler2D uSource;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	vec2 texel = 1.0 / vec2(textureSize(uSource, 0));
#ifdef HORIZONTAL
	vec2 way = vec2(texel.x, 0.0);
#else
	vec2 way = vec2(0.0, texel.y);
#endif
	// nine readings, each between two texels so that it stands for both
	vec3 sum = textureLod(uSource, vScreen, 0.0).rgb * 0.2270270270;
	sum += (textureLod(uSource, vScreen + way * 1.3846153846, 0.0).rgb + textureLod(uSource, vScreen - way * 1.3846153846, 0.0).rgb) * 0.3162162162;
	sum += (textureLod(uSource, vScreen + way * 3.2307692308, 0.0).rgb + textureLod(uSource, vScreen - way * 3.2307692308, 0.0).rgb) * 0.0702702703;
	fragColor = vec4(sum, 1.0);
}
