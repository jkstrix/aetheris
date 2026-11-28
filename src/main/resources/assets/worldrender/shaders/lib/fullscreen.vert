#version 460 core
// One triangle that covers the whole target, made from the vertex number alone: no vertex data is needed.

out vec2 vScreen;

void main() {
	vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
	vScreen = corner;
	gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}
