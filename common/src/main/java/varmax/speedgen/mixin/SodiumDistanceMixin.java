package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodRenderer;

/** With spherical fog, Sodium leaves out chunks far below the camera that LODs take for real, so sky would show between them. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumDistanceMixin {
	@ModifyExpressionValue(method = {"readRenderListFromTree", "renderOutOfGraph"}, at = @At(value = "FIELD", target = "Lnet/caffeinemc/mods/sodium/client/gui/SodiumOptions$PerformanceSettings;useSphericalRenderFog:Z"))
	private boolean speedgen$cylinder(final boolean spherical) {
		return spherical && !LodRenderer.INSTANCE.active();
	}
}
