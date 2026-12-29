package varmax.speedgen.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import varmax.speedgen.LodRenderer;

// Applied before Sodium (default 1000), which copies the fog at the same point and would otherwise sometimes keep the old values.
@Mixin(value = FogRenderer.class, priority = 900)
abstract class FogRendererMixin {
	/** Vanilla fogs out the edge of the render distance; with LODs the edge is how far those are finished. Water, lava, rain and boss fog are kept. */
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void speedgen$openRenderDistanceFog(
		final Camera camera, final int renderDistanceInChunks, final DeltaTracker deltaTracker, final float darkenWorldAmount, final ClientLevel level,
		final boolean shouldCreateBossFog, final CallbackInfoReturnable<FogData> cir
	) {
		if (LodRenderer.INSTANCE.active() && camera.getFogType() == FogType.NONE) {
			FogData fog = cir.getReturnValue();
			fog.renderDistanceEnd = LodRenderer.INSTANCE.viewEnd();
			fog.renderDistanceStart = fog.renderDistanceEnd * 0.7F;
			if (!shouldCreateBossFog && level.getRainLevel(1.0F) == 0.0F) {
				fog.environmentalStart = LodRenderer.FAR_PLANE;
				fog.environmentalEnd = LodRenderer.FAR_PLANE * 2.0F;
			}
		}
	}
}
