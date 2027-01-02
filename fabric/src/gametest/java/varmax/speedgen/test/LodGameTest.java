package varmax.speedgen.test;

import net.minecraft.world.level.Level;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.locks.LockSupport;
import javax.management.JMException;
import javax.management.ObjectName;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.client.config.structure.OptionPage;
import net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen;
import net.irisshaders.iris.Iris;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import varmax.speedgen.LodOption;
import varmax.speedgen.LodRenderer;
import varmax.speedgen.TreeCheck;

/** Opens a normal world (SPEEDGEN_SCENES=server, wide, start, speed, zoom, chunks, village, structures, landmarks, pools, ravine, land, quality, options, close or trees for the other parts), waits for LODs to cover it and takes screenshots into build/run/clientGameTest/screenshots. */
public final class LodGameTest implements FabricClientGameTest {
	@Override
	public void runTest(final ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			minecraft.options.renderDistance().set(8);
			minecraft.options.framerateLimit().set(260);
			minecraft.options.enableVsync().set(false);
			// The default drops to 30 fps after a minute without input.
			minecraft.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		if ("guest".equals(System.getenv("SPEEDGEN_SCENES"))) {
			this.guest(context);
			return;
		}
		if ("server".equals(System.getenv("SPEEDGEN_SCENES"))) {
			this.server(context);
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> {
			settings.setSeed(System.getenv().getOrDefault("SPEEDGEN_SEED", "12345"));
			settings.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
			settings.setAllowCommands(true);
		}).create()) {
			world.getServer().runCommand("gamerule send_command_feedback false");
			world.getServer().runCommand("time set noon");
			world.getServer().runCommand("gamemode spectator @a");
			if ("host".equals(System.getenv("SPEEDGEN_SCENES"))) {
				// A world opened to others, as Essential and "Open to LAN" do; "guest" joins from a second game.
				world.getServer().runOnServer(server -> {
					server.setUsesAuthentication(false);
					((IntegratedServer)server).publishServer(MinecraftServer.MultiplayerScope.LAN, true, 25591);
				});
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(4));
				this.shoot(context, world, "host", 700, 150, 500, 160, 10);
				System.out.println("[speedgen] world is open");
				world.getServer().waitFor(server -> server.getPlayerCount() == 2, 2400);
				world.getServer().runCommand("gamemode spectator Guest");
				world.getServer().runCommand("tp Guest 700 150 500 160 10");
				world.getServer().waitFor(server -> server.getPlayerCount() == 1, 2400);
				System.out.println("[speedgen] guest came and left");
				return;
			}
			if ("islands".equals(System.getenv("SPEEDGEN_SCENES"))) {
				BlockPos city = world.getServer().computeOnServer(server -> TreeCheck.compareIslands(server.getLevel(Level.END)));
				System.out.println("[speedgen] end city at " + city);
				world.getServer().runCommand("execute in minecraft:the_end run tp @a 1200 140 0 0 10");
				context.waitTicks(40);
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> {
						minecraft.getWindow().setWindowed(1280, 720);
						minecraft.options.renderDistance().set(real ? 12 : 2);
					});
					String suffix = real ? "_real" : "";
					this.shoot(context, world, "city" + suffix, city.getX(), city.getY() + 20, city.getZ() - 130, 0, 10);
					this.shoot(context, world, "below" + suffix, city.getX(), 20, city.getZ() - 130, 0, -20);
					this.shoot(context, world, "rim" + suffix, 1200, 70, 0, 0, 5);
				}
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(8));
				for (int yaw : new int[]{0, 90, 180, 270}) {
					this.shoot(context, world, "far" + yaw, city.getX(), 180, city.getZ(), yaw, 8);
				}
				return;
			}
			if ("pools".equals(System.getenv("SPEEDGEN_SCENES")) || "landmarks".equals(System.getenv("SPEEDGEN_SCENES"))) {
				boolean pools = "pools".equals(System.getenv("SPEEDGEN_SCENES"));
				List<BlockPos> places = world.getServer().computeOnServer(server -> pools ? List.of(TreeCheck.comparePools(server.overworld())) : TreeCheck.compareLandmarks(server.overworld(), server.getLevel(Level.END)));
				List<String> names = pools ? List.of("pool") : List.of("boulders", "spikes", "icebergs", "well");
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> {
						minecraft.getWindow().setWindowed(1280, 720);
						minecraft.options.renderDistance().set(real ? 12 : 2);
					});
					for (int i = 0; i < names.size(); i++) {
						BlockPos place = places.get(i);
						// Just past the last real chunk.
						this.shoot(context, world, names.get(i) + (real ? "_real" : ""), place.getX(), Math.max(place.getY(), 63) + 45, place.getZ() - 45, 0, 45);
					}
				}
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(2));
				if (pools) {
					world.getServer().runCommand("time set midnight");
					this.shoot(context, world, "pool_night", places.getFirst().getX(), places.getFirst().getY() + 45, places.getFirst().getZ() - 45, 0, 45);
					return;
				}
				world.getServer().runCommand("execute in minecraft:the_end run tp @a 0 90 -130 0 0");
				context.waitTicks(40);
				this.shoot(context, world, "pillars", 0, 90, -130, 0, 0);
				return;
			}
			if ("caves".equals(System.getenv("SPEEDGEN_SCENES"))) {
				// In caves that run past the last real chunk there must be a dark wall, not the sky.
				context.runOnClient(minecraft -> {
					minecraft.getWindow().setWindowed(1280, 720);
					minecraft.options.renderDistance().set(2);
				});
				List<int[]> caves = world.getServer().computeOnServer(server -> TreeCheck.findCaves(server.overworld()));
				for (int i = 0; i < caves.size(); i++) {
					int[] cave = caves.get(i);
					this.shoot(context, world, "cave" + i, cave[0], cave[1], cave[2], cave[3], 0);
				}
				return;
			}
			if ("holes".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.holes(context, world);
				return;
			}
			if ("dissolve".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.dissolve(context, world);
				return;
			}
			if ("overhang".equals(System.getenv("SPEEDGEN_SCENES"))) {
				List<int[]> cliffs = world.getServer().computeOnServer(server -> TreeCheck.findOverhangs(server.overworld()));
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> minecraft.options.renderDistance().set(real ? 12 : 2));
					for (int i = 0; i < cliffs.size(); i++) {
						int[] cliff = cliffs.get(i);
						this.shoot(context, world, "overhang" + i + (real ? "_real" : ""), cliff[0], cliff[1], cliff[2], cliff[3], 8);
					}
				}
				return;
			}
			if ("memory".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.memory(context, world);
				return;
			}
			if ("wide".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.wide(context, world);
				return;
			}
			if ("start".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.start(context, world);
				return;
			}
			if ("quality".equals(System.getenv("SPEEDGEN_SCENES"))) {
				context.runOnClient(minecraft -> minecraft.getWindow().setWindowed(1920, 1080));
				for (int pixels : new int[]{64, 32, 16, 8, LodOption.PIXELS_PER_BLOCK.min}) {
					context.runOnClient(minecraft -> LodOption.PIXELS_PER_BLOCK.set(pixels));
					context.waitTicks(5);
					this.shoot(context, world, "quality" + pixels, 700, 150, 500, 160, 10);
					System.out.printf("[speedgen] window height %d, %s%n", context.computeOnClient(minecraft -> minecraft.getWindow().getHeight()), context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()));
				}
				return;
			}
			if ("shaders".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.shaders(context, world);
				return;
			}
			if ("speed".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.speed(context, world);
				return;
			}
			if ("structures".equals(System.getenv("SPEEDGEN_SCENES"))) {
				world.getServer().runOnServer(server -> TreeCheck.compareStructures(server.getLevel(Level.END)));
				List<int[]> places = world.getServer().computeOnServer(server -> TreeCheck.compareStructures(server.overworld()));
				for (int i = 0; i < places.size(); i++) {
					int[] place = places.get(i);
					this.shoot(context, world, "structure" + i, place[0], place[1] + 30, place[2] - 70, 0, 25);
				}
				return;
			}
			if ("ravine".equals(System.getenv("SPEEDGEN_SCENES"))) {
				int[] hole = world.getServer().computeOnServer(server -> TreeCheck.findDryHole(server.overworld()));
				System.out.printf("[speedgen] dry hole at %d %d with %d cells%n", hole[0], hole[2], hole[3]);
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> minecraft.options.renderDistance().set(real ? 12 : 2));
					this.shoot(context, world, "ravine" + (real ? "_real" : ""), hole[0], 150, hole[2] - 70, 0, 50);
				}
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(2));
				this.shoot(context, world, "ravine_far", hole[0], 260, hole[2] - 400, 0, 25);
				this.shoot(context, world, "sea", 700, 250, 500, 160, 20);
				return;
			}
			if ("land".equals(System.getenv("SPEEDGEN_SCENES"))) {
				world.getServer().runOnServer(server -> TreeCheck.compareLand(server.overworld()));
				return;
			}
			if ("village".equals(System.getenv("SPEEDGEN_SCENES"))) {
				world.getServer().runOnServer(server -> TreeCheck.compareDetails(server.overworld()));
				int[] village = world.getServer().computeOnServer(server -> TreeCheck.findVillage(server.overworld()));
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> minecraft.options.renderDistance().set(real ? 12 : 2));
					String suffix = real ? "_real" : "";
					this.shoot(context, world, "village" + suffix, village[0], village[1] + 25, village[2] - 75, 0, 20);
					this.shoot(context, world, "village_close" + suffix, village[0], village[1] + 12, village[2] - 45, 0, 15);
				}
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(2));
				this.shoot(context, world, "village_well", village[0], village[1] + 8, village[2] - 38, 0, 15);
				this.shoot(context, world, "village_far", village[0], village[1] + 60, village[2] - 350, 0, 10);
				this.shoot(context, world, "village_farther", village[0], village[1] + 90, village[2] - 700, 0, 7);
				return;
			}
			if ("chunks".equals(System.getenv("SPEEDGEN_SCENES"))) {
				// Chunks replacing LODs one after another: no sky may show through.
				context.runOnClient(minecraft -> minecraft.options.renderDistance().set(12));
				this.shoot(context, world, "chunks_before", 700, 150, 500, 160, 25);
				world.getServer().runCommand("execute as @a at @s run tp @s 780 150 250 160 25");
				for (int i = 0; i < 10; i++) {
					context.waitTicks(4);
					context.takeScreenshot(TestScreenshotOptions.of("chunks" + i).withSize(1280, 720));
				}
				return;
			}
			if ("zoom".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.zoom(context, world);
				return;
			}
			if ("options".equals(System.getenv("SPEEDGEN_SCENES"))) {
				this.options(context, world);
				return;
			}
			if ("close".equals(System.getenv("SPEEDGEN_SCENES"))) {
				// Real chunks only right around the player, then everywhere, to compare LODs up close.
				int[] close = world.getServer().computeOnServer(server -> TreeCheck.findForest(server.overworld()));
				for (boolean real : new boolean[]{false, true}) {
					context.runOnClient(minecraft -> minecraft.options.renderDistance().set(real ? 12 : 2));
					String suffix = real ? "_real" : "";
					this.shoot(context, world, "close_water" + suffix, 0, 72, 0, 0, 25);
					this.shoot(context, world, "close_forest" + suffix, close[0], close[1] + 12, close[2], 90, 20);
				}
				return;
			}
			if ("trees".equals(System.getenv("SPEEDGEN_SCENES"))) {
				world.getServer().runOnServer(server -> TreeCheck.compareForests(server.overworld()));
				return;
			}
			// The same views with LODs and with real chunks in their place, to compare by eye.
			int[] forest = world.getServer().computeOnServer(server -> TreeCheck.findForest(server.overworld()));
			this.shoot(context, world, "forest", forest[0], forest[1] + 30, forest[2], 0, 10);
			this.shoot(context, world, "forest_down", forest[0], forest[1] + 90, forest[2], 0, 35);
			context.runOnClient(minecraft -> minecraft.options.renderDistance().set(20));
			this.shoot(context, world, "forest_real", forest[0], forest[1] + 30, forest[2], 0, 10);
			this.shoot(context, world, "forest_down_real", forest[0], forest[1] + 90, forest[2], 0, 35);
		}
	}

	private void start(final ClientGameTestContext context, final TestSingleplayerContext world) {
		this.shoot(context, world, "before", 0, 150, 0, 0, 10);
		// The first fill of a world goes outward, at full detail.
		context.runOnClient(minecraft -> LodRenderer.INSTANCE.reset());
		for (int i = 0; i < 6; i++) {
			context.waitTicks(i < 3 ? 5 : 20);
			System.out.printf("[speedgen] start %d: land finished to %.0f blocks%n", i, context.computeOnClient(minecraft -> LodRenderer.INSTANCE.viewEnd()));
			context.takeScreenshot(TestScreenshotOptions.of("start" + i).withSize(1280, 720));
		}
		this.shoot(context, world, "start_done", 0, 150, 0, 0, 10);
		// From then on land may only lose detail: first about three times as fast as an elytra with rockets, then a long jump.
		int gaps = 0;
		float closest = Float.MAX_VALUE;
		for (int i = 1; i <= 80; i++) {
			world.getServer().runCommand("execute as @a at @s run tp @s 0 150 %d 0 10".formatted(i * 20));
			context.waitTicks(4);
			gaps += context.computeOnClient(minecraft -> LodRenderer.INSTANCE.gap()) ? 1 : 0;
			closest = Math.min(closest, context.computeOnClient(minecraft -> LodRenderer.INSTANCE.viewEnd()));
			if (i == 80) {
				context.takeScreenshot(TestScreenshotOptions.of("flying").withSize(1280, 720));
			}
		}
		System.out.printf("[speedgen] flying: %d of 80 moments with missing land, view never below %.0f blocks%n", gaps, closest);
		world.getServer().runCommand("execute as @a at @s run tp @s 200000 150 200000 0 10");
		for (int i = 0; i < 4; i++) {
			context.waitTicks(10);
			context.takeScreenshot(TestScreenshotOptions.of("jump" + i).withSize(1280, 720));
		}
		// The same jump with the longest fade, caught halfway.
		context.runOnClient(minecraft -> LodOption.FADE_TENTHS.set(LodOption.FADE_TENTHS.max));
		world.getServer().runCommand("execute as @a at @s run tp @s 0 150 0 0 10");
		context.waitTicks(50);
		context.takeScreenshot(TestScreenshotOptions.of("fading").withSize(1280, 720));
		context.runOnClient(minecraft -> LodOption.FADE_TENTHS.set(LodOption.FADE_TENTHS.initial));
		if (gaps > 0 || closest < 100_000.0F) {
			throw new AssertionError("Finished land went away while flying");
		}
	}

	/** Frame rates at 1440p with everything a player would have on, against no LODs at all. */
	private void speed(final ClientGameTestContext context, final TestSingleplayerContext world) {
		context.runOnClient(minecraft -> {
			minecraft.options.renderDistance().set(12);
			minecraft.options.textureFiltering().set(TextureFilteringMethod.RGSS);
			LodOption.DISTANCE.set(4);
		});
		int[] forest = world.getServer().computeOnServer(server -> TreeCheck.findForest(server.overworld()));
		int[][] views = {{700, 150, 500, 160}, {forest[0], forest[1] + 40, forest[2], 0}};
		for (int i = 0; i < views.length; i++) {
			int[] view = views[i];
			for (int height : new int[]{1440}) {
				context.runOnClient(minecraft -> minecraft.getWindow().setWindowed(height * 16 / 9, height));
				for (int on : new int[]{1, 0}) {
					LodOption.ENABLED.set(on);
					context.waitTicks(5);
					if (on == 1) {
						this.shoot(context, world, "speed" + i + "_" + height, view[0], view[1], view[2], view[3], 10);
					}
					context.waitTicks(30);
					int frames = 0;
					for (int second = 0; second < 3; second++) {
						context.waitTicks(20);
						frames += context.computeOnClient(minecraft -> minecraft.getFps());
					}
					System.out.printf("[speedgen] view %d, %d lines, LODs %s: %.1f fps, %s%n", i, height, on == 1 ? "on" : "off", frames / 3.0, on == 1 ? context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()) : "");
				}
				LodOption.ENABLED.set(1);
			}
		}
	}

	/** Distant land has to sharpen through a spyglass, which narrows the view ten times. */
	private void zoom(final ClientGameTestContext context, final TestSingleplayerContext world) {
		context.runOnClient(minecraft -> {
			minecraft.options.renderDistance().set(12);
			minecraft.options.textureFiltering().set(TextureFilteringMethod.RGSS);
			minecraft.getWindow().setWindowed(2560, 1440);
		});
		world.getServer().runCommand("setblock 700 149 500 minecraft:barrier");
		this.shoot(context, world, "zoom_before", 700, 150, 500, 160, 3);
		world.getServer().runCommand("gamemode creative @a");
		world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:spyglass");
		context.waitTicks(10);
		String before = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats());
		context.getInput().holdKey(options -> options.keyUse);
		long zoomed = System.nanoTime();
		int first = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.aimedStep());
		int ticks = context.waitFor(minecraft -> LodRenderer.INSTANCE.aimedStep() == 1, 100);
		System.out.printf("[speedgen] the middle of the screen went from blocks of %d to 1 in %d ticks, %.2f s%n", first, ticks, (System.nanoTime() - zoomed) / 1.0E9);
		for (int i = 0; i < 5; i++) {
			context.waitTicks(i == 0 ? 4 : 10);
			System.out.printf("[speedgen] zoomed for %.1f s: %s%n", (4 + 10 * i) / 20.0, context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()));
			context.takeScreenshot(TestScreenshotOptions.of("zoom" + i).withSize(1280, 720));
		}
		long start = System.nanoTime();
		context.waitFor(minecraft -> LodRenderer.INSTANCE.complete(), 1200);
		context.waitTicks(20);
		String after = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats());
		System.out.printf("[speedgen] sharp %.1f s later, %d fps, from %s to %s%n", (System.nanoTime() - start) / 1.0E9, context.computeOnClient(minecraft -> minecraft.getFps()), before, after);
		context.takeScreenshot(TestScreenshotOptions.of("zoom_sharp").withSize(2560, 1440));
		context.getInput().releaseKey(options -> options.keyUse);
		context.waitTicks(40);
		context.takeScreenshot(TestScreenshotOptions.of("zoom_after").withSize(1280, 720));
		if (before.equals(after)) {
			throw new AssertionError("Zooming did not load finer land");
		}
	}

	private void options(final ClientGameTestContext context, final TestSingleplayerContext world) {
		this.shoot(context, world, "all_on", 700, 150, 500, 160, 10);
		for (LodOption option : new LodOption[]{LodOption.TREES, LodOption.LAND_PLANTS, LodOption.WATER_PLANTS, LodOption.STRUCTURES, LodOption.SMOOTH_LIGHTING, LodOption.HAZE, LodOption.DISTANCE}) {
			context.runOnClient(minecraft -> option.set(option.min));
			context.waitTicks(5);
			this.shoot(context, world, option.name().toLowerCase(Locale.ROOT) + "_low", 700, 150, 500, 160, 10);
			System.out.println("[speedgen] " + context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()));
			context.runOnClient(minecraft -> option.set(option.initial));
		}
		context.runOnClient(minecraft -> LodOption.ENABLED.set(0));
		context.waitTicks(10);
		if (context.computeOnClient(minecraft -> LodRenderer.INSTANCE.active())) {
			throw new AssertionError("Distant terrain is still drawn after switching it off");
		}
		context.takeScreenshot(TestScreenshotOptions.of("enabled_low").withSize(1280, 720));
		context.runOnClient(minecraft -> LodOption.ENABLED.set(1));
		for (int threads : new int[]{1, LodOption.THREADS.max}) {
			context.runOnClient(minecraft -> {
				LodOption.THREADS.set(threads);
				LodOption.DISTANCE.set(2);
				LodRenderer.INSTANCE.reset();
			});
			context.waitTicks(2);
			this.shoot(context, world, "threads" + threads, 700, 150, 500, 160, 10);
		}
		// Every setting has to survive a restart.
		context.runOnClient(minecraft -> {
			for (LodOption option : LodOption.values()) {
				option.set(option.min);
			}
			LodOption.save();
			for (LodOption option : LodOption.values()) {
				option.set(option.max);
			}
			LodOption.load();
			for (LodOption option : LodOption.values()) {
				if (option.get() != option.min) {
					throw new AssertionError(option + " was not saved");
				}
				option.set(option.initial);
			}
			LodOption.save();
		});
		context.setScreen(() -> VideoSettingsScreen.createScreen(null, (OptionPage)ConfigManager.CONFIG.getModOptions().stream().filter(mod -> mod.configId().equals("varmax_speedgen")).findFirst().orElseThrow().pages().getFirst()));
		context.waitTicks(10);
		context.takeScreenshot(TestScreenshotOptions.of("options").withSize(854, 480));
		context.setScreen(() -> null);
	}

	/** What LODs keep in memory: a world full of them against the same world after they are switched off, which frees everything. */
	private void memory(final ClientGameTestContext context, final TestSingleplayerContext world) {
		OperatingSystemMXBean system = (OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
		LongAccumulator direct = new LongAccumulator(Math::max, 0L);
		LongAccumulator process = new LongAccumulator(Math::max, 0L);
		Thread watcher = Thread.startVirtualThread(() -> {
			while (!Thread.currentThread().isInterrupted()) {
				direct.accumulate(direct());
				process.accumulate(system.getCommittedVirtualMemorySize());
				LockSupport.parkNanos(50_000_000L);
			}
		});
		for (int[] place : new int[][]{{700, 500}, {-3000, 2000}, {4000, -5000}}) {
			this.shoot(context, world, "memory" + place[0], place[0], 160, place[1], 150, 10);
			int frames = 0;
			for (int second = 0; second < 4; second++) {
				context.waitTicks(20);
				frames += context.computeOnClient(minecraft -> minecraft.getFps());
			}
			System.out.printf("[speedgen] %.1f fps over four seconds, %s%n", frames / 4.0, context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()));
		}
		ThreadMXBean threads = (ThreadMXBean)ManagementFactory.getThreadMXBean();
		// Workers end after five idle seconds, so ask before that.
		long made = Arrays.stream(threads.getThreadInfo(threads.getAllThreadIds())).filter(thread -> thread != null && thread.getThreadName().equals("SpeedGen LOD"))
			.mapToLong(thread -> threads.getThreadAllocatedBytes(thread.getThreadId())).sum();
		watcher.interrupt();
		System.out.printf("[speedgen] workers made %d MB of temporary data; at most %d MB direct, %d MB for the whole game%n", made >> 20, direct.get() >> 20, process.get() >> 20);
		String loaded = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats());
		// Until workers have ended and Minecraft has unloaded the chunks of the places before.
		context.waitTicks(400);
		long[] with = used(context);
		String classes = histogram();
		context.runOnClient(minecraft -> LodOption.ENABLED.set(0));
		context.waitTicks(20);
		long[] without = used(context);
		String fewer = histogram();
		System.out.printf("[speedgen] memory with LODs: %d MB heap, %d MB direct; without: %d MB, %d MB; %s%n", with[0] >> 20, with[1] >> 20, without[0] >> 20, without[1] >> 20, loaded);
		System.out.println("HISTOGRAM WITH\n" + classes + "HISTOGRAM WITHOUT\n" + fewer + "HISTOGRAM END");
		context.runOnClient(minecraft -> LodOption.ENABLED.set(1));
	}

	/** Real chunks have to dissolve in ahead and back into LODs behind, over the fade time, also with Minecraft's own fade off. */
	private void dissolve(final ClientGameTestContext context, final TestSingleplayerContext world) {
		context.runOnClient(minecraft -> {
			minecraft.getWindow().setWindowed(1280, 720);
			minecraft.options.chunkSectionFadeInTime().set(0.0);
		});
		LodOption.FADE_TENTHS.set(20);
		this.shoot(context, world, "dissolve", 700, 150, 500, 160, 15);
		for (int turned : new int[]{0, 180}) {
			int in = 0;
			int out = 0;
			for (int i = 0; i < 100; i++) {
				// 15 blocks per second to the north.
				world.getServer().runCommand(String.format(Locale.ROOT, "tp @a 700 150 %.2f %d 15", 500 - (turned == 0 ? i : 100 + i) * 0.75, 160 + turned));
				context.waitTicks(1);
				int[] now = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.dissolving());
				in = Math.max(in, now[0]);
				out = Math.max(out, now[1]);
				if (i % 25 == 24) {
					context.takeScreenshot("dissolve" + turned + "_" + i);
				}
			}
			System.out.printf("[speedgen] flying: up to %d chunks dissolving in, %d back into LODs%n", in, out);
			if (in == 0 || out == 0) {
				throw new AssertionError("Chunks do not dissolve");
			}
		}
		// Also from where Sodium is about to stop drawing the ground.
		for (int y : new int[]{150, 200, 215}) {
			world.getServer().runCommand("tp @a 700 " + y + " 500 160 40");
			context.waitTicks(100);
			int[] still = context.computeOnClient(minecraft -> LodRenderer.INSTANCE.dissolving());
			System.out.printf("[speedgen] standing still at %d: %d and %d%n", y, still[0], still[1]);
			if (still[0] + still[1] > 0) {
				throw new AssertionError("Chunks keep dissolving while the player stands still");
			}
		}
		// Sodium would leave out chunks far below, where LODs must not leave out theirs.
		context.runOnClient(minecraft -> SodiumClientMod.options().performance.useSphericalRenderFog = true);
		this.shoot(context, world, "spherical", 700, 165, 500, 160, 40);
		context.runOnClient(minecraft -> SodiumClientMod.options().performance.useSphericalRenderFog = false);
	}

	/** Views in which sky under the horizon means a hole: SPEEDGEN_SPOTS as "x y z yaw pitch" joined by commas, then cliffs, each beside few and beside many real chunks. */
	private void holes(final ClientGameTestContext context, final TestSingleplayerContext world) {
		context.runOnClient(minecraft -> minecraft.getWindow().setWindowed(1280, 720));
		List<int[]> spots = new ArrayList<>();
		for (String spot : System.getenv().getOrDefault("SPEEDGEN_SPOTS", "").split(",")) {
			if (!spot.isBlank()) {
				spots.add(Arrays.stream(spot.trim().split(" ")).mapToInt(Integer::parseInt).toArray());
			}
		}
		for (int[] cliff : world.getServer().computeOnServer(server -> TreeCheck.findOverhangs(server.overworld()))) {
			spots.add(new int[]{cliff[0], cliff[1], cliff[2], cliff[3], 15});
		}
		for (int distance : new int[]{8, 2}) {
			context.runOnClient(minecraft -> minecraft.options.renderDistance().set(distance));
			for (int i = 0; i < spots.size(); i++) {
				int[] spot = spots.get(i);
				this.shoot(context, world, "hole" + i + "_" + distance, spot[0], spot[1], spot[2], spot[3], spot[4]);
			}
		}
	}

	private static long[] used(final ClientGameTestContext context) {
		for (int i = 0; i < 3; i++) {
			System.gc();
			context.waitTicks(10);
		}
		return new long[]{ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), direct()};
	}

	private static long direct() {
		return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream().filter(pool -> pool.getName().equals("direct")).mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
	}

	private static String histogram() {
		try {
			return ((String)ManagementFactory.getPlatformMBeanServer().invoke(
				new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram", new Object[]{new String[0]}, new String[]{String[].class.getName()}
			)).lines().limit(400).reduce("", (all, line) -> all + line + "\n");
		} catch (JMException e) {
			throw new IllegalStateException(e);
		}
	}

	private void guest(final ClientGameTestContext context) {
		context.runOnClient(minecraft -> ConnectScreen.startConnecting(
			minecraft.gui.screen(), minecraft, ServerAddress.parseString("localhost:25591"), new ServerData("host", "localhost:25591", ServerData.Type.OTHER), false, null
		));
		System.out.printf("[speedgen] LODs from another player's world after %d ticks%n", context.waitFor(minecraft -> LodRenderer.INSTANCE.complete(), 2000));
		for (int i = 0; i < 3; i++) {
			context.waitTicks(80);
			context.takeScreenshot("guest" + i);
		}
		System.out.println("[speedgen] guest sees " + context.computeOnClient(minecraft -> minecraft.options.getEffectiveRenderDistance()) + " chunks, wants " + context.computeOnClient(minecraft -> minecraft.options.renderDistance().get()));
		context.runOnClient(minecraft -> minecraft.disconnectFromWorld(Component.literal("done")));
		context.setScreen(TitleScreen::new);
	}

	/** A dedicated server, whose land the player has to work out from its answer alone. */
	private void server(final ClientGameTestContext context) {
		Properties properties = new Properties();
		properties.setProperty("server-port", "25590");
		properties.setProperty("online-mode", "false");
		properties.setProperty("view-distance", "4");
		try (TestDedicatedServerContext server = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("12345")).createServer(properties)) {
			try (TestDedicatedServerConnection connection = server.connect()) {
				server.runCommand("time set noon");
				server.runCommand("gamemode spectator @a");
				server.runCommand("tp @a 700 150 500 160 10");
				System.out.printf("[speedgen] LODs from a server after %d ticks%n", context.waitFor(minecraft -> LodRenderer.INSTANCE.complete(), 2400));
				context.waitTicks(40);
				context.takeScreenshot("server");
				ServerLevel overworld = server.computeOnServer(MinecraftServer::overworld);
				context.runOnClient(minecraft -> TreeCheck.compareRemote(overworld, minecraft));
				server.runCommand("execute in minecraft:the_end run tp @a 1200 140 0 0 10");
				context.waitTicks(20);
				System.out.printf("[speedgen] LODs of the End after %d ticks%n", context.waitFor(minecraft -> LodRenderer.INSTANCE.complete(), 2400));
				ServerLevel end = server.computeOnServer(found -> found.getLevel(Level.END));
				context.runOnClient(minecraft -> TreeCheck.compareRemote(end, minecraft));
				context.takeScreenshot("server_end");
			}
			context.waitTicks(5);
			if (context.computeOnClient(minecraft -> LodRenderer.INSTANCE.active())) {
				throw new AssertionError("LODs stay in memory after leaving");
			}
		}
	}

	/** The same views with LODs and with real chunks in their place, under the shader pack SPEEDGEN_PACK points to. */
	private void shaders(final ClientGameTestContext context, final TestSingleplayerContext world) {
		Path pack = Path.of(System.getenv("SPEEDGEN_PACK"));
		context.runOnClient(minecraft -> {
			try {
				Files.copy(pack, Iris.getShaderpacksDirectory().resolve(pack.getFileName()), StandardCopyOption.REPLACE_EXISTING);
				Iris.getIrisConfig().setShaderPackName(pack.getFileName().toString());
				Iris.getIrisConfig().setShadersEnabled(true);
				// Reloading reads the file again.
				Iris.getIrisConfig().save();
				Iris.reload();
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			minecraft.getWindow().setWindowed(1280, 720);
		});
		if (System.getenv("SPEEDGEN_COST") != null) {
			// What LODs cost under this pack: without them, then with them, twice, at the size people play at.
			context.runOnClient(minecraft -> {
				minecraft.getWindow().setWindowed(2560, 1440);
				minecraft.options.renderDistance().set(8);
			});
			world.getServer().runCommand("execute as @a at @s run tp @s 700 150 500 160 10");
			for (int i = 0; i < 2; i++) {
				int on = 1 - i;
				context.runOnClient(minecraft -> LodOption.ENABLED.set(on));
				if (on == 1) {
					this.shoot(context, world, "cost_lods" + i, 700, 150, 500, 160, 10);
				} else {
					context.waitTicks(40);
					context.takeScreenshot(TestScreenshotOptions.of("cost_plain" + i).withSize(1280, 720));
				}
				long start = System.nanoTime();
				while (System.nanoTime() - start < 6_000_000_000L) {
					context.waitTick();
				}
				System.out.printf("[speedgen] LODs %s: %d fps, %s%n", on == 1 ? "on" : "off", context.computeOnClient(minecraft -> minecraft.getFps()), on == 1 ? context.computeOnClient(minecraft -> LodRenderer.INSTANCE.stats()) : "");
			}
			return;
		}
		int[] forest = world.getServer().computeOnServer(server -> TreeCheck.findForest(server.overworld()));
		int[] village = world.getServer().computeOnServer(server -> TreeCheck.findVillage(server.overworld()));
		for (int distance : new int[]{2, 12}) {
			context.runOnClient(minecraft -> minecraft.options.renderDistance().set(distance));
			this.shoot(context, world, "shaders_land" + distance, 700, 150, 500, 160, 10);
			if (!Iris.isPackInUseQuick()) {
				throw new AssertionError("The shader pack is not in use: " + Iris.getStoredError());
			}
			this.shoot(context, world, "shaders_water" + distance, 0, 80, 0, 0, 12);
			this.shoot(context, world, "shaders_forest" + distance, forest[0], forest[1] + 30, forest[2], 0, 10);
			this.shoot(context, world, "shaders_village" + distance, village[0], village[1] + 12, village[2] - 45, 0, 15);
		}
		context.runOnClient(minecraft -> minecraft.options.renderDistance().set(4));
		world.getServer().runCommand("time set 12800");
		this.shoot(context, world, "shaders_dusk", 700, 150, 500, 160, 10);
		world.getServer().runCommand("time set midnight");
		this.shoot(context, world, "shaders_night", 700, 150, 500, 160, 10);
	}

	private void wide(final ClientGameTestContext context, final TestSingleplayerContext world) {
		this.shoot(context, world, "ground", 0, 110, 0, 0, 5);
		this.shoot(context, world, "hill", 0, 220, 0, 45, 40);
		this.shoot(context, world, "high", 0, 1500, 0, 90, 30);
		this.shoot(context, world, "space", 0, 60000, 0, 0, 60);
		world.getServer().runCommand("execute in minecraft:the_end run tp @a 0 120 0 0 10");
		context.waitTicks(40);
		this.shoot(context, world, "end", 1200, 140, 0, 0, 10);
	}

	private void shoot(
		final ClientGameTestContext context, final TestSingleplayerContext world, final String name, final int x, final int y, final int z, final int yaw, final int pitch
	) {
		world.getServer().runCommand("execute as @a at @s run tp @s %d %d %d %d %d".formatted(x, y, z, yaw, pitch));
		context.waitTicks(10);
		long start = System.nanoTime();
		context.waitFor(minecraft -> LodRenderer.INSTANCE.complete(), 3000);
		double lodSeconds = (System.nanoTime() - start) / 1e9;
		world.getConnection().waitForChunksRender(false);
		context.waitTicks(25);
		int fps = context.computeOnClient(minecraft -> minecraft.getFps());
		System.out.printf("[speedgen] %s: LODs complete after %.1f s, %d fps%n", name, lodSeconds, fps);
		context.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720));
	}
}
