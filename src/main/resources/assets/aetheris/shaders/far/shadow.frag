#version 460 core
// See far/shadow.vert. With -Daetheris.farShadowOffset=true the map is drawn with no fragment shader, its bias given by
// the rasteriser's depth offset instead (far/render/FarShadowMap.OFFSET says how close the two are).

// (the depth written is never nearer than the fragment's own, which lets the card test depth before running this and
// drop what is already hidden in the map: review SH8)
layout(depth_greater) out float gl_FragDepth;

void main() {
	// Recorded a little farther from the sun than it is, and more so the more the surface slopes away from the sun, so
	// that a surface does not shade itself where the map's texels are coarser than the picture's (terrain/shadow.frag
	// does the same for the near maps).
	float slope = abs(dFdx(gl_FragCoord.z)) + abs(dFdy(gl_FragCoord.z));
	gl_FragDepth = gl_FragCoord.z + slope * 1.5 + 6.0e-5;
}
