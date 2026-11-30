// Text laid out once and drawn from the engine's buffers (terrain.PreparedText): what its two stages share.

layout(std140, binding = 0) uniform PreparedText {
	// the game's model-view and projection matrices, as its text shaders are given them (ModelViewMat, ProjMat)
	mat4 uModelView;
	mat4 uProjection;
	// the game's shader colour (ColorModulator) and its fog's colour (FogColor)
	vec4 uColorModulator;
	vec4 uFogColor;
	// x: FogStart, y: FogEnd, z: FogShape (0 a sphere, 1 a cylinder), w: 1 for a page of glyphs with one channel
	vec4 uFog;
	vec4 uSpare;
};

// The game's fog (its shaders/include/fog.glsl), word for word.
vec4 linear_fog(vec4 inColor, float vertexDistance, float fogStart, float fogEnd, vec4 fogColor) {
	if (vertexDistance <= fogStart) {
		return inColor;
	}

	float fogValue = vertexDistance < fogEnd ? smoothstep(fogStart, fogEnd, vertexDistance) : 1.0;
	return vec4(mix(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
}

float fog_distance(vec3 pos, int shape) {
	if (shape == 0) {
		return length(pos);
	} else {
		float distXZ = length(pos.xz);
		float distY = abs(pos.y);
		return max(distXZ, distY);
	}
}
