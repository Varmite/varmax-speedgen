package varmax.speedgen.iris;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.pipeline.transform.TransformPatcher;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.texture.TextureStage;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import varmax.speedgen.LodRenderer;

/** Draws LODs with a shader pack's own programs for terrain and water, so they get the same light, fog and reflections as chunks. Only loaded with Iris. */
public final class IrisLods {
	private static final Logger LOGGER = LogUtils.getLogger();

	/** Mixed into Iris's pipeline, of which there is one per pack and dimension. */
	public interface Holder {
		@Nullable ExtendedShader speedgen$shader(Kind kind);
	}

	/** Land comes twice: first only its depth, so that the pack's expensive light is worked out just for what stays in sight. */
	public enum Kind {
		LAND, WATER, DEPTH
	}

	private IrisLods() {
	}

	/** Null without a shader pack. */
	public static LodRenderer.@Nullable ShaderPack pack() {
		if (!(Iris.getPipelineManager().getPipelineNullable() instanceof Holder pipeline)) {
			return null;
		}
		WorldRenderingSettings settings = WorldRenderingSettings.INSTANCE;
		return new LodRenderer.ShaderPack(
			pipeline.speedgen$shader(Kind.LAND) != null, pipeline.speedgen$shader(Kind.WATER) != null, id(settings, Blocks.WATER.defaultBlockState()), id(settings, Blocks.LAVA.defaultBlockState()),
			!settings.shouldDisableDirectionalShading(), settings.shouldUseSeparateAo()
		);
	}

	private static int id(final WorldRenderingSettings settings, final BlockState state) {
		Object2IntMap<BlockState> ids = settings.getBlockStateIds();
		return ids == null ? -1 : ids.getOrDefault(state, -1);
	}

	/** Null if the pack has nothing that could draw LODs. */
	public static @Nullable ExtendedShader create(final IrisRenderingPipeline pipeline, final ProgramFallbackResolver resolver, final Kind kind) {
		boolean water = kind == Kind.WATER;
		ProgramId id = water ? ProgramId.Water : ProgramId.TerrainSolid;
		ShaderKey key = water ? ShaderKey.SODIUM_TERRAIN_TRANSLUCENT : ShaderKey.SODIUM_TERRAIN_SOLID;
		String name = "speedgen_" + kind.name().toLowerCase(Locale.ROOT);
		try {
			ProgramSource source = resolver.resolveNullable(id);
			if (source == null || source.getGeometrySource().isPresent() || source.getTessControlSource().isPresent() || source.getTessEvalSource().isPresent()) {
				LOGGER.warn("This shader pack draws terrain in a way that leaves no distant terrain ({})", name);
				return null;
			}
			// Land that sets its own depth would fail the test against the depth drawn first, so it goes without.
			if (kind == Kind.DEPTH && source.getFragmentSource().orElseThrow().contains("gl_FragDepth")) {
				return null;
			}
			AlphaTest alpha = source.getDirectives().getAlphaTestOverride().orElse(key.getAlphaTest());
			BlendModeOverride blend = source.getDirectives().getBlendModeOverride().orElse(id.getBlendModeOverride());
			// Colour, texture, no overlay, light, normal.
			ShaderAttributeInputs inputs = new ShaderAttributeInputs(true, true, false, true, true);
			Map<PatchShaderType, String> sources = new EnumMap<>(PatchShaderType.class);
			TransformPatcher.patchVanilla(
				name, source.getVertexSource().orElseThrow(), null, null, null, source.getFragmentSource().orElseThrow(), alpha, false, false, false, inputs,
				pipeline.getTextureMap(), pipeline.getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW)
			).forEach((stage, text) -> {
				if (text != null) {
					sources.put(stage, stage == PatchShaderType.VERTEX ? LodShaderPatch.vertex(text, water, RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) : kind == Kind.DEPTH ? LodShaderPatch.depth() : LodShaderPatch.fragment(text, water));
				}
			});
			if (kind == Kind.DEPTH) {
				return new ExtendedShader(pipeline, name, sources, null, new int[0], null, alpha, inputs, DefaultVertexFormat.POSITION, key);
			}
			return new ExtendedShader(pipeline, name, sources, source.getDirectives(), source.getDirectives().getDrawBuffers(), blend, alpha, inputs, DefaultVertexFormat.POSITION, key);
		} catch (RuntimeException e) {
			LOGGER.warn("There is no distant terrain with this shader pack ({})", name, e);
			return null;
		}
	}

	/** Compiles at once, so that a pack this does not work with only loses its LODs. */
	public static @Nullable ExtendedShader prepare(final @Nullable ExtendedShader shader, final Set<ExtendedShader> loaded) {
		if (shader == null) {
			return null;
		}
		try {
			shader.prepare();
			Iris.getRenderBackend().finishCompilation();
			// Closes it together with the pack.
			loaded.add(shader);
			return shader;
		} catch (RuntimeException e) {
			LOGGER.warn("There is no distant terrain with this shader pack ({})", shader.getName(), e);
			shader.close();
			return null;
		}
	}
}
