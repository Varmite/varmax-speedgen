#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

// Per tile: ModelOffset is the tile origin relative to the camera, ColorModulator.x its blocks per cell, .y the haze distance, .z the render distance in blocks, .w how far to pull it in front of real chunks. TextureMat[0] is how visible each quarter of the tile is, negative while fading out; TextureMat[1].xy is the size of a texel in the block atlas.
uniform usamplerBuffer LodQuads;
uniform usamplerBuffer LodMaterials;
uniform sampler2D Sampler2;

// As few outputs as possible: writing them is what costs integrated graphics the most.
#ifndef SOLID
layout(location = 0) out vec3 position;
#endif
#ifdef FLAT
// Land without textures: brightness, how much haze covers it, and its colour in the light of the sky.
layout(location = 1) out vec2 shadeAndHaze;
layout(location = 2) flat out vec3 flatColor;
#else
// Texture position in blocks, how much haze covers the land, brightness.
layout(location = 1) out vec4 uvHazeShade;
// x to z as in LodMaterials, w: flags in bits 0 to 4, face direction in 5 to 7, tint above.
layout(location = 2) flat out uvec4 material;
layout(location = 3) flat out vec4 lightAndFade;
#endif

// For each direction (up, north, south, west, east, down): x, y and z bits of the box corner each of the 4 vertices sits on.
// Selected with comparisons, because indexing constant arrays is slow on integrated Intel graphics.
uint cornerBits(int direction) {
    return direction == 0 ? 2034u : direction == 1 ? 720u : direction == 2 ? 2493u : direction == 3 ? 180u : direction == 4 ? 3033u : 2376u;
}

void main() {
    uvec4 quad = texelFetch(LodQuads, gl_VertexIndex >> 2);
    int direction = int(quad.x >> 28u) & 7;
    int vertex = (gl_VertexIndex + int(quad.x >> 31u)) & 3;
    int id = int(quad.w & 0xFFFFu);
#ifdef FLAT
    const bool fluid = false;
    const bool glowing = false;
#else
    material = id == 0 ? uvec4(0u) : texelFetch(LodMaterials, id);
    bool fluid = (material.w & 8u) != 0u;
    // Lava, see LodMaterials.
    bool glowing = (material.w & 24u) == 24u;
    material.w |= uint(direction) << 5u | quad.z << 8u;
#endif
    float brightness = float(vertex == 0 ? quad.y >> 24u : vertex == 1 ? quad.z >> 24u : vertex == 2 ? (quad.w >> 16u) & 255u : quad.w >> 24u) / 255.0;
    float bottom = float(int(quad.y << 20u) >> 20);
    float top = float(int(quad.y << 8u) >> 20);
    vec3 pos;
    vec2 blockUv;
    uvec2 part;

    if (direction == 6) {
        // A face of a plant's model, whose corners follow its material.
        uvec4 modelVertex = texelFetch(LodMaterials, id + 1 + vertex);
        vec3 block = vec3(quad.x & 255u, bottom, (quad.x >> 8u) & 255u);
        vec2 shift = (vec2((quad.x >> 16u) & 31u, (quad.x >> 21u) & 31u) - 15.0) / 60.0;
        // Stacked plants such as kelp are one tall face that repeats its texture.
        float height = top - bottom;
        blockUv = vec2(modelVertex.w & 0xFFFFu, modelVertex.w >> 16u) / 65535.0 * vec2(1.0, height);
        pos = block + uintBitsToFloat(modelVertex.xyz) * vec3(1.0, height, 1.0) + vec3(shift.x, 0.0, shift.y) + ModelOffset;
        part = uvec2(block.xz / (32.0 * ColorModulator.x));
    } else {
        uint bits = cornerBits(direction) >> uint(vertex * 3);
        vec3 corner = vec3(bits & 1u, (bits >> 1u) & 1u, (bits >> 2u) & 1u);
        uvec2 cell = uvec2(quad.x & 127u, (quad.x >> 7u) & 127u);
        vec2 size = vec2((quad.x >> 14u) & 127u, (quad.x >> 21u) & 127u);
        vec2 xz = (vec2(cell) + corner.xz * size) * ColorModulator.x;
        vec3 local = vec3(xz.x, mix(bottom, top, corner.y), xz.y);
        blockUv = direction == 0 || direction == 5 ? local.xz : vec2(direction <= 2 ? local.x : local.z, -local.y);
        pos = local + ModelOffset;
        // Fluids do not fill their block.
        if (fluid) {
            pos.y -= 0.111;
        }
        // Grow each quad by half a pixel at the current zoom: merged quads meet mid-edge, and rounding would let the sky sparkle through. Blended quads would show the overlap.
#ifndef TRANSLUCENT
        vec3 along = vec3(direction == 3 || direction == 4 ? 0.0 : 1.0, direction == 0 || direction == 5 ? 0.0 : 1.0, direction == 1 || direction == 2 ? 0.0 : 1.0);
        pos += (corner * 2.0 - 1.0) * along * length(pos) / (ProjMat[1][1] * ScreenSize.y);
#endif
        // Same directional shading as vanilla blocks.
        brightness *= direction == 0 ? 1.0 : direction <= 2 ? 0.8 : direction <= 4 ? 0.6 : 0.5;
        // Coarse tiles leave room for brighter edges. Must match LodMesher.COARSE_BRIGHT.
        brightness *= ColorModulator.x > 1.5 ? 255.0 / 225.0 : 1.0;
        part = cell >> 5u;
    }
#ifndef SOLID
    position = pos;
#endif
    float distance = length(pos);
    float haze = max(1.0 - exp(-distance / ColorModulator.y), linear_fog_value(distance, FogEnvironmentalStart, FogEnvironmentalEnd));
    haze = max(haze, linear_fog_value(distance, FogRenderDistanceStart, FogRenderDistanceEnd));
    vec3 light = sample_lightmap(Sampler2, vec2(glowing ? 1.0 : 0.0, 1.0)).rgb;
#ifdef FLAT
    shadeAndHaze = vec2(brightness, haze);
    flatColor = vec3((quad.z >> 16u) & 255u, (quad.z >> 8u) & 255u, quad.z & 255u) / 255.0 * light;
#else
    uvHazeShade = vec4(blockUv, haze, glowing ? 1.0 : brightness);
    lightAndFade = vec4(light, TextureMat[0][part.x + 2u * part.y]);
#endif
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    // Depth is reversed. LODs dissolve in front of a new chunk instead of flickering with it.
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    gl_Position.z *= 1.0 + ColorModulator.w;
#else
    gl_Position.z += (gl_Position.z + gl_Position.w) * ColorModulator.w;
#endif
}
