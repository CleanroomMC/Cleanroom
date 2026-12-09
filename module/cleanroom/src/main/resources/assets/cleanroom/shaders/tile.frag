#version 460 core

in vec2 ViewportUV;

out vec4 Color;

uniform sampler2D tile;
// Tiles across the window
uniform vec2 tiles;
uniform vec3 tint;
uniform float opacity;

void main()
{
    Color = vec4(texture(tile, vec2(ViewportUV.x, 1.0 - ViewportUV.y) * tiles).rgb * tint, opacity);
}
