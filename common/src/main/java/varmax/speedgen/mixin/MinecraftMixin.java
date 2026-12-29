package varmax.speedgen.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodRenderer;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	/** Nothing is drawn in menus, so nothing would notice there that the world is gone. */
	@Inject(method = "updateLevelInEngines(Lnet/minecraft/client/multiplayer/ClientLevel;Z)V", at = @At("TAIL"))
	private void speedgen$leave(final @Nullable ClientLevel level, final boolean stopSound, final CallbackInfo ci) {
		if (level == null) {
			LodRenderer.INSTANCE.leave();
		}
	}
}
