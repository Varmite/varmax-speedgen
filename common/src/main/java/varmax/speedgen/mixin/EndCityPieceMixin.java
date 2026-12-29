package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.ServerLevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodTrees;

/** Markers only stand for loot, shulkers and the elytra, none of which LODs show. */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.structures.EndCityPieces$EndCityPiece")
abstract class EndCityPieceMixin {
	@Inject(method = "handleDataMarker", at = @At("HEAD"), cancellable = true)
	private void speedgen$skipMarkers(final CallbackInfo ci, @Local(argsOnly = true) final ServerLevelAccessor level) {
		if (LodTrees.isLodLevel(level)) {
			ci.cancel();
		}
	}
}
