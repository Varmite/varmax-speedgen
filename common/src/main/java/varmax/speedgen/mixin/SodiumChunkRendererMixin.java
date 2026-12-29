package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodRenderer;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
abstract class SodiumChunkRendererMixin {
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V", ordinal = 0))
	private void speedgen$mask(final CallbackInfo ci, @Local(argsOnly = true) final RenderPass pass) {
		if (LodRenderer.INSTANCE.isDissolving()) {
			pass.setUniform("LodMask", LodRenderer.INSTANCE.mask());
		}
	}
}
