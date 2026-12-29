package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodTrees;

@Mixin(StructureTemplate.class)
abstract class StructureTemplateMixin {
	/** LODs have no villagers or item frames, and creating them is slow. */
	@Inject(method = "placeEntities", at = @At("HEAD"), cancellable = true)
	private void speedgen$skipEntities(final CallbackInfo ci, @Local(argsOnly = true) final ServerLevelAccessor level) {
		if (LodTrees.isLodLevel(level)) {
			ci.cancel();
		}
	}
}
