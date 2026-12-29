package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.treedecorators.PaleMossDecorator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodTrees;

/** It gets the generator from the server's level, which LODs do not have when the world runs on another computer. */
@Mixin(PaleMossDecorator.class)
abstract class PaleMossDecoratorMixin {
	@WrapOperation(method = "lambda$place$1", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getChunkSource()Lnet/minecraft/server/level/ServerChunkCache;"))
	private static ServerChunkCache speedgen$skipLevel(final ServerLevel level, final Operation<ServerChunkCache> original) {
		return level == null ? null : original.call(level);
	}

	@WrapOperation(method = "lambda$place$1", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getGenerator()Lnet/minecraft/world/level/chunk/ChunkGenerator;"))
	private static ChunkGenerator speedgen$useLodGenerator(final ServerChunkCache chunks, final Operation<ChunkGenerator> original, @Local(argsOnly = true) final WorldGenLevel level) {
		return chunks == null ? LodTrees.generatorOf(level) : original.call(chunks);
	}
}
