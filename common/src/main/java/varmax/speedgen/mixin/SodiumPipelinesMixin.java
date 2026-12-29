package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import java.util.IdentityHashMap;
import java.util.Map;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.SodiumTerrainPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodRenderer;

/** Gives each of Sodium's shaders a second version that leaves out the pixels LODs still take, see {@link ShaderManagerMixin}. */
@Mixin(value = SodiumTerrainPipelines.class, remap = false)
abstract class SodiumPipelinesMixin {
	@Unique
	private static final BindGroupLayout speedgen$MASK = BindGroupLayout.builder().withUniform("LodMask", UniformType.UNIFORM_BUFFER).build();
	@Unique
	private static final Map<RenderPipeline, RenderPipeline> speedgen$dissolving = new IdentityHashMap<>();

	@WrapOperation(method = "createShader", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderPipeline$Builder;build()Lcom/mojang/blaze3d/pipeline/RenderPipeline;"))
	private static RenderPipeline speedgen$create(final RenderPipeline.Builder builder, final Operation<RenderPipeline> build) {
		RenderPipeline plain = build.call(builder);
		speedgen$dissolving.put(plain, build.call(builder.withBindGroupLayout(speedgen$MASK).withShaderDefine("SPEEDGEN_DISSOLVE")));
		return plain;
	}

	@ModifyReturnValue(method = "compileProgram", at = @At("RETURN"))
	private static RenderPipeline speedgen$choose(final RenderPipeline plain) {
		return LodRenderer.INSTANCE.isDissolving() ? speedgen$dissolving.get(plain) : plain;
	}
}
