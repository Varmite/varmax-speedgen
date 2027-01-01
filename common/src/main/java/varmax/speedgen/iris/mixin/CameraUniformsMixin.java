package varmax.speedgen.iris.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.irisshaders.iris.uniforms.CameraUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodRenderer;

@Mixin(value = CameraUniforms.class, remap = false)
abstract class CameraUniformsMixin {
	/** Shader packs hide everything past the render distance in fog. */
	@ModifyReturnValue(method = "getRenderDistanceInBlocks", at = @At("RETURN"))
	private static int speedgen$far(final int blocks) {
		return LodRenderer.INSTANCE.active() ? Math.max(blocks, (int)LodRenderer.INSTANCE.viewEnd()) : blocks;
	}
}
