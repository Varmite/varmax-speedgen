package varmax.speedgen.fabric;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Mods with a chunk system of their own decorate in their own order, so there is nothing to put in order. */
public final class OrderPlugin implements IMixinConfigPlugin {
	private final boolean vanilla = Stream.of("c2me", "moonrise").noneMatch(FabricLoader.getInstance()::isModLoaded);

	@Override
	public void onLoad(final String mixinPackage) {
		if (!this.vanilla) {
			LoggerFactory.getLogger("Varmax SpeedGen").warn("Another mod schedules chunk generation, so some trees of new chunks will differ from distant ones");
		}
	}

	@Override
	public boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
		return this.vanilla;
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return List.of();
	}

	@Override
	public void preApply(final String targetClassName, final ClassNode targetClass, final String mixinClassName, final IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(final String targetClassName, final ClassNode targetClass, final String mixinClassName, final IMixinInfo mixinInfo) {
	}
}
