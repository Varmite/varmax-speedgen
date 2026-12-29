#version 330
#extension GL_ARB_separate_shader_objects : require

// Puts the smoothed pixels over the picture. The rest of their layer is empty, which is far cheaper than copying the whole picture.
uniform sampler2D InSampler;

layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = texelFetch(InSampler, ivec2(gl_FragCoord.xy), 0);
    if (fragColor.a == 0.0) {
        discard;
    }
}
