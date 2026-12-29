package varmax.speedgen;

import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.jspecify.annotations.Nullable;

/** What features and structures need beyond the terrain noise. The level itself is only there if it runs in this game, not on someone else's server. */
record LodSource(
	RegistryAccess registries, StructureTemplateManager templates, StructureManager structureManager, ChunkGeneratorStructureState structureState,
	ChunkGenerator generator, BiomeResolver biomes, ResourceKey<Level> dimension, @Nullable ServerLevel level
) {
	static LodSource of(final ServerLevel level) {
		return new LodSource(
			level.registryAccess(), level.getServer().getStructureTemplateManager(), level.structureManager(), level.getChunkSource().getGeneratorState(),
			level.getChunkSource().getGenerator(), level::getUncachedBiome, level.dimension(), level
		);
	}

	static LodSource of(
		final RegistryAccess registries, final StructureTemplateManager templates, final StructureManager structureManager, final ChunkGeneratorStructureState structureState,
		final ChunkGenerator generator, final ResourceKey<Level> dimension
	) {
		// Same as in ServerLevel.
		BiomeResolver biomes = new BiomeManager(generator.getBiomeSource().createUncachedResolver(structureState.randomState()), BiomeManager.obfuscateSeed(structureState.getLevelSeed()));
		return new LodSource(registries, templates, structureManager, structureState, generator, biomes, dimension, null);
	}
}
