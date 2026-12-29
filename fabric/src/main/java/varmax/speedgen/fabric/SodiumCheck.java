package varmax.speedgen.fabric;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/** Players need Sodium but servers cannot have it, a difference fabric.mod.json has no way to express. */
public final class SodiumCheck implements PreLaunchEntrypoint {
	@Override
	public void onPreLaunch() {
		if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT && !FabricLoader.getInstance().isModLoaded("sodium")) {
			throw new IllegalStateException("Varmax SpeedGen needs Sodium. Please put it into your mods folder too.");
		}
	}
}
