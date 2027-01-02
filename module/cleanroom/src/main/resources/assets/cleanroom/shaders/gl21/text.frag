#version 120

varying vec2 TexUV;

uniform sampler2D glyphs;
// Premultiplied
uniform vec4 color;

void main()
{
    gl_FragColor = color * texture2D(glyphs, TexUV).a;
}
