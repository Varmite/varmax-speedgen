package varmax.speedgen.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import varmax.speedgen.LodRenderer;

// Applied before Sodium (default 1000), which copies the fog at the same point and would otherwise sometimes keep the old values.
@Mixin(value = FogRenderer.class, priority = 900)
abstract class FogRendererMixin {
	/** Vanilla fogs out the edge of the render distance; with LODs the edge is how far those are finished. Water, lava, rain, boss, blindness and darkness fog are kept. */
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void speedgen$openRenderDistanceFog(
		final Camera camera, final int renderDistanceInChunks, final DeltaTracker deltaTracker, final float darkenWorldAmount, final ClientLevel level,
		final boolean shouldCreateBossFog, final CallbackInfoReturnable<FogData> cir
	) {
		if (LodRenderer.INSTANCE.active() && camera.getFogType() == FogType.NONE
			&& !(camera.entity() instanceof LivingEntity living && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS)))) {
			FogData fog = cir.getReturnValue();
			fog.renderDistanceEnd = LodRenderer.INSTANCE.viewEnd();
			fog.renderDistanceStart = fog.renderDistanceEnd * 0.7F;
			float rain = level.getRainLevel(deltaTracker.getGameTimeDeltaPartialTick(false));
			if (!shouldCreateBossFog && rain == 0.0F) {
				fog.environmentalStart = LodRenderer.FAR_PLANE;
				fog.environmentalEnd = LodRenderer.FAR_PLANE * 2.0F;
			} else if (!shouldCreateBossFog) {
				// Closes in as the rain gets stronger, instead of all at once.
				fog.environmentalEnd /= rain;
			}
		}
	}
}
