package varmax.speedgen.mixin;

import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodRenderer;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
	/** World changes, resource reloads and F3+A: the terrain or its block colours may be different. */
	@Inject(method = {"allChanged", "setLevel"}, at = @At("HEAD"))
	private void speedgen$reset(final CallbackInfo ci) {
		LodRenderer.INSTANCE.reset();
	}
}
