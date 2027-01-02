package varmax.speedgen.fabric.mixin;

import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.DecorationOrder;

@Mixin(ChunkGenerationTask.class)
abstract class ChunkGenerationTaskMixin {
	@Shadow
	@Final
	private ChunkPos pos;
	@Shadow
	@Final
	public ChunkStatus targetStatus;
	@Shadow
	private volatile boolean markedForCancellation;
	@Shadow
	@Final
	private StaticCache2D<GenerationChunkHolder> cache;

	@Shadow
	private boolean scheduleChunkInLayer(final ChunkStatus status, final boolean needsGeneration, final GenerationChunkHolder chunkHolder) {
		throw new AssertionError();
	}

	/** Features are placed right away on the one thread that runs these tasks, so calling for them in order is enough. */
	@Inject(method = "scheduleLayer", at = @At("HEAD"), cancellable = true)
	private void speedgen$decorateInOrder(final ChunkStatus status, final boolean needsGeneration, final CallbackInfo ci) {
		// Vanilla never stops right after features, and such a task would not know enough chunks around it.
		if (!needsGeneration || this.targetStatus.isBefore(ChunkStatus.INITIALIZE_LIGHT) || status != ChunkStatus.TERRAIN && status != ChunkStatus.FEATURES) {
			return;
		}
		DecorationOrder.Needs needs = DecorationOrder.needs(this.pos, this.targetStatus.isAfter(ChunkStatus.INITIALIZE_LIGHT));
		for (ChunkPos offset : status == ChunkStatus.FEATURES ? needs.decorated() : needs.built()) {
			if (this.markedForCancellation || !this.scheduleChunkInLayer(status, true, this.cache.get(this.pos.x() + offset.x(), this.pos.z() + offset.z()))) {
				break;
			}
		}
		ci.cancel();
	}
}
