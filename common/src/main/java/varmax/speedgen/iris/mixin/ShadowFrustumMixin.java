package varmax.speedgen.iris.mixin;

import net.irisshaders.iris.shadows.frustum.advanced.AdvancedShadowCullingFrustum;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AdvancedShadowCullingFrustum.class, remap = false)
abstract class ShadowFrustumMixin {
	/** The far plane of LODs is so far away that it has no direction left. Edges made with it would be NaN, and hide the shadows of all chunks. */
	@Inject(method = "addEdgePlane", at = @At("HEAD"), cancellable = true)
	private void speedgen$skipFarPlane(final Vector4f back, final Vector4f front, final CallbackInfo ci) {
		if (speedgen$isFar(back) || speedgen$isFar(front)) {
			ci.cancel();
		}
	}

	@Unique
	private static boolean speedgen$isFar(final Vector4f plane) {
		// Its length is about one divided by the distance, so vanilla's own far planes are well above this.
		return plane.x * plane.x + plane.y * plane.y + plane.z * plane.z < 1.0E-9F;
	}
}
