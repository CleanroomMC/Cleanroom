#version 460 core

in vec2 ViewportUV;
out vec4 Color;

uniform vec2 resolution;
uniform float progress;
uniform sampler2D logoTexture;
uniform vec2 logoCenter;
uniform vec2 logoScale;
uniform vec3 background;
uniform vec3 glow;
uniform float time;
uniform bool enableGlow;
uniform bool clipCube;

const float INITIAL_SCALE = 0.94;
const float INITIAL_BLUR = 4.0;
const float INITIAL_OFFSET_Y = 7.0;
const float GLOW_SPEED = 0.85;
const float GLOW_INTENSITY = 0.06;

// The cube's three faces in icon.png, as the logo animation assembles them
const vec2 CUBE_CENTER = vec2(0.5, 0.548);
const vec2 CUBE_EDGES[4] = vec2[4](vec2(0.437, 0.226), vec2(-0.437, 0.226), vec2(0.0, -0.548), vec2(0.437, 0.226));

vec3 sampleBackground(vec2 uv)
{
    if (!enableGlow) return background;

    float glowTime = time * GLOW_SPEED;
    float aspectRatio = resolution.x / max(resolution.y, 1.0);
    float widthMix = 0.65 * smoothstep(1.3, 4.5, aspectRatio);
    float materialWidth = mix(resolution.y, resolution.x, widthMix);
    vec2 p = (uv - 0.5) * resolution * vec2(1.0, -1.0);
    vec2 materialPos = p / max(vec2(materialWidth, resolution.y), vec2(1.0));

    float centerGlow = 1.0 - smoothstep(0.05, 0.85, length(materialPos));
    vec3 color = background * (0.96 + centerGlow * 0.04);

    vec2 glowCenterA = vec2(0.42 * cos(glowTime), 0.23 * sin(glowTime * 2.0));
    vec2 deltaA = materialPos - glowCenterA;
    float glowA = exp(-dot(deltaA, deltaA) * 4.5);

    vec2 glowCenterB = vec2(-0.34 * cos(glowTime * 2.0), 0.18 * sin(glowTime));
    vec2 deltaB = materialPos - glowCenterB;
    float glowB = exp(-dot(deltaB, deltaB) * 7.0);

    float flowCoordinate = dot(materialPos, normalize(vec2(0.82, -0.57)));
    float flowPosition = 0.55 * sin(glowTime);
    float flowDelta = flowCoordinate - flowPosition;
    float flowingBand = exp(-flowDelta * flowDelta * 5.5);

    float interiorLight = glowA * 0.55 + glowB * 0.28 + flowingBand * 0.42;
    return color + glow * interiorLight * GLOW_INTENSITY;
}

// `icon.png`'s R sticks out past the cube's right face, which the logo animation clips
// Faces only share edges, so their coverages add up to the cube's without a seam
float cubeCoverage(vec2 uv, vec2 pixel)
{
    float coverage = 0.0;
    for (int i = 0; i < 3; i++)
    {
        mat2 toFace = inverse(mat2(CUBE_EDGES[i], CUBE_EDGES[i + 1]));
        vec2 q = toFace * (uv - CUBE_CENTER);
        vec2 w = max(abs(toFace[0]) * pixel.x + abs(toFace[1]) * pixel.y, vec2(0.001));
        vec2 lo = smoothstep(-w, w, q);
        vec2 hi = vec2(1.0) - smoothstep(vec2(1.0) - w, vec2(1.0) + w, q);
        coverage += lo.x * lo.y * hi.x * hi.y;
    }
    return min(coverage, 1.0);
}

vec4 sampleLogo(vec2 uv, vec2 pixel)
{
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return vec4(0.0);
    vec4 color = texture(logoTexture, vec2(uv.x, 1.0 - uv.y));
    float alpha = clipCube ? color.a * cubeCoverage(uv, pixel) : color.a;
    return vec4(color.rgb * alpha, alpha);
}

void main()
{
    float t = clamp(progress, 0.0, 1.0);
    float eased = 1.0 - pow(1.0 - t, 3.0);
    vec3 backgroundColor = mix(background, sampleBackground(ViewportUV), eased);
    float opacity = smoothstep(0.0, 0.72, t);
    vec2 scale = logoScale * mix(INITIAL_SCALE, 1.0, eased);
    vec2 center = logoCenter - vec2(0.0, INITIAL_OFFSET_Y / resolution.y) * (1.0 - eased);
    vec2 uv = (ViewportUV - center) / scale + 0.5;
    // Taken before the early return, past which derivatives are undefined
    vec2 pixel = fwidth(uv);
    vec2 blurStep = INITIAL_BLUR * (1.0 - eased) / resolution / scale;
    vec2 extent = blurStep * 2.0;

    if (opacity == 0.0 || any(lessThan(uv, -extent)) || any(greaterThan(uv, 1.0 + extent)))
    {
        Color = enableGlow ? vec4(backgroundColor, 1.0) : vec4(0.0);
        return;
    }

    vec4 logo;
    if (t == 1.0)
    {
        logo = sampleLogo(uv, pixel);
    }
    else
    {
        const float weights[5] = float[5](1.0, 4.0, 6.0, 4.0, 1.0);
        logo = vec4(0.0);
        for (int y = -2; y <= 2; y++)
        {
            for (int x = -2; x <= 2; x++)
            {
                logo += sampleLogo(uv + vec2(x, y) * blurStep, pixel) * weights[x + 2] * weights[y + 2] / 256.0;
            }
        }
    }

    // Without the glow, the icon blends premultiplied over whatever background is already drawn
    Color = enableGlow
        ? vec4(backgroundColor * (1.0 - logo.a * opacity) + logo.rgb * opacity, 1.0)
        : logo * opacity;
}
