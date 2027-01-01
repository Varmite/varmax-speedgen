package varmax.speedgen.iris;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes a shader pack's terrain program, as Iris has translated it, read LODs: its vertex attributes come from our buffers, and its texture reads repeat one sprite per block.
 * The pack gets texture positions that run on past the sprite, with their middle in the same place, so what it works out from them stays right.
 */
final class LodShaderPatch {
	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(");
	private static final Pattern HEAD = Pattern.compile("(?m)^\\s*#\\s*(?:version|extension)\\b.*$");
	private static final Pattern ATTRIBUTE = Pattern.compile("(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?in\\s+(?:(?:highp|mediump|lowp)\\s+)?(\\w+)\\s+(\\w+)\\s*;");
	private static final Pattern READ = Pattern.compile("\\b(texture|textureLod|textureGrad|textureAF)\\s*\\(\\s*(gtexture|tex|normals|specular)\\b(?!\\s*\\()");

	/** Every value is a vec4, of which the attribute's type takes as much as it holds. */
	private static final Map<String, String> ATTRIBUTES = Map.of(
		"iris_Position", "vec4(pos, 1.0)",
		"iris_UV0", "vec4(origin + blockUv * unit, 0.0, 1.0)",
		"mc_midTexCoord", "vec4(origin + midUv * unit, 0.0, 1.0)",
		"iris_UV2", "vec4(glowing ? 240.0 : 0.0, glowing ? 240.0 : round(240.0 * sky), 0.0, 0.0)",
		"iris_Color", "sg_Fades[2].w > 0.5 ? vec4(tint, max(light, 0.11)) : vec4(tint * light, 1.0)",
		"iris_Normal", "vec4(normal, 0.0)",
		"at_tangent", "tangent",
		// Only fluids: waving leaves and grass would tear faces that span many blocks.
		"mc_Entity", "vec4(glowing ? sg_Fades[2].y : fluid ? sg_Fades[2].x : -1.0, 0.0, 0.0, 1.0)"
	);

	/** As in lod.vsh: sg_Fades holds {@code fades} of LodRenderer and sg_Settings the ColorModulator. */
	private static final String TILE = """

		layout(std140) uniform LodTile { mat4 sg_ModelView; mat4 sg_Fades; vec4 sg_Settings; vec3 sg_Offset; };
		%1$s vec3 sg_pos;
		%1$s vec2 sg_uv;
		flat %1$s uvec4 sg_material;
		flat %1$s float sg_fade;
		bool sg_tinted(uint flags) { return (flags & 24u) != 0u || (flags & 6u) == 2u; }
		""";

	/** Must match lod.vsh. */
	private static final String FETCH = """

		uniform usamplerBuffer LodQuads;
		uniform usamplerBuffer LodMaterials;
		uint sg_corners(int d) { return d == 0 ? 2034u : d == 1 ? 720u : d == 2 ? 2493u : d == 3 ? 180u : d == 4 ? 3033u : 2376u; }
		void sg_fetch() {
			uvec4 quad = texelFetch(LodQuads, gl_VertexID >> 2);
			int d = int(quad.x >> 28u) & 7;
			int v = (gl_VertexID + int(quad.x >> 31u)) & 3;
			int id = int(quad.w & 0xFFFFu);
			uvec4 m = id == 0 ? uvec4(0u) : texelFetch(LodMaterials, id);
			bool fluid = (m.w & 8u) != 0u;
			bool glowing = (m.w & 24u) == 24u;
			float light = float(v == 0 ? quad.y >> 24u : v == 1 ? quad.z >> 24u : v == 2 ? (quad.w >> 16u) & 255u : quad.w >> 24u) / 255.0;
			// Packs want the light of the sky apart from what corners lose. Corners only get darker, so the brightest one tells the light. Models have no dark corners.
			float full = d != 6 && sg_Settings.x > 1.5 ? 225.0 : 255.0;
			light = min(light * 255.0 / full, 1.0);
			float bright = d == 6 ? light : min(float(max(max(quad.y >> 24u, quad.z >> 24u), max((quad.w >> 16u) & 255u, quad.w >> 24u))) / full, 1.0);
			light = clamp(light / max(bright, 0.004), 0.2, 1.0);
			// About the inverse of LodLight.brightness.
			float open = clamp((bright - 0.095) / 0.905, 0.0, 1.0);
			float sky = open * (1.45 - 0.45 * open);
			float bottom = float(int(quad.y << 20u) >> 20);
			float top = float(int(quad.y << 8u) >> 20);
			vec3 pos;
			vec2 blockUv;
			vec2 midUv;
			uvec2 part;
			vec3 normal = vec3(0.0, 1.0, 0.0);
			vec4 tangent = vec4(1.0, 0.0, 0.0, 1.0);
			if (d == 6) {
				uvec4 corner = texelFetch(LodMaterials, id + 1 + v);
				vec3 block = vec3(quad.x & 255u, bottom, (quad.x >> 8u) & 255u);
				vec2 shift = (vec2((quad.x >> 16u) & 31u, (quad.x >> 21u) & 31u) - 15.0) / 60.0;
				float height = top - bottom;
				blockUv = vec2(corner.w & 0xFFFFu, corner.w >> 16u) / 65535.0 * vec2(1.0, height);
				midUv = vec2(0.5, 0.5 * height);
				pos = block + uintBitsToFloat(corner.xyz) * vec3(1.0, height, 1.0) + vec3(shift.x, 0.0, shift.y) + sg_Offset;
				// Packs light plants like the ground. Other faces are drawn from both sides, so theirs point at the viewer.
				if (m.z == 0u) {
					vec3 a = uintBitsToFloat(texelFetch(LodMaterials, id + 3).xyz) - uintBitsToFloat(texelFetch(LodMaterials, id + 1).xyz);
					vec3 b = uintBitsToFloat(texelFetch(LodMaterials, id + 4).xyz) - uintBitsToFloat(texelFetch(LodMaterials, id + 2).xyz);
					vec3 n = cross(a, b);
					if (dot(n, n) > 1.0E-12) {
						normal = normalize(faceforward(n, pos, n));
						tangent = vec4(abs(normal.x) > 0.5 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0), normal.y > 0.5 || normal.z > 0.5 || normal.x < -0.5 ? 1.0 : -1.0);
					}
				}
				part = uvec2(block.xz / (32.0 * sg_Settings.x));
			} else {
				uint bits = sg_corners(d) >> uint(v * 3);
				vec3 corner = vec3(bits & 1u, (bits >> 1u) & 1u, (bits >> 2u) & 1u);
				uvec2 cell = uvec2(quad.x & 127u, (quad.x >> 7u) & 127u);
				vec2 size = vec2((quad.x >> 14u) & 127u, (quad.x >> 21u) & 127u);
				vec3 local = vec3((float(cell.x) + corner.x * size.x) * sg_Settings.x, mix(bottom, top, corner.y), (float(cell.y) + corner.z * size.y) * sg_Settings.x);
				vec3 middle = vec3((float(cell.x) + 0.5 * size.x) * sg_Settings.x, 0.5 * (bottom + top), (float(cell.y) + 0.5 * size.y) * sg_Settings.x);
				bool level = d == 0 || d == 5;
				blockUv = level ? local.xz : vec2(d <= 2 ? local.x : local.z, -local.y);
				midUv = level ? middle.xz : vec2(d <= 2 ? middle.x : middle.z, -middle.y);
				pos = local + sg_Offset;
				if (fluid) {
					pos.y -= 0.111;
				}
				GROW
				normal = d == 0 ? vec3(0.0, 1.0, 0.0) : d == 1 ? vec3(0.0, 0.0, -1.0) : d == 2 ? vec3(0.0, 0.0, 1.0) : d == 3 ? vec3(-1.0, 0.0, 0.0) : d == 4 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, -1.0, 0.0);
				tangent = vec4(d == 3 || d == 4 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0), d == 0 || d == 2 || d == 3 ? 1.0 : -1.0);
				if (sg_Fades[2].z > 0.5) {
					light *= d == 0 ? 1.0 : d <= 2 ? 0.8 : d <= 4 ? 0.6 : 0.5;
				}
				part = cell >> 5u;
			}
			light = glowing ? 1.0 : min(light, 1.0);
			// Packs expect tints here, and some take the colour of water from nothing else. Only grass blocks mix theirs into the texture, as part of it stays as it is.
			vec3 tint = sg_tinted(m.w) ? vec3((quad.z >> 16u) & 255u, (quad.z >> 8u) & 255u, quad.z & 255u) / 255.0 : vec3(1.0);
			vec2 origin = vec2(m.x & 0xFFFFu, m.x >> 16u) / 65536.0;
			vec2 unit = ((m.w & 31u) == 0u ? vec2(16.0) : vec2(m.y & 0xFFFFu, m.y >> 16u)) * sg_Fades[1].xy;
			sg_pos = pos;
			sg_uv = blockUv;
			sg_fade = sg_Fades[0][part.x + 2u * part.y];
			sg_material = uvec4(m.xyz, m.w | uint(d) << 5u | quad.z << 8u);
		ASSIGN}
		void main() {
			sg_fetch();
			sg_main();
			PULL
		}
		""";

	private static final String GROW = """
		vec3 along = vec3(d == 3 || d == 4 ? 0.0 : 1.0, level ? 0.0 : 1.0, d == 1 || d == 2 ? 0.0 : 1.0);
		pos += (corner * 2.0 - 1.0) * along * length(pos) / (iris_ProjMat[1][1] * iris_globalInfo.ScreenSize.y);
		""";

	/** Must match surfaceColor in lod.fsh, except that transparency is left to the pack's own test. */
	private static final String SAMPLE = """
		float sg_lod = 0.0;
		vec2 sg_perPixel = vec2(1.0);
		vec2 sg_size() { return (sg_material.w & 31u) == 0u ? vec2(16.0) : vec2(sg_material.y & 0xFFFFu, sg_material.y >> 16u); }
		void sg_measure() {
			vec2 size = sg_size();
			vec2 du = dFdx(sg_uv) * size;
			vec2 dv = dFdy(sg_uv) * size;
			sg_perPixel = du * du + dv * dv;
			sg_lod = 0.5 * log2(max(max(dot(du, du), dot(dv, dv)), 1.0));
		}
		vec4 sg_sprite(sampler2D atlas, uint sprite, vec2 uv, float lod) {
			vec2 size = sg_size();
			vec2 origin = vec2(sg_material.x & 0xFFFFu, sg_material.x >> 16u) / 65536.0;
			lod = clamp(lod, 0.0, log2(size.x));
			vec2 texel = fract((uv - origin) / (size * sg_Fades[1].xy)) * size;
			if (max(sg_perPixel.x, sg_perPixel.y) < 4.0) {
				vec2 center = round(texel) - 0.5;
				texel = center + clamp((texel - center - 0.5) / sqrt(max(sg_perPixel, 1.0E-12)) + 0.5, 0.0, 1.0);
			}
			vec2 inset = min(vec2(0.5 * exp2(lod)), 0.5 * size);
			return textureLod(atlas, vec2(sprite & 0xFFFFu, sprite >> 16u) / 65536.0 + clamp(texel, inset, size - inset) * sg_Fades[1].xy, lod);
		}
		vec4 sg_textureLod(sampler2D atlas, vec2 uv, float lod) {
			uint w = sg_material.w;
			vec3 tint = vec3((w >> 24u) & 255u, (w >> 16u) & 255u, (w >> 8u) & 255u) / 255.0;
			if ((w & 31u) == 0u) {
				return vec4(tint, 1.0);
			}
			vec4 base = sg_sprite(atlas, sg_material.x, uv, lod);
			if ((w & 24u) == 16u) {
				if (base.a < 0.5) {
					discard;
				}
				return vec4(base.rgb, 1.0);
			}
			if ((w & 8u) != 0u || SG_BLENDED) {
				return vec4(base.rgb, SG_BLENDED ? base.a : 1.0);
			}
			vec3 color = base.rgb * ((w & 6u) == 6u ? tint : vec3(1.0)) * mix(0.6, 1.0, base.a);
			if ((w & 4u) != 0u) {
				vec4 overlay = sg_sprite(atlas, sg_material.z, uv, lod);
				color = mix(color, overlay.rgb * tint, overlay.a);
			}
			return vec4(color, 1.0);
		}
		vec4 sg_texture(sampler2D atlas, vec2 uv) { return sg_textureLod(atlas, uv, sg_lod); }
		vec4 sg_texture(sampler2D atlas, vec2 uv, float bias) { return sg_textureLod(atlas, uv, sg_lod); }
		vec4 sg_textureGrad(sampler2D atlas, vec2 uv, vec2 dx, vec2 dy) { return sg_textureLod(atlas, uv, sg_lod); }
		// Complementary's own, for its anisotropic filter.
		vec4 sg_textureAF(sampler2D atlas, vec2 uv) { return sg_textureLod(atlas, uv, sg_lod); }
		vec4 sgp_textureLod(vec4 none, sampler2D atlas, vec2 uv, float lod) { return (sg_material.w & 31u) == 0u ? none : sg_sprite(atlas, sg_material.x, uv, lod); }
		vec4 sgp_texture(vec4 none, sampler2D atlas, vec2 uv) { return sgp_textureLod(none, atlas, uv, sg_lod); }
		vec4 sgp_texture(vec4 none, sampler2D atlas, vec2 uv, float bias) { return sgp_textureLod(none, atlas, uv, sg_lod); }
		vec4 sgp_textureGrad(vec4 none, sampler2D atlas, vec2 uv, vec2 dx, vec2 dy) { return sgp_textureLod(none, atlas, uv, sg_lod); }
		""";

	/** Must match main in lod.fsh. */
	private static final String DISCARD = """

		layout(std140) uniform LodMask { uvec4 Chunks[1024]; ivec4 Camera; };
		void sg_discard() {
			float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
			if (sg_fade >= 0.0 ? noise >= sg_fade : noise < 1.0 + sg_fade) {
				discard;
			}
			if (sg_Settings.w > 0.0) {
				uint d = (sg_material.w >> 5u) & 7u;
				vec3 cellPos = sg_pos + 0.05 * vec3(d == 3u ? 1.0 : d == 4u ? -1.0 : 0.0, d == 0u ? -1.0 : d == 5u ? 1.0 : 0.0, d == 1u ? 1.0 : d == 2u ? -1.0 : 0.0);
				ivec3 section = (ivec3(floor(cellPos - iris_globalInfo.CameraOffset)) + iris_globalInfo.CameraBlockPos) >> 4;
				vec3 low = vec3(section * 16 - iris_globalInfo.CameraBlockPos) + iris_globalInfo.CameraOffset - 1.0;
				vec3 nearest = max(low, min(low + 18.0, 0.0));
				if (length(nearest.xz) < sg_Settings.z && abs(nearest.y) < sg_Settings.z) {
					ivec2 chunk = section.xz & 127;
					int index = chunk.x * 128 + chunk.y;
					uint covered = (Chunks[index >> 4][(index >> 2) & 3] >> uint((index & 3) * 8)) & 255u;
					if (noise * 255.0 < float(covered)) {
						discard;
					}
				}
			}
		}
		""";

	private static final String DEPTH = """
		#version 330 core
		layout(std140) uniform iris_Globals { ivec3 CameraBlockPos; float GlintAlpha; vec3 CameraOffset; float GameTime; vec2 ScreenSize; int MenuBlurRadius; int UseRgss; } iris_globalInfo;
		""";

	private LodShaderPatch() {
	}

	static String vertex(final String pack, final boolean water, final boolean depthFromZero) {
		StringBuilder assign = new StringBuilder();
		String text = ATTRIBUTE.matcher(rename(pack)).replaceAll(found -> {
			String type = found.group(1);
			String value = ATTRIBUTES.get(found.group(2));
			if (value != null) {
				assign.append('\t').append(found.group(2)).append(" = ").append(type).append('(').append(value).append(");\n");
			}
			// What LODs do not have is zero.
			return "\n" + type + " " + found.group(2) + " = " + type + "(0);";
		});
		// The depth of land comes from two programs, which have to agree exactly.
		return insert(text, TILE.formatted("out") + "invariant gl_Position;\n") + FETCH
			// Blended faces would show where they overlap.
			.replace("GROW", water ? "" : GROW)
			.replace("ASSIGN", assign)
			// Depth is reversed here, as in lod.vsh. Packs work with the other direction, which far away leaves only a few bits of it, so it is worked out anew.
			.replace("PULL", depthFromZero ? "gl_Position.z = (iris_ProjMat[3][2] - iris_ProjMat[2][2] * gl_Position.w) * (1.0 + sg_Settings.w);" : "gl_Position.z += (gl_Position.z + gl_Position.w) * sg_Settings.w;");
	}

	static String fragment(final String pack, final boolean water) {
		// shortcut: a pack's own function that calls its sampler "tex" but reads another texture gets ours, look for the function's calls if a pack shows that.
		String text = READ.matcher(rename(pack)).replaceAll(found -> Matcher.quoteReplacement(switch (found.group(2)) {
			case "normals" -> "sgp_" + found.group(1) + "(vec4(0.5, 0.5, 1.0, 1.0), normals";
			case "specular" -> "sgp_" + found.group(1) + "(vec4(0.0), specular";
			default -> "sg_" + found.group(1) + "(" + found.group(2);
		}));
		return insert(text, TILE.formatted("in") + SAMPLE.replace("SG_BLENDED", Boolean.toString(water))) + DISCARD + "void main() { sg_measure(); sg_discard(); sg_main(); }\n";
	}

	/** Only leaves out the same pixels. */
	static String depth() {
		return insert(DEPTH, TILE.formatted("in")) + DISCARD + "void main() { sg_discard(); }\n";
	}

	private static String rename(final String pack) {
		return MAIN.matcher(pack).replaceAll("void sg_main(");
	}

	/** After the lines that have to come first. */
	private static String insert(final String text, final String addition) {
		int at = 0;
		for (Matcher head = HEAD.matcher(text); head.find();) {
			at = head.end();
		}
		return text.substring(0, at) + addition + text.substring(at);
	}
}
