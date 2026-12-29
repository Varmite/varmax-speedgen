package varmax.speedgen;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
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
	private final Cache<Optional<CarvingMask>> masks = new Cache<>(1024);
	private final Cache<Holder<Biome>> starts = new Cache<>(16_384);

	LodCarver(final NoiseBasedChunkGenerator generator, final RandomState randomState) {
		this.generator = generator;
		this.randomState = randomState;
		this.biomes = generator.getBiomeSource().createResolver(randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED));
	}

	/** The last chunks asked for. */
	private static final class Cache<T> {
		private final Long2ObjectLinkedOpenHashMap<T> values = new Long2ObjectLinkedOpenHashMap<>();
		private final int size;

		Cache(final int size) {
			this.size = size;
		}

		/** Computes outside the lock: two workers doing the same chunk is cheaper than all of them waiting. */
		T get(final long key, final LongFunction<T> compute) {
			T value;
			synchronized (this) {
				value = this.values.getAndMoveToLast(key);
			}
			if (value == null) {
				value = compute.apply(key);
				synchronized (this) {
					this.values.putAndMoveToLast(key, value);
					if (this.values.size() > this.size) {
						this.values.removeFirst();
					}
				}
			}
			return value;
		}

		synchronized void clear() {
			if (!this.values.isEmpty()) {
				this.values.clear();
				this.values.trim();
			}
		}
	}

	void clear() {
		this.masks.clear();
		this.starts.clear();
	}

	/** Everything that may be dug out of a chunk, or null for nothing. */
	CarvingMask holes(final int chunkX, final int chunkZ) {
		return this.masks.get(ChunkPos.pack(chunkX, chunkZ), key -> Optional.ofNullable(this.carve(new ChunkPos(chunkX, chunkZ)))).orElse(null);
	}

	private CarvingMask carve(final ChunkPos chunk) {
		var anchors = this.randomState.verticalAnchors();
		CarvingMask mask = new CarvingMask(anchors.minY() + 1, anchors.maxY() - PROTECTED_ON_TOP);
		WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
		for (int x = chunk.x() - REACH; x <= chunk.x() + REACH; x++) {
			for (int z = chunk.z() - REACH; z <= chunk.z() + REACH; z++) {
				ChunkPos source = new ChunkPos(x, z);
				Holder<Biome> biome = this.starts.get(source.pack(), key -> this.biomes.getNoiseBiome(QuartPos.fromBlock(source.getMinBlockX()), 0, QuartPos.fromBlock(source.getMinBlockZ())));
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
