package varmax.speedgen.iris.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderMap;
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodRenderer;
import varmax.speedgen.iris.IrisLods;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class IrisRenderingPipelineMixin implements IrisLods.Holder {
	@Shadow
	@Final
	private ProgramFallbackResolver resolver;
	@Shadow
	@Final
	private Set<ExtendedShader> loadedShaders;
	@Unique
	private final Map<IrisLods.Kind, ExtendedShader> speedgen$shaders = new EnumMap<>(IrisLods.Kind.class);

	/** Soon after this Iris settles which programs write to which of its textures. */
	@ModifyExpressionValue(method = "<init>", at = @At(value = "NEW", target = "net/irisshaders/iris/pipeline/programs/ShaderMap"))
	private ShaderMap speedgen$create(final ShaderMap map) {
		LodRenderer.shaders = IrisLods::pack;
		for (IrisLods.Kind kind : IrisLods.Kind.values()) {
			this.speedgen$shaders.put(kind, IrisLods.create((IrisRenderingPipeline)(Object)this, this.resolver, kind));
		}
		return map;
	}

	@Inject(method = "<init>", at = @At("RETURN"))
	private void speedgen$prepare(final CallbackInfo ci) {
		this.speedgen$shaders.replaceAll((kind, shader) -> IrisLods.prepare(shader, this.loadedShaders));
	}

	@Override
	public @Nullable ExtendedShader speedgen$shader(final IrisLods.Kind kind) {
		return this.speedgen$shaders.get(kind);
	}
}
