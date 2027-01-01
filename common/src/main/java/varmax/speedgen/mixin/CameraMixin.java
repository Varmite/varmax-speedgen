package varmax.speedgen.mixin;

import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import varmax.speedgen.LodRenderer;

@Mixin(Camera.class)
abstract class CameraMixin {
	/**
	 * Depth is reversed 32-bit float, so a huge far plane costs no precision and LODs sort against chunks and clouds normally.
	 * Only the projection changes: with this far plane vanilla's culling frustum degenerates and its setup loops forever.
	 */
	@ModifyArg(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setupPerspective(FFFFF)V"), index = 1)
	private float speedgen$extendFarPlane(final float depthFar) {
		return LodRenderer.INSTANCE.active() ? LodRenderer.farPlane(depthFar) : depthFar;
	}
}
