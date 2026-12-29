package varmax.speedgen.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import varmax.speedgen.LodTrees;

@Mixin(EntityType.class)
abstract class EntityTypeMixin<T extends Entity> {
	/** Mobs of structures would be created in the real world, and some, like the swamp hut's cat, even load chunks of it. */
	@Inject(method = "create(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;", at = @At("HEAD"), cancellable = true)
	private void speedgen$skipMobs(final Level level, final EntitySpawnRequest request, final CallbackInfoReturnable<T> cir) {
		if (LodTrees.isBuildingStructures()) {
			cir.setReturnValue(null);
		}
	}
}
