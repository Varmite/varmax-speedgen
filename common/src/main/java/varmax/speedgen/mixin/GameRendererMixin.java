package varmax.speedgen.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodOption;
import varmax.speedgen.LodRenderer;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@Unique
	private static final Identifier ANTI_ALIASING = Identifier.fromNamespaceAndPath("varmax_speedgen", "anti_aliasing");

	@Shadow
	@Final
	private Minecraft minecraft;
	@Shadow
	@Final
	private RenderTarget mainRenderTarget;
	@Shadow
	@Final
	private CrossFrameResourcePool resourcePool;

	/** Before the hand, which clears the depth that shows where blocks end. As one of the game's own post effects it would keep that depth, but cost over a millisecond more. */
	@Inject(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"
		)
	)
	private void speedgen$smoothEdges(final CallbackInfo ci) {
		// Shader packs bring their own.
		PostChain chain = LodOption.ANTI_ALIASING.on() && LodRenderer.shaders.get() == null ? this.minecraft.getShaderManager().getPostChain(ANTI_ALIASING, LevelTargetBundle.MAIN_TARGETS) : null;
		if (chain != null) {
			chain.process(this.mainRenderTarget, this.resourcePool);
		}
	}
}
