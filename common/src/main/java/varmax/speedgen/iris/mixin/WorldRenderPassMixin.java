package varmax.speedgen.iris.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import java.util.List;
import net.irisshaders.iris.mixinterface.FrontendRenderPipelineAccess;
import net.irisshaders.iris.pipeline.IrisRenderPipeline;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderPass;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import varmax.speedgen.iris.IrisLods;

@Mixin(value = WorldRenderPass.class, remap = false)
abstract class WorldRenderPassMixin {
	@Shadow
	@Final
	private IrisRenderingPipeline iris;

	/** LODs have no vertex format that Iris could look up a program by. */
	@Inject(method = "overridePipeline", at = @At("HEAD"), cancellable = true)
	private void speedgen$use(final FrontendRenderPipeline pipeline, final CallbackInfoReturnable<FrontendRenderPipeline> cir) {
		RenderPipeline source = pipeline.backendRenderPipeline() instanceof IrisRenderPipeline override ? override.source() : ((FrontendRenderPipelineAccess)(Object)pipeline).iris$getSource();
		if (source != null && source.getLocation().getNamespace().equals("varmax_speedgen")) {
			ExtendedShader shader = ((IrisLods.Holder)this.iris).speedgen$shader(
				source.getLocation().getPath().endsWith("depth") ? IrisLods.Kind.DEPTH : source.getColorTargetStates().getFirst().blendFunction().isPresent() ? IrisLods.Kind.WATER : IrisLods.Kind.LAND
			);
			cir.setReturnValue(shader == null ? null : shader.override(source, pipeline, List.of()));
		}
	}
}
