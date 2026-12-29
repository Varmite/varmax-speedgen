#version 330
#extension GL_ARB_separate_shader_objects : require
#extension GL_ARB_texture_gather : require

// Fast approximate anti-aliasing (FXAA), but only where blocks end: textures keep their sharp pixels.
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

// Green makes up most of the brightness.
float luma(vec2 uv) {
    return textureLod(InSampler, uv, 0.0).g;
}

void main() {
    vec2 pixel = 1.0 / vec2(textureSize(InSampler, 0));
    vec2 x = vec2(pixel.x, 0.0);
    vec2 y = vec2(0.0, pixel.y);

    // Depth values run in a straight line across the screen on every flat face, however slanted. Where they bend, a face ends.
    // Four pixels each: left, center, below, below left; and above, above right, right, center.
    vec4 low = textureGather(DepthSampler, texCoord - 0.5 * pixel);
    vec4 high = textureGather(DepthSampler, texCoord + 0.5 * pixel);
    vec2 bend = abs(vec2(low.x + high.z, low.z + high.x) - 2.0 * low.y);
    if (max(bend.x, bend.y) <= 1.0E-4 * low.y) {
        discard;
    }

    float m = luma(texCoord);
    float n = luma(texCoord - y);
    float s = luma(texCoord + y);
    float w = luma(texCoord - x);
    float e = luma(texCoord + x);
    float highest = max(m, max(max(n, s), max(w, e)));
    float contrast = highest - min(m, min(min(n, s), min(w, e)));
    if (contrast < max(0.03, highest * 0.1)) {
        discard;
    }

    float nw = luma(texCoord - x - y);
    float ne = luma(texCoord + x - y);
    float sw = luma(texCoord - x + y);
    float se = luma(texCoord + x + y);
    float alongX = 2.0 * abs(n + s - 2.0 * m) + abs(nw + sw - 2.0 * w) + abs(ne + se - 2.0 * e);
    float alongY = 2.0 * abs(w + e - 2.0 * m) + abs(nw + ne - 2.0 * n) + abs(sw + se - 2.0 * s);
    bool horizontal = alongX >= alongY;
    vec2 across = horizontal ? y : x;
    vec2 along = horizontal ? x : y;

    // The edge runs between this pixel and the neighbour that differs more.
    float before = (horizontal ? n : w) - m;
    float after = (horizontal ? s : e) - m;
    float side = abs(before) >= abs(after) ? -1.0 : 1.0;
    float step = side < 0.0 ? before : after;

    // Details thinner than a pixel are not part of any longer edge.
    float around = (2.0 * (n + s + w + e) + nw + ne + sw + se) / 12.0;
    float thin = smoothstep(0.0, 1.0, clamp(abs(around - m) / contrast, 0.0, 1.0));
    float covered = 0.5 * thin * thin;

    // Look along the edge both ways for where it ends. From far to near, so the nearest end counts; always all of it, because branches cost more here.
    float middle = m + 0.5 * step;
    vec2 edge = texCoord + 0.5 * side * across;
    float left = 8.0;
    float right = 8.0;
    float leftEnd = 0.0;
    float rightEnd = 0.0;
    for (float reach = 8.0; reach >= 1.0; reach *= 0.5) {
        float back = luma(edge - reach * along) - middle;
        float ahead = luma(edge + reach * along) - middle;
        if (abs(back) >= 0.25 * abs(step)) {
            left = reach;
            leftEnd = back;
        }
        if (abs(ahead) >= 0.25 * abs(step)) {
            right = reach;
            rightEnd = ahead;
        }
    }
    // The nearer to the end where the edge turns towards this pixel, the more of the other side covers it.
    if (((left < right ? leftEnd : rightEnd) < 0.0) == (step > 0.0)) {
        covered = max(covered, 0.5 - min(left, right) / (left + right));
    }
    fragColor = vec4(textureLod(InSampler, texCoord + covered * side * across, 0.0).rgb, 1.0);
}
