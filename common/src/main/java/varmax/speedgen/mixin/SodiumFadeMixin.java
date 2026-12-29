package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodRenderer;

/** Sodium fades new chunks in from the colour of the sky, which would cut holes into the LODs there. LODs dissolve over them instead, for just as long. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager")
abstract class SodiumFadeMixin {
	@ModifyExpressionValue(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;", ordinal = 0))
	private Object speedgen$noFade(final Object seconds) {
		return LodRenderer.INSTANCE.active() ? (Object)0.0 : seconds;
	}
}
