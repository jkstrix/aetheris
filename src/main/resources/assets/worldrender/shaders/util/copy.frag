#version 460 core
// Copies a picture.

layout(binding = 0) uniform sampler2D uSource;

layout(location = 0) out vec4 fragColor;

void main() {
	fragColor = texelFetch(uSource, ivec2(gl_FragCoord.xy), 0);
}
