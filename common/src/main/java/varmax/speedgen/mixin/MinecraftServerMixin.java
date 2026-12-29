package varmax.speedgen.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodNetwork;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
	@Inject(method = "stopServer", at = @At("TAIL"))
	private void speedgen$forget(final CallbackInfo ci) {
		LodNetwork.forget((MinecraftServer)(Object)this);
	}
}
