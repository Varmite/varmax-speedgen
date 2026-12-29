package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.TemplateFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodTrees;

/** Desert wells ask the server for their blocks, which LODs do not have when the world runs on another computer. */
@Mixin(TemplateFeature.class)
abstract class TemplateFeatureMixin {
	@WrapOperation(method = "place", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getServer()Lnet/minecraft/server/MinecraftServer;"))
	private MinecraftServer speedgen$skipServer(final ServerLevel server, final Operation<MinecraftServer> original, @Local(argsOnly = true) final WorldGenLevel level) {
		return LodTrees.isLodLevel(level) ? null : original.call(server);
	}

	@WrapOperation(method = "place", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;getStructureTemplateManager()Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;"))
	private StructureTemplateManager speedgen$useLodTemplates(final MinecraftServer server, final Operation<StructureTemplateManager> original, @Local(argsOnly = true) final WorldGenLevel level) {
		return LodTrees.isLodLevel(level) ? LodTrees.templatesOf(level) : original.call(server);
	}
}
