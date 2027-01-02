package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import varmax.speedgen.LodTrees;

@Mixin(TreeFeature.class)
abstract class TreeFeatureMixin {
	/** Leaf distances and neighbour updates take almost half the time of a tree and cannot be seen on LODs, unless there are vines. */
	@WrapOperation(method = "place", at = @At(value = "INVOKE", target = "Ljava/util/Optional;map(Ljava/util/function/Function;)Ljava/util/Optional;"))
	private Optional<?> speedgen$skipUpdates(
		final Optional<?> bounds, final Function<?, ?> update, final Operation<Optional<?>> original, @Local(argsOnly = true) final WorldGenLevel level
	) {
		return bounds.isEmpty() && LodTrees.isLodLevel(level) ? Optional.of(true) : original.call(bounds, update);
	}

	/** Only needed for those updates. */
	@WrapOperation(method = "place", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/BoundingBox;encapsulatingPositions(Ljava/lang/Iterable;)Ljava/util/Optional;"))
	private Optional<BoundingBox> speedgen$skipBounds(final Iterable<BlockPos> positions, final Operation<Optional<BoundingBox>> original, @Local(argsOnly = true) final WorldGenLevel level) {
		return LodTrees.needsUpdates(level) ? original.call(positions) : Optional.empty();
	}
}
