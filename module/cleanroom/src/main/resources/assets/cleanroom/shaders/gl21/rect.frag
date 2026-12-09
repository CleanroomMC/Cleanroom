#version 120

varying vec2 ViewportUV;

// Pixels, from the viewport's top left
uniform vec2 resolution;
uniform vec4 rect;
uniform float radius;
// Premultiplied
uniform vec4 color;

void main()
{
    vec2 p = vec2(ViewportUV.x, 1.0 - ViewportUV.y) * resolution;
    vec2 halfSize = rect.zw * 0.5;
    vec2 d = abs(p - rect.xy - halfSize) - halfSize + radius;
    float distance = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - radius;
    gl_FragColor = color * clamp(0.5 - distance, 0.0, 1.0);
}
