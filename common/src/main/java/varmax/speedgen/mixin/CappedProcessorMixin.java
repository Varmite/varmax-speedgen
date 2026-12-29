package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.templatesystem.CappedProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** It gets the seed from the server's level, which LODs do not have when the world runs on another computer. */
@Mixin(CappedProcessor.class)
abstract class CappedProcessorMixin {
	@WrapOperation(method = "finalizeProcessing", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getSeed()J"))
	private long speedgen$useLodSeed(final ServerLevel level, final Operation<Long> original, @Local(argsOnly = true) final ServerLevelAccessor accessor) {
		return level == null ? ((WorldGenLevel)accessor).getSeed() : original.call(level);
	}
}
