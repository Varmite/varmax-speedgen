package varmax.speedgen;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.DynamicOps;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.apache.commons.io.FileUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** The generators of a world that runs on someone else's computer, rebuilt from its seed and this game's own files. Render thread only. */
public final class LodRemote {
	private static final Logger LOGGER = LogUtils.getLogger();
	private static @Nullable ClientPacketListener asked;
	private static @Nullable Loaded loaded;

	private record Loaded(LodNetwork.World world, boolean structures, RegistryAccess registries, StructureTemplateManager templates, Map<Identifier, NoiseBasedChunkGenerator> generators) {
	}

	private record WorldFiles(ResourceManager resources, StructureTemplateManager templates) {
	}

	private LodRemote() {
	}

	/** Null until the server has answered, which one without the mod never does; the renderer starts over when it has. */
	static @Nullable LodSampler open(final Minecraft minecraft, final ClientLevel level, final LodTrees.Contents contents) {
		ClientPacketListener connection = minecraft.getConnection();
		if (connection != asked) {
			asked = connection;
			loaded = null;
			if (connection != null) {
				connection.send(new ServerboundCustomPayloadPacket(new LodNetwork.Hello(LodNetwork.VERSION)));
			}
		}
		NoiseBasedChunkGenerator generator = loaded == null ? null : loaded.generators.get(level.dimension().identifier());
		if (generator == null) {
			return null;
		}
		long seed = loaded.world.seed();
		RandomState randomState = RandomState.createForGenerator(loaded.registries.lookupOrThrow(Registries.NOISE), seed, generator, level);
		ChunkGeneratorStructureState structures = generator.createState(loaded.registries.lookupOrThrow(Registries.STRUCTURE_SET), randomState, seed);
		// Otherwise the first workers that ask would all do it at once, and break it.
		structures.ensureStructuresGenerated();
		LodSource source = LodSource.of(
			loaded.registries, loaded.templates, new StructureManager(null, new WorldOptions(seed, loaded.structures, false), null), structures, generator, level.dimension()
		);
		return new LodSampler(randomState, generator, seed, level.dimensionType(), source, contents);
	}

	public static void receive(final LodNetwork.World world, final ClientPacketListener from) {
		Minecraft minecraft = Minecraft.getInstance();
		if (from != asked || loaded != null) {
			return;
		}
		CompletableFuture.supplyAsync(LodRemote::openFiles, Util.backgroundExecutor()).thenCompose(files -> load(world, files)).whenCompleteAsync((result, error) -> {
			if (from != asked) {
				return;
			}
			if (error != null) {
				LOGGER.error("Could not rebuild the server's world generation, so there is no distant terrain", error);
			} else if (result == null) {
				LOGGER.warn("The server generates its world with other files than this game, so there is no distant terrain");
				if (minecraft.player != null) {
					minecraft.player.sendSystemMessage(Component.translatable("varmax_speedgen.other_generation"));
				}
			} else {
				loaded = result;
				LodRenderer.INSTANCE.reset();
			}
		}, minecraft);
	}

	/** After leaving a world. */
	static void forget() {
		asked = null;
		loaded = null;
	}

	/** The files a new world would be made with. They stay open for structures; the garbage collector closes them. */
	private static WorldFiles openFiles() {
		try {
			// Vanilla insists on a folder for the world, though there is nothing to put in it.
			Path folder = Files.createTempDirectory("varmax-speedgen");
			try (LevelStorageSource.LevelStorageAccess storage = LevelStorageSource.createDefault(folder).createAccess("world")) {
				ResourceManager resources = new WorldLoader.PackConfig(ServerPacksSource.createPackRepository(storage), WorldDataConfiguration.DEFAULT, false, true).createResourceManager().getSecond();
				return new WorldFiles(resources, new StructureTemplateManager(resources, storage, DataFixers.getDataFixer(), BuiltInRegistries.BLOCK));
			} finally {
				FileUtils.deleteQuietly(folder.toFile());
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** The first half of WorldLoader.load, which is all that terrain needs. Null if this game would build another world. */
	private static CompletableFuture<@Nullable Loaded> load(final LodNetwork.World world, final WorldFiles files) {
		LodNetwork.Prints prints = LodNetwork.Prints.of(files.resources);
		if (prints.land() != world.prints().land()) {
			return CompletableFuture.completedFuture(null);
		}
		LayeredRegistryAccess<RegistryLayer> layers = RegistryLayer.createRegistryAccess();
		List<Registry.PendingTags<?>> tags = TagLoader.loadTagsForExistingRegistries(files.resources, layers.getLayer(RegistryLayer.STATIC));
		List<HolderLookup.RegistryLookup<?>> known = TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.WORLD), tags);
		return RegistryDataLoader.load(files.resources, known, RegistryDataLoader.WORLD_REGISTRIES, Util.backgroundExecutor()).thenApply(registries -> {
			DynamicOps<Tag> ops = HolderLookup.Provider.create(Stream.concat(known.stream(), registries.listRegistries())).createSerializationContext(NbtOps.INSTANCE);
			Map<Identifier, NoiseBasedChunkGenerator> generators = new HashMap<>();
			for (String dimension : world.generators().keySet()) {
				ChunkGenerator.CODEC.parse(ops, world.generators().get(dimension))
					.resultOrPartial(error -> LOGGER.warn("There is no distant terrain in {}: {}", dimension, error))
					.ifPresent(generator -> generators.put(Identifier.parse(dimension), (NoiseBasedChunkGenerator)generator));
			}
			// Other structures than the server's would only be in the way.
			boolean structures = world.structures() && prints.structures() == world.prints().structures();
			return new Loaded(world, structures, layers.replaceFrom(RegistryLayer.WORLD, registries).compositeAccess(), files.templates, generators);
		});
	}
}
