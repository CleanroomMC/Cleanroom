#version 120

varying vec2 ViewportUV;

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
vec2 cubeEdge(int i)
{
    if (i == 0 || i == 3) return vec2(0.437, 0.226);
    if (i == 1) return vec2(-0.437, 0.226);
    return vec2(0.0, -0.548);
}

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
        vec2 a = cubeEdge(i);
        vec2 b = cubeEdge(i + 1);
        mat2 toFace = mat2(b.y, -a.y, -b.x, a.x) / (a.x * b.y - b.x * a.y);
        vec2 q = toFace * (uv - CUBE_CENTER);
        vec2 w = max(abs(toFace[0]) * pixel.x + abs(toFace[1]) * pixel.y, vec2(0.001));
        vec2 lo = smoothstep(-w, w, q);
        vec2 hi = vec2(1.0) - smoothstep(vec2(1.0) - w, vec2(1.0) + w, q);
        coverage += lo.x * lo.y * hi.x * hi.y;
    }
    return min(coverage, 1.0);
}

float weight(int i)
{
    int d = i < 0 ? -i : i;
    return d == 0 ? 6.0 : d == 1 ? 4.0 : 1.0;
}

vec4 sampleLogo(vec2 uv, vec2 pixel)
{
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return vec4(0.0);
    vec4 color = texture2D(logoTexture, vec2(uv.x, 1.0 - uv.y));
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
        gl_FragColor = enableGlow ? vec4(backgroundColor, 1.0) : vec4(0.0);
        return;
    }

    vec4 logo;
    if (t == 1.0)
    {
        logo = sampleLogo(uv, pixel);
    }
    else
    {
        logo = vec4(0.0);
        for (int y = -2; y <= 2; y++)
        {
            for (int x = -2; x <= 2; x++)
            {
                logo += sampleLogo(uv + vec2(float(x), float(y)) * blurStep, pixel) * weight(x) * weight(y) / 256.0;
            }
        }
    }

    // Without the glow, the icon blends premultiplied over whatever background is already drawn
    gl_FragColor = enableGlow
        ? vec4(backgroundColor * (1.0 - logo.a * opacity) + logo.rgb * opacity, 1.0)
        : logo * opacity;
}
