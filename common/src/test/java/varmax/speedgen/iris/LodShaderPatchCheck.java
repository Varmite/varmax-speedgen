package varmax.speedgen.iris;

/** Patches a small program written the way Iris hands them over. Run by lodCheck. */
public final class LodShaderPatchCheck {
	static final String VERTEX = """
		#version 330 core
		#extension GL_ARB_shading_language_packing : enable
		layout(std140) uniform iris_Projection { mat4 iris_ProjMat; };
		layout(std140) uniform iris_Globals { ivec3 CameraBlockPos; float GlintAlpha; vec3 CameraOffset; float GameTime; vec2 ScreenSize; int MenuBlurRadius; int UseRgss; } iris_globalInfo;
		in vec3 iris_Position;
		layout(location = 3) in vec2 iris_UV0;
		in ivec2 iris_UV2;
		in vec4 iris_Color;
		in vec3 iris_Normal;
		in vec4 mc_Entity;
		in vec4 mc_midTexCoord;
		in vec4 at_tangent;
		in float iris_LineWidth;
		out vec2 uv;
		out vec4 color;
		out vec3 normal;
		void irisMain() {
			uv = iris_UV0 + mc_midTexCoord.xy + vec2(iris_UV2);
			color = iris_Color * mc_Entity.x * at_tangent;
			normal = iris_Normal;
			gl_Position = iris_ProjMat * vec4(iris_Position, 1.0);
			if (color.a < 0.0) return;
		}
		void main() { irisMain(); gl_Position.z = 0.5 * (gl_Position.w - gl_Position.z); }
		""";
	static final String FRAGMENT = """
		#version 330 core
		layout(std140) uniform iris_Globals { ivec3 CameraBlockPos; float GlintAlpha; vec3 CameraOffset; float GameTime; vec2 ScreenSize; int MenuBlurRadius; int UseRgss; } iris_globalInfo;
		uniform sampler2D gtexture;
		uniform sampler2D normals;
		uniform sampler2D specular;
		uniform sampler2D noisetex;
		in vec2 uv;
		in vec4 color;
		in vec3 normal;
		vec2 dcdx = dFdx(uv);
		vec4 textureAF(sampler2D atlas, vec2 at) { return texture(atlas, at); }
		layout(location = 0) out vec4 result;
		void main() {
			result = texture(gtexture, uv) * color + textureGrad(gtexture, uv, dcdx, dcdx) + textureLod( gtexture, uv, 0.0) + texture(gtexture, uv, -1.0) + textureAF(gtexture, uv);
			result += texture(normals, uv) + textureLod(specular, uv, 0.0) + texture(noisetex, uv) + vec4(normal, 1.0);
		}
		""";

	public static void main(final String[] args) {
		for (boolean water : new boolean[]{false, true}) {
			String vertex = LodShaderPatch.vertex(VERTEX, water, true);
			String fragment = LodShaderPatch.fragment(FRAGMENT, water);
			for (String text : new String[]{vertex, fragment}) {
				check(text.startsWith("#version 330 core"), "version comes first");
				check(text.split("void main\\(", -1).length == 2, "one main");
				check(text.contains("void sg_main("), "the pack's main is kept");
			}
			check(!vertex.matches("(?s).*\\bin\\s+\\w+\\s+(iris_|mc_|at_).*"), "no attributes left");
			check(vertex.contains("iris_UV2 = ivec2(vec4("), "attributes keep their type");
			check(!vertex.contains("iris_LineWidth = float(vec4"), "unknown attributes stay zero");
			check(!vertex.contains("GROW") && !vertex.contains("ASSIGN}") && !vertex.contains("PULL"), "nothing left to fill in");
			check(!fragment.matches("(?s).*\\b(texture|textureLod|textureGrad|textureAF)\\s*\\(\\s*(gtexture|normals|specular)\\b.*"), "every read is ours");
			check(fragment.contains("texture(noisetex"), "other textures are left alone");
		}
		System.out.println("Shader patch: ok");
	}

	static String depth() {
		return LodShaderPatch.depth();
	}

	private static void check(final boolean passed, final String what) {
		if (!passed) {
			throw new AssertionError(what);
		}
	}
}
