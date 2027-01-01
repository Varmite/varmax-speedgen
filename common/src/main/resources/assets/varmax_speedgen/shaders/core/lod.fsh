#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>

// One byte per chunk column, wrapping every 128 chunks: how far its real terrain has taken over from LODs.
layout(std140) uniform LodMask {
    uvec4 Chunks[1024];
    // For real chunks, see ShaderManagerMixin.
    ivec4 Camera;
};

uniform sampler2D Sampler0;

#ifndef SOLID
layout(location = 0) in vec3 position;
#endif
#ifdef FLAT
layout(location = 1) in vec2 shadeAndHaze;
layout(location = 2) flat in vec3 flatColor;
#else
layout(location = 1) in vec4 uvHazeShade;
layout(location = 2) flat in uvec4 material;
layout(location = 3) flat in vec4 lightAndFade;
#endif

layout(location = 0) out vec4 fragColor;

#ifndef FLAT
// Repeats one sprite of the block atlas once per block, clamped so neighbouring sprites do not bleed in. Position and result are in texels of the sprite.
vec4 sampleSprite(uint origin, vec2 size, vec2 texel, float lod) {
    vec2 inset = min(vec2(0.5 * exp2(lod)), 0.5 * size);
    vec2 start = vec2(origin & 0xFFFFu, origin >> 16u) / 65536.0;
    return textureLod(Sampler0, start + clamp(texel, inset, size - inset) * TextureMat[1].xy, lod);
}

vec4 surfaceColor() {
    vec3 tint = vec3((material.w >> 24u) & 255u, (material.w >> 16u) & 255u, (material.w >> 8u) & 255u) / 255.0;
    if ((material.w & 31u) == 0u) {
        return vec4(tint, 1.0);
    }
    vec2 size = vec2(material.y & 0xFFFFu, material.y >> 16u);
    // The mip level comes from the unwrapped position, or every block edge would show.
    vec2 blockUv = uvHazeShade.xy;
    vec2 du = dFdx(blockUv) * size;
    vec2 dv = dFdy(blockUv) * size;
    float across = dot(du, du);
    float down = dot(dv, dv);
    vec2 perPixel = du * du + dv * dv;
    float largest = max(perPixel.x, perPixel.y);
    vec2 texel = fract(blockUv) * size;
    float smoothing = 1.0;
    // As in Sodium's block_layer_opaque.fsh: hard texel edges up close, which RGSS blends into smooth ones when texels get smaller than pixels. Most LODs are past that, and skipping it here saves a lot.
    if (largest < 4.0) {
        vec2 center = round(texel) - 0.5;
        vec2 sharp = center + clamp((texel - center - 0.5) / sqrt(max(perPixel, 1.0E-12)) + 0.5, 0.0, 1.0);
        smoothing = UseRgss == 1 ? smoothstep(1.0, 2.0, sqrt(largest)) : 0.0;
        texel = mix(sharp, texel, smoothing);
    }
    float footprint = UseRgss == 1 ? mix(max(across, down), sqrt(across * down), smoothing) : max(across, down);
    float lod = clamp(0.5 * log2(max(footprint, 1.0)), 0.0, log2(size.x));
    vec4 base = sampleSprite(material.x, size, texel, lod);
#ifdef PLANTS
    if (base.a < 0.5) {
        discard;
    }
    return vec4(base.rgb * tint, 1.0);
#endif
    vec3 color = base.rgb * ((material.w & 2u) != 0u ? tint : vec3(1.0));
#ifdef TRANSLUCENT
    return vec4(base.rgb * tint, base.a);
#endif
    if ((material.w & 8u) != 0u) {
        return vec4(base.rgb * tint, 1.0);
    }
    // Leaves are drawn solid; their gaps show the darker inside of the crown.
    color *= mix(0.6, 1.0, base.a);
    if ((material.w & 4u) != 0u) {
        vec4 overlay = sampleSprite(material.z, size, texel, lod);
        color = mix(color, overlay.rgb * tint, overlay.a);
    }
    return vec4(color, 1.0);
}
#endif

void main() {
    // Finished tiles away from real chunks never discard, which lets the GPU skip hidden pixels early.
#ifndef SOLID
    float fade = lightAndFade.a;
    // Interleaved gradient noise: a tile fading in takes exactly the pixels the one fading out gives up.
    float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    if (fade >= 0.0 ? noise >= fade : noise < 1.0 + fade) {
        discard;
    }
    if (ColorModulator.w > 0.0) {
        uint direction = (material.w >> 5u) & 7u;
        vec3 cellPos = position + 0.05 * vec3(direction == 3u ? 1.0 : direction == 4u ? -1.0 : 0.0, direction == 0u ? -1.0 : direction == 5u ? 1.0 : 0.0, direction == 1u ? 1.0 : direction == 2u ? -1.0 : 0.0);
        ivec3 section = (ivec3(floor(cellPos - CameraOffset)) + CameraBlockPos) >> 4;
        // Same test as Sodium's OcclusionCuller: loaded sections past the render distance, also straight down, are not drawn.
        vec3 low = vec3(section * 16 - CameraBlockPos) + CameraOffset - 1.0;
        vec3 nearest = max(low, min(low + 18.0, 0.0));
        if (length(nearest.xz) < ColorModulator.z && abs(nearest.y) < ColorModulator.z) {
            ivec2 chunk = section.xz & 127;
            int index = chunk.x * 128 + chunk.y;
            uint covered = (Chunks[index >> 4][(index >> 2) & 3] >> uint((index & 3) * 8)) & 255u;
            if (noise * 255.0 < float(covered)) {
                discard;
            }
        }
    }
#endif
#ifdef FLAT
    fragColor = vec4(mix(flatColor * shadeAndHaze.x, FogColor.rgb, shadeAndHaze.y), 1.0);
#else
    vec4 color = surfaceColor();
    fragColor = vec4(mix(color.rgb * lightAndFade.rgb * uvHazeShade.w, FogColor.rgb, uvHazeShade.z), color.a);
#endif
}
