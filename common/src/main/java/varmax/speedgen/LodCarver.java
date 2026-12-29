package varmax.speedgen;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongFunction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/** The caves and ravines the generator's own carvers dig, by the rules of NoiseBasedChunkGenerator.generateCarvingMask. Shared by all workers. */
final class LodCarver {
	/** How many chunks a cave can reach from the one it starts in. */
	private static final int REACH = 8;
	/** How many blocks below the top of the world carvers leave alone. */
	private static final int PROTECTED_ON_TOP = 7;

	private final NoiseBasedChunkGenerator generator;
	private final RandomState randomState;
	private final NoiseBiomeResolver biomes;
	private final Map<Long, Optional<CarvingMask>> masks = cache(1024);
	private final Map<Long, Holder<Biome>> starts = cache(16_384);

	LodCarver(final NoiseBasedChunkGenerator generator, final RandomState randomState) {
		this.generator = generator;
		this.randomState = randomState;
		this.biomes = generator.getBiomeSource().createResolver(randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED));
	}

	private static <T> Map<Long, T> cache(final int size) {
		return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75F, true) {
			@Override
			protected boolean removeEldestEntry(final Map.Entry<Long, T> eldest) {
				return this.size() > size;
			}
		});
	}

	/** Computes outside the lock: two workers doing the same chunk is cheaper than all of them waiting. */
	private static <T> T get(final Map<Long, T> cache, final long key, final LongFunction<T> compute) {
		T value = cache.get(key);
		if (value == null) {
			value = compute.apply(key);
			cache.put(key, value);
		}
		return value;
	}

	/** Everything that may be dug out of a chunk, or null for nothing. */
	CarvingMask holes(final int chunkX, final int chunkZ) {
		return get(this.masks, ChunkPos.pack(chunkX, chunkZ), key -> Optional.ofNullable(this.carve(new ChunkPos(chunkX, chunkZ)))).orElse(null);
	}

	private CarvingMask carve(final ChunkPos chunk) {
		var anchors = this.randomState.verticalAnchors();
		CarvingMask mask = new CarvingMask(anchors.minY() + 1, anchors.maxY() - PROTECTED_ON_TOP);
		WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
		for (int x = chunk.x() - REACH; x <= chunk.x() + REACH; x++) {
			for (int z = chunk.z() - REACH; z <= chunk.z() + REACH; z++) {
				ChunkPos source = new ChunkPos(x, z);
				Holder<Biome> biome = get(this.starts, source.pack(), key -> this.biomes.getNoiseBiome(QuartPos.fromBlock(source.getMinBlockX()), 0, QuartPos.fromBlock(source.getMinBlockZ())));
				int index = 0;
				for (Holder<WorldCarver> carver : this.generator.getBiomeGenerationSettings(biome).getCarvers()) {
					random.setLargeFeatureSeed(this.randomState.seed() + index++, x, z);
					if (carver.value().isStartChunk(random)) {
						carver.value().carve(anchors, random, chunk, source, mask);
					}
				}
			}
		}
		return mask.isEmpty() ? null : mask;
	}
}
