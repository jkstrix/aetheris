#version 460 core
// Draws a picture over the whole target, stretched to fit and smoothed between its pixels: for laying a picture made
// at a smaller size over the frame.

layout(binding = 0) uniform sampler2D uSource;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	fragColor = textureLod(uSource, vScreen, 0.0);
}
