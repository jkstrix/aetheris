#version 460 core
// The greatest of the clouds' pattern of drifts (sky/cloud_pattern.frag) in each square of 4 by 4 cells: 64 by 64 squares
// over the 256 by 256 cells over which the pattern repeats, worked out once, for the clouds' walk by cells to pass through
// a square with no cloud without reading each of its cells (sky/clouds.frag, TerrainRenderer.CLOUD_SQUARES). It is taken
// from the pattern's texture, not worked out again, so it is the greatest of the very numbers the walk would read.

layout(binding = 0) uniform sampler2D uCloudPattern;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 first = ivec2(gl_FragCoord.xy) * 4;
	float most = texelFetch(uCloudPattern, first, 0).r;
	for (int y = 0; y < 4; y++)
		for (int x = 0; x < 4; x++)
			most = max(most, texelFetch(uCloudPattern, first + ivec2(x, y), 0).r);
	fragColor = vec4(most, 0.0, 0.0, 1.0);
}
