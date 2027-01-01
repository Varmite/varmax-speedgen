package varmax.speedgen.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodRenderer;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
	@Inject(method = "render", at = @At("HEAD"))
	private void speedgen$prepare(
		final GraphicsResourceAllocator resourceAllocator, final boolean renderOutline, final CameraRenderState cameraState, final GpuBufferSlice fogBuffer,
		final boolean consistentDepthRequired, final CallbackInfo ci
	) {
		LodRenderer.INSTANCE.prepare(cameraState);
	}

	/** After the real chunks, so everything they cover is rejected by the depth test. */
	@Inject(method = "executeSolid", at = @At("TAIL"))
	private void speedgen$draw(
		final ChunkSectionsToRender chunkSectionsToRender, final ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures,
		final FeatureRenderDispatcher.PreparedFrame featureFrame, final RenderPass renderPass, final boolean hasWaterMask, final CallbackInfo ci
	) {
		LodRenderer.INSTANCE.draw(renderPass);
	}

	/** Shader packs draw the sky, clouds and their light between solid and blended land. */
	@Inject(method = "executeClassicTransparency", at = @At("HEAD"))
	private void speedgen$drawWater(
		final ChunkSectionsToRender chunkSectionsToRender, final ChunkSectionsToRender.ImprovedFogTextures improvedFogTextures,
		final FeatureRenderDispatcher.PreparedFrame featureFrame, final RenderPass renderPass, final boolean hasWaterMask, final CallbackInfo ci
	) {
		LodRenderer.INSTANCE.drawWaterWithShaders(renderPass);
	}
}
