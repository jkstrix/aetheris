#version 460 core
// Where the hand is, in a frame whose light goes to DLSS Ray Reconstruction (terrain.TerrainRenderer.keepsLight): written
// just after the game has drawn the hand, before it is relit, as foreign/light.frag knows it (whatever is not as the
// picture stood just before the hand was drawn). The world's glow is kept aside in such a frame and added only to what ray
// reconstruction makes (util/fit.frag built with FINISH_LIGHT), after the hand is in the picture; without this it was laid
// over the hand, and a torch behind the hand glowed through it (the owner: "Flame bloom appearing through user model",
// "It only happens when I put my hand in front of a torch"). Without ray reconstruction the world's glow is added before
// the hand is drawn, and the hand covers it: this keeps it so.

layout(binding = 0) uniform sampler2D uFrame;
layout(binding = 1) uniform sampler2D uBeforeHand;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec3 changed = abs(texelFetch(uFrame, pixel, 0).rgb - texelFetch(uBeforeHand, pixel, 0).rgb);
	fragColor = vec4(max(changed.r, max(changed.g, changed.b)) < 1.5 / 255.0 ? 0.0 : 1.0, 0.0, 0.0, 1.0);
}
