package varmax.speedgen.fabric.mixin;

import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.DecorationOrder;

@Mixin(ChunkStep.Builder.class)
abstract class ChunkStepBuilderMixin {
	@Shadow
	public abstract ChunkStep.Builder addRequirement(ChunkStatus status, int radius);

	/** Makes the game keep as many chunks around finished ones as their trees depend on. ChunkGenerationTaskMixin leaves out those that are not needed. */
	@Inject(method = "<init>(Lnet/minecraft/world/level/chunk/status/ChunkStatus;Lnet/minecraft/world/level/chunk/status/ChunkStep;)V", at = @At("TAIL"))
	private void speedgen$reachFurther(final ChunkStatus status, final ChunkStep parent, final CallbackInfo ci) {
		// Loading chunks uses the same builder, but needs nothing around features.
		if (status == ChunkStatus.INITIALIZE_LIGHT && parent.accumulatedDependencies().getRadius() > 0) {
			this.addRequirement(ChunkStatus.FEATURES, DecorationOrder.REACH);
		}
	}
}
