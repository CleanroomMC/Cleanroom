#version 120

// Position, then texture coordinates
attribute vec4 vertex;

varying vec2 ViewportUV;
varying vec2 TexUV;

void main()
{
    ViewportUV = vertex.xy * 0.5 + 0.5;
    TexUV = vertex.zw;
    gl_Position = vec4(vertex.xy, 0.0, 1.0);
}
