#version 120

varying vec2 TexUV;

uniform sampler2D tile;
// Tiles for window
uniform vec2 tiles;
// Premultiplied
uniform vec3 tint;
uniform float opacity;

void main()
{
    gl_FragColor = vec4(texture2D(tile, TexUV * tiles).rgb * tint, opacity);
}
