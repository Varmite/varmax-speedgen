package varmax.speedgen;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.op.RangeChoiceFunction;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jspecify.annotations.Nullable;

/** Reads terrain columns straight from a generator's density functions, without generating chunks. */
public final class LodSampler {
	/** Columns per tile side. */
	public static final int CELLS = 64;
	public static final int NO_GROUND = Integer.MIN_VALUE;
	private static final int STEP_Y = 8;
	/** How far the 3D noise can move the surface away from the router's own 2D estimate; columns outside fall back to a full scan. */
	private static final int BAND_ABOVE = 24;
	/** Nearly all land is higher than this above what the router expects, so scans first try without anything deeper. */
	private static final int LIKELY_ABOVE = 4;
	/** Cells this wide are too far away to show caves, whose noise costs as much as all the rest. */
	private static final int CAVELESS_STEP = 32;
	private static final int BAND_BELOW = 16;
	/** Land the router expects this far above the sea or higher may hold dry holes; below, everything is flooded. */
	private static final int MAY_BE_DRY = -16;
	/** The barriers around fluids can stick out of them this far. */
	private static final int BARRIER_ABOVE = 2;
	/** Holes in higher land are at least this deep below what the router expects; some hold ponds. */
	private static final int HOLE_DEPTH = 6;
	private static final int LAVA_LEVEL = -54;
	/** Largest cell size with exact heights and with caves and ravines dug into it. shortcut: coarser land is up to a few blocks off, upgrade if it visibly shifts while sharpening. */
	private static final int EXACT_STEP = 8;
	private static final int CARVED_STEP = 2;
	/** How far down a cliff its blocks are looked up; anything deeper is drawn as stone. */
	private static final int WALL_DEPTH = 64;

	/** Land this much higher than the land right beside it, and twice as steep as 45 degrees, may hang over. */
	private static final int OVERHANG_DROP = 3;
	/** How far under an overhang one can look, in blocks; what is deeper in counts as rock. Tiles know the land this far around them. */
	private static final int OVERHANG_REACH = 16;
	/** Height of the noise cells of the End, between whose corners density is linear. */
	private static final int ISLAND_CELL = 4;

	private static final BlockState NOT_AIR = Blocks.STONE.defaultBlockState();

	private final RandomState randomState;
	private final NoiseGeneratorSettings settings;
	private final BiomeSource biomeSource;
	private final LodTrees trees;
	/** Islands over nothing, lit the same from all sides. shortcut: other generators without a floor get plain walls, upgrade when they are supported. */
	private final boolean end;
	private final LodCarver carver;
	private final DensityFunction caveless;
	private final long biomeZoomSeed;
	private final Aquifer.FluidPicker fluids;

	/**
	 * Column arrays are indexed by {@link #index} and reach {@code border} cells past each side, so neighbouring tiles agree on their edge.
	 * {@code ground} is the y of the highest solid block, or NO_GROUND. {@code water} is the exclusive top of the sea or other fluid on it, or NO_GROUND if dry. {@code walls} lists the blocks below the surface that a cliff exposes.
	 */
	public record Tile(int border, int[] ground, int[] water, BlockState[] surface, Holder<Biome>[] biomes, BlockState[] @Nullable [] walls, LodTrees.Growth growth, Int2ObjectMap<Overhang> overhangs) {
		public int index(final int cellX, final int cellZ) {
			return (cellX + this.border) * (CELLS + 2 * this.border) + cellZ + this.border;
		}
	}

	/** Rock over air that is open to the outside. The ground below is {@code floor}, NO_GROUND under the islands of the End, and {@code rock} hangs above it, bottom to top, up to the column's own ground. */
	record Overhang(int floor, int water, BlockState surface, LodTrees.Run[] rock) {
	}

	/** Without a source there are no structures, and a few trees that look past the generator are missing. */
	public LodSampler(
		final RandomState randomState, final NoiseBasedChunkGenerator generator, final long seed, final DimensionType dimension, final @Nullable LodSource source,
		final LodTrees.Contents contents
	) {
		this.randomState = randomState;
		this.settings = generator.generatorSettings().value();
		this.biomeSource = generator.getBiomeSource();
		this.end = this.biomeSource instanceof TheEndBiomeSource;
		this.caveless = withoutCaves(this.settings.noiseRouter().finalDensity());
		this.carver = new LodCarver(generator, randomState);
		this.trees = new LodTrees(generator, seed, dimension, source, contents, this);
		this.biomeZoomSeed = BiomeManager.obfuscateSeed(seed);
		// Same as NoiseBasedChunkGenerator.createFluidPicker.
		Aquifer.FluidStatus lava = new Aquifer.FluidStatus(LAVA_LEVEL, Blocks.LAVA.defaultBlockState());
		Aquifer.FluidStatus sea = new Aquifer.FluidStatus(this.settings.seaLevel(), this.settings.defaultFluid());
		this.fluids = (x, y, z) -> y < Math.min(LAVA_LEVEL, this.settings.seaLevel()) ? lava : sea;
	}

	boolean isEnd() {
		return this.end;
	}

	LodTrees trees() {
		return this.trees;
	}

	/** Drops what is only kept to build neighbouring tiles faster. */
	void rest() {
		this.carver.clear();
		this.trees.rest();
	}

	/** Whether land goes all the way down, unlike that of the End. */
	int minY() {
		return this.settings.noiseSettings().minY();
	}

	boolean hasFloor() {
		return this.settings.seaLevel() > this.settings.noiseSettings().minY();
	}

	public int seaLevel() {
		return this.settings.seaLevel();
	}

	public BlockState fluid() {
		return this.settings.defaultFluid();
	}

	/** Origin must be a multiple of step, and step a power of two: otherwise vanilla's upscaler falls back to sampling every block. */
	public Tile sample(final int originX, final int originZ, final int step) {
		return this.sample(originX, originZ, step, false);
	}

	/** {@code plain} leaves out caves, plants and buildings, for when one of them cannot be built. */
	Tile sample(final int originX, final int originZ, final int step, final boolean plain) {
		DensityBufferPool pool = this.randomState.acquireDensityBufferPool();
		List<StructureStart> structures = plain ? List.of() : this.trees.structures(originX, originZ, step);
		LodStructures.Beard beard = LodStructures.beard(structures);
		ContextMap fields = beard == null ? ContextMap.EMPTY : ContextMap.builder().set(Beardifier.CONTEXT_KEY, beard.density()).build();
		SamplerContext context = SamplerContext.builder().setUserFields(fields).useBufferArena(pool).enableCaches().build();
		try {
			// Trees can lean in from the next chunk, so tiles that grow them need that chunk's ground too.
			int border = step <= LodTrees.MAX_STEP ? 16 / step : 1;
			int size = CELLS + 2 * border;
			DensityVolume columns = new DensityVolume(size, 1, size, originX - border * step, 0, originZ - border * step, step, 1, step);
			int[] ground = new int[size * size];
			int[] water = new int[size * size];
			Arrays.fill(water, NO_GROUND);
			int[] dug = new int[size * size];
			this.sampleGround(context, columns, beard == null ? null : beard.box(), ground, water, dug);
			int[][] gaps = this.end ? this.findIslands(context, columns, ground) : !plain && step <= EXACT_STEP && this.hasFloor() ? this.findGaps(context, columns, ground, water) : new int[size * size][];
			return this.sampleSurface(context, columns, ground, water, dug, gaps, structures, originX, originZ, border, plain);
		} finally {
			context.clearCaches();
			this.randomState.releaseDensityBufferPool(pool);
		}
	}

	/** The exact land of a square before anything is built on it. */
	Land land(final int minX, final int minZ, final int size) {
		DensityBufferPool pool = this.randomState.acquireDensityBufferPool();
		SamplerContext context = SamplerContext.builder().useBufferArena(pool).enableCaches().build();
		try {
			int[] ground = new int[size * size];
			int[] water = new int[size * size];
			Arrays.fill(water, NO_GROUND);
			this.sampleGround(context, new DensityVolume(size, 1, size, minX, 0, minZ, 1, 1, 1), null, ground, water, new int[size * size]);
			return new Land(ground, water);
		} finally {
			context.clearCaches();
			this.randomState.releaseDensityBufferPool(pool);
		}
	}

	record Land(int[] ground, int[] water) {
	}

	/** Land inside {@code bent} is shaped by structures. */
	private void sampleGround(final SamplerContext context, final DensityVolume columns, final @Nullable BoundingBox bent, final int[] ground, final int[] water, final int[] dug) {
		DensityFunction estimate = this.settings.noiseRouter().chunkSurfaceLevel();
		boolean hasEstimate = estimate.domainAxes() != DensityFunction.NO_AXES;
		DensitySampler.Bound density = this.randomState.getSampler(columns.stepBlockX() >= CAVELESS_STEP ? this.caveless : this.settings.noiseRouter().finalDensity()).bind(context);
		int minY = this.settings.noiseSettings().minY();
		int maxY = minY + this.settings.noiseSettings().height();
		int size = columns.sizeX();
		// Columns scanned together share noise cells of 4 blocks and one height band; further apart they share nothing and the band only gets taller.
		int block = columns.stepBlockX() < 4 ? 16 : columns.stepBlockX() < 16 ? 4 : 1;

		try (ScopedDensityBuffer estimates = this.randomState.getSampler(estimate).bind(context).sampleVolume(columns)) {
			Fluids fluids = new Fluids(context, columns, hasEstimate ? estimates : null, water, dug);
			for (int blockX = 0; blockX < size; blockX += block) {
				for (int blockZ = 0; blockZ < size; blockZ += block) {
					int endX = Math.min(size, blockX + block);
					int endZ = Math.min(size, blockZ + block);
					int from = minY;
					int to = maxY;
					int likely = minY;
					if (hasEstimate) {
						float low = Float.MAX_VALUE;
						float high = -Float.MAX_VALUE;
						// Cliffs hang over the land beside them, so the band reaches as high as the land around it.
						int around = 16 / columns.stepBlockX();
						for (int x = Math.max(0, blockX - around); x < Math.min(size, endX + around); x++) {
							for (int z = Math.max(0, blockZ - around); z < Math.min(size, endZ + around); z++) {
								float value = estimates.get(columns.indexUnchecked(x, 0, z));
								low = Math.min(low, value);
								high = Math.max(high, value);
							}
						}
						likely = minY + Mth.floorDiv(Mth.floor(low) + LIKELY_ABOVE - minY, STEP_Y) * STEP_Y;
						from = Math.max(minY, minY + Mth.floorDiv(Mth.floor(low) - BAND_BELOW - minY, STEP_Y) * STEP_Y);
						to = Math.min(maxY, minY + (Mth.floorDiv(Mth.ceil(high) + BAND_ABOVE - minY, STEP_Y) + 1) * STEP_Y);
					}
					int stepY = STEP_Y;
					if (bent != null && bent.intersects(columns.blockX(blockX), columns.blockZ(blockZ), columns.blockX(endX - 1), columns.blockZ(endZ - 1))) {
						// Structures shape the land block by block, not along the corners of noise cells.
						stepY = 2;
						from = Math.max(minY, Math.min(from, minY + Math.floorDiv(bent.minY() - minY, STEP_Y) * STEP_Y));
						to = Math.min(maxY, Math.max(to, minY + (Math.floorDiv(bent.maxY() - minY, STEP_Y) + 1) * STEP_Y));
					}
					if (stepY == STEP_Y && likely > from && this.scan(density, fluids, columns, blockX, blockZ, endX - blockX, endZ - blockZ, likely, to, stepY, maxY, ground)) {
						continue;
					}
					if (!this.scan(density, fluids, columns, blockX, blockZ, endX - blockX, endZ - blockZ, from, to, stepY, maxY, ground)) {
						for (int x = blockX; x < endX; x++) {
							for (int z = blockZ; z < endZ; z++) {
								if (ground[x * size + z] == NO_GROUND) {
									this.scan(density, fluids, columns, x, z, 1, 1, minY, maxY, stepY, maxY, ground);
								}
							}
						}
					}
				}
			}
		}
	}

	/** The same land with everything the generator keeps under "caves" filled in. Generators that name things differently keep their caves. */
	private static DensityFunction withoutCaves(final DensityFunction density) {
		return new DfRewriteRule() {
			@Override
			public DensityFunction rewrite(final DensityFunction function) {
				if (function instanceof DensityFunctions.HolderHolder reference) {
					String name = reference.function().getRegisteredName();
					return name.contains("/caves/") ? DensityFunctions.constant(64.0F) : name.endsWith("/final_density") ? this.rewrite(reference.function().value()) : function;
				}
				// Deep down, where the land itself is solid anyway, there are only caves to choose.
				if (function instanceof RangeChoiceFunction choice && choice.input() instanceof DensityFunctions.HolderHolder input && input.function().getRegisteredName().endsWith("/sloped_cheese")) {
					return this.rewrite(choice.whenInRange());
				}
				return function.rewriteChildren(this);
			}
		}.rewrite(density);
	}

	/** Where to look up and store fluids and how many blocks were dug off the top of each column. */
	private record Fluids(SamplerContext context, DensityVolume columns, @Nullable DensityBuffer estimates, int[] water, int[] dug) {
	}

	private Aquifer aquifer(final Fluids fluids, final int minX, final int minZ, final int maxX, final int maxZ, final int maxY) {
		int minY = this.settings.noiseSettings().minY();
		return this.settings.aquifers().isEmpty() ? Aquifer.createDisabled(this.fluids) : this.settings.aquifers().get().create(
			this.randomState.samplersWithContext(fluids.context), this.randomState.getOrCreateRandomFactory(Identifier.withDefaultNamespace("aquifer")),
			new DensityVolume(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1, minX, minY, minZ), this.fluids
		);
	}

	/** Finds the top solid block in a block of columns. Returns false if any column needs a scan of the full height. */
	private boolean scan(
		final DensitySampler.Bound density, final Fluids fluids, final DensityVolume columns, final int firstX, final int firstZ, final int sizeX, final int sizeZ,
		final int from, final int to, final int stepY, final int maxY, final int[] ground
	) {
		DensityVolume volume = new DensityVolume(
			sizeX, (to - from) / stepY + 1, sizeZ, columns.blockX(firstX), from, columns.blockZ(firstZ), columns.stepBlockX(), stepY, columns.stepBlockZ()
		);
		boolean complete = true;
		try (ScopedDensityBuffer buffer = density.sampleVolume(volume)) {
			for (int x = 0; x < sizeX; x++) {
				for (int z = 0; z < sizeZ; z++) {
					int y = volume.sizeY() - 1;
					int base = volume.indexUnchecked(x, 0, z);
					while (y >= 0 && buffer.get(base + y) <= 0.0F) {
						y--;
					}
					int top = NO_GROUND;
					if (y >= 0 && (y < volume.sizeY() - 1 || to == maxY)) {
						top = volume.blockY(y);
						if (y < volume.sizeY() - 1) {
							// Vanilla interpolates linearly between these samples, so the zero crossing is where its surface is.
							float below = buffer.get(base + y);
							float above = buffer.get(base + y + 1);
							top += Math.min(stepY - 1, Mth.ceil(below / (below - above) * stepY) - 1);
						}
						top = Math.min(top, maxY - 1);
					}
					ground[(firstX + x) * columns.sizeZ() + firstZ + z] = top;
				}
			}
			if (stepY > 1 && columns.stepBlockX() <= EXACT_STEP) {
				refine(density, columns, firstX, firstZ, sizeX, sizeZ, from, stepY, maxY, ground);
			}
			if (columns.stepBlockX() <= CARVED_STEP) {
				this.dig(density, fluids, volume, firstX, firstZ, ground);
			}
			for (int x = 0; x < sizeX; x++) {
				for (int z = 0; z < sizeZ; z++) {
					complete &= ground[(firstX + x) * columns.sizeZ() + firstZ + z] != NO_GROUND;
				}
			}
			this.flood(fluids, volume, buffer, firstX, firstZ, ground);
		}
		return complete;
	}

	/** Vanilla bends its density before looking for the surface, so a straight line between samples misses it by a block or two. */
	private static void refine(
		final DensitySampler.Bound density, final DensityVolume columns, final int firstX, final int firstZ, final int sizeX, final int sizeZ, final int from, final int stepY, final int maxY, final int[] ground
	) {
		int low = Integer.MAX_VALUE;
		int high = Integer.MIN_VALUE;
		for (int x = 0; x < sizeX; x++) {
			for (int z = 0; z < sizeZ; z++) {
				int top = ground[(firstX + x) * columns.sizeZ() + firstZ + z];
				if (top != NO_GROUND) {
					low = Math.min(low, from + Math.floorDiv(top - from, stepY) * stepY);
					// One cell more, because thin caves can hollow out just the sampled heights below the real top.
					high = Math.max(high, Math.min(maxY, from + (Math.floorDiv(top - from, stepY) + 2) * stepY) - 1);
				}
			}
		}
		if (low > high) {
			return;
		}
		DensityVolume volume = new DensityVolume(sizeX, high - low + 1, sizeZ, columns.blockX(firstX), low, columns.blockZ(firstZ), columns.stepBlockX(), 1, columns.stepBlockZ());
		try (ScopedDensityBuffer buffer = density.sampleVolume(volume)) {
			for (int x = 0; x < sizeX; x++) {
				for (int z = 0; z < sizeZ; z++) {
					int index = (firstX + x) * columns.sizeZ() + firstZ + z;
					if (ground[index] != NO_GROUND) {
						int bottom = from + Math.floorDiv(ground[index] - from, stepY) * stepY;
						int y = Math.min(bottom + stepY * 2 - 1, high);
						int base = volume.indexUnchecked(x, 0, z) - low;
						while (y > bottom && buffer.get(base + y) <= 0.0F) {
							y--;
						}
						ground[index] = y;
					}
				}
			}
		}
	}

	/** Linear between samples, like the ground itself. */
	private static float density(final DensityVolume volume, final DensityBuffer density, final int base, final int y) {
		int below = Math.min(Math.floorDiv(y - volume.minBlockY(), volume.stepBlockY()), volume.sizeY() - 1);
		int above = Math.min(below + 1, volume.sizeY() - 1);
		return Mth.lerp((y - volume.blockY(below)) / (float)volume.stepBlockY(), density.get(base + below), density.get(base + above));
	}

	/** Lowers the ground to the bottom of caves and ravines that break through it, as in ChunkTerrainBuilder.fillColumn. */
	private void dig(final DensitySampler.Bound density, final Fluids fluids, final DensityVolume volume, final int firstX, final int firstZ, final int[] ground) {
		// Holes are searched block by block, because cave floors can be thinner than the distance between samples. Columns in the same noise cell cost little more than one.
		int group = 4 / volume.stepBlockX();
		Aquifer aquifer = null;
		for (int x = 0; x < volume.sizeX(); x += group) {
			for (int z = 0; z < volume.sizeZ(); z += group) {
				int highest = NO_GROUND;
				int endX = Math.min(x + group, volume.sizeX());
				int endZ = Math.min(z + group, volume.sizeZ());
				for (int i = x; i < endX; i++) {
					for (int k = z; k < endZ; k++) {
						int y = ground[(firstX + i) * fluids.columns.sizeZ() + firstZ + k];
						CarvingMask holes = y == NO_GROUND ? null : this.carver.holes(volume.blockX(i) >> 4, volume.blockZ(k) >> 4);
						if (holes != null && holes.getColumn(volume.blockX(i) & 15, volume.blockZ(k) & 15).isCarved(y)) {
							highest = Math.max(highest, y);
						}
					}
				}
				if (highest == NO_GROUND) {
					continue;
				}
				if (aquifer == null) {
					// The refined ground can lie above the scanned volume.
					aquifer = this.aquifer(fluids, volume.minBlockX(), volume.minBlockZ(), volume.maxBlockX(), volume.maxBlockZ(), volume.maxBlockY() + 2 * volume.stepBlockY());
				}
				DensityVolume lines = new DensityVolume(
					endX - x, highest - volume.minBlockY() + 1, endZ - z, volume.blockX(x), volume.minBlockY(), volume.blockZ(z), volume.stepBlockX(), 1, volume.stepBlockZ()
				);
				try (ScopedDensityBuffer buffer = density.sampleVolume(lines)) {
					for (int i = x; i < endX; i++) {
						for (int k = z; k < endZ; k++) {
							this.dig(fluids, aquifer, lines, buffer, i - x, k - z, (firstX + i) * fluids.columns.sizeZ() + firstZ + k, ground);
						}
					}
				}
			}
		}
	}

	private void dig(final Fluids fluids, final Aquifer aquifer, final DensityVolume lines, final DensityBuffer density, final int x, final int z, final int index, final int[] ground) {
		int blockX = lines.blockX(x);
		int blockZ = lines.blockZ(z);
		int y = ground[index];
		CarvingMask holes = y == NO_GROUND ? null : this.carver.holes(blockX >> 4, blockZ >> 4);
		CarvingMask.Column hole = holes == null ? null : holes.getColumn(blockX & 15, blockZ & 15);
		if (hole == null || !hole.isCarved(y)) {
			return;
		}
		int minY = lines.minBlockY();
		int base = lines.indexUnchecked(x, 0, z) - minY;
		int depth = 0;
		int water = NO_GROUND;
		for (; y >= minY; y--) {
			float value = density.get(base + y);
			// The aquifer can wall off caves the noise left open as well.
			BlockState state = value > 0.0F ? NoiseColumn.SOLID : aquifer.computeSubstance(blockX, y, blockZ, value);
			if (state != NoiseColumn.SOLID) {
				depth = 0;
			} else {
				state = hole.isCarved(y) ? aquifer.computeSubstance(blockX, y, blockZ, 0.0) : NoiseColumn.SOLID;
				if (state == NoiseColumn.SOLID) {
					break;
				}
				depth++;
			}
			if (water == NO_GROUND && state.is(this.settings.defaultFluid().getBlock())) {
				water = y + 1;
			}
		}
		boolean found = y >= minY;
		ground[index] = found ? y : minY <= this.settings.noiseSettings().minY() ? minY : NO_GROUND;
		fluids.dug[index] = found ? depth : 0;
		fluids.water[index] = found ? water : NO_GROUND;
	}

	/** Fills land below the sea, asking the generator's aquifer wherever it may have kept a hole dry or walled it off. */
	private void flood(final Fluids fluids, final DensityVolume volume, final DensityBuffer density, final int firstX, final int firstZ, final int[] ground) {
		int seaLevel = this.settings.seaLevel();
		int size = fluids.columns.sizeX();
		// An aquifer looks at all the land it covers, so where columns are far apart each gets its own, and only actual holes in the land are worth that.
		boolean coarse = volume.stepBlockX() > LodMesher.NEAR_STEP;
		Aquifer aquifer = null;
		for (int x = 0; x < volume.sizeX(); x++) {
			for (int z = 0; z < volume.sizeZ(); z++) {
				int index = (firstX + x) * size + firstZ + z;
				int top = ground[index];
				boolean low = top != NO_GROUND && top < seaLevel - 1 && !this.settings.defaultFluid().isAir();
				if (low) {
					fluids.water[index] = seaLevel;
				}
				if (top == NO_GROUND || this.settings.aquifers().isEmpty() || fluids.estimates == null) {
					continue;
				}
				float estimate = fluids.estimates.get(fluids.columns.indexUnchecked(firstX + x, 0, firstZ + z));
				boolean hole = !coarse && fluids.dug[index] == 0 && top >= seaLevel - 1 && top < estimate - HOLE_DEPTH;
				if (!hole && (!low || estimate < seaLevel + (coarse ? 0 : MAY_BE_DRY))) {
					continue;
				}
				if (aquifer == null || coarse) {
					aquifer = coarse
						? this.aquifer(fluids, volume.blockX(x), volume.blockZ(z), volume.blockX(x), volume.blockZ(z), seaLevel + BARRIER_ABOVE)
						: this.aquifer(fluids, volume.minBlockX(), volume.minBlockZ(), volume.maxBlockX(), volume.maxBlockZ(), Math.max(volume.maxBlockY(), seaLevel + BARRIER_ABOVE));
				}
				fluids.water[index] = NO_GROUND;
				int base = volume.indexUnchecked(x, 0, z);
				for (int y = hole ? Mth.floor(estimate) : seaLevel + BARRIER_ABOVE; y > top; y--) {
					BlockState state = aquifer.computeSubstance(volume.blockX(x), y, volume.blockZ(z), Math.min(density(volume, density, base, y), 0.0F));
					if (state == NoiseColumn.SOLID) {
						ground[index] = y;
						break;
					}
					// shortcut: lava pools in holes this deep are left out, upgrade if they are missed.
					if (fluids.water[index] == NO_GROUND && state.is(this.settings.defaultFluid().getBlock())) {
						fluids.water[index] = y + 1;
					}
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	private Tile sampleSurface(
		final SamplerContext context, final DensityVolume columns, final int[] ground, final int[] water, final int[] dug, final int[] @Nullable [] gaps, final List<StructureStart> structures,
		final int originX, final int originZ, final int border, final boolean plain
	) {
		DensitySamplerSet samplers = this.randomState.samplersWithContext(context);
		// Other sources get the generator's own sampler: mods attach data to it, such as the seed Fabric API needs for End biomes.
		Climate.Sampler climate = this.biomeSource instanceof MultiNoiseBiomeSource
			? this.settings.noiseRouter().createClimateSampler(function -> prefilled(samplers.get(function), function, columns))
			: this.randomState.createClimateSampler(context);
		NoiseBiomeResolver biomeResolver = this.biomeSource.createResolver(climate);
		int size = columns.sizeX();
		int step = columns.stepBlockX();
		boolean near = step <= LodMesher.NEAR_STEP;
		// Looked up again and again for trees and biome borders.
		Long2ObjectOpenHashMap<Holder<Biome>> seen = new Long2ObjectOpenHashMap<>();
		NoiseBiomeResolver noiseBiomes = (x, y, z) -> seen.computeIfAbsent(BlockPos.asLong(x, y, z), key -> biomeResolver.getNoiseBiome(x, y, z));
		BiomeResolver blockBiomes;
		if (near) {
			// Same jagged borders as real chunks, which look up to eight noise biomes per block.
			blockBiomes = new BiomeManager(noiseBiomes, this.biomeZoomSeed);
		} else {
			blockBiomes = (x, y, z) -> noiseBiomes.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z));
		}
		MaterialRuleContext rules = new MaterialRuleContext(this.randomState.materialSystem(), this.randomState, columns, samplers, blockBiomes, null);
		RuleEvaluator evaluator = this.settings.materialRule().value().compile(rules);
		int minY = this.settings.noiseSettings().minY();
		int seaLevel = this.settings.seaLevel();
		BlockState[] surface = new BlockState[size * size];
		Holder<Biome>[] biomes = new Holder[size * size];
		int[] spires = new int[size * size];
		Arrays.fill(spires, NO_GROUND);
		Int2ObjectOpenHashMap<Overhang> overhangs = new Int2ObjectOpenHashMap<>();
		Long2ObjectOpenHashMap<BlockState> icebergs = new Long2ObjectOpenHashMap<>();
		int[] soil = new int[size * size];
		BlockState[][] walls = near ? new BlockState[size * size][] : null;

		for (int x = 0; x < size; x++) {
			int blockX = columns.blockX(x);
			for (int z = 0; z < size; z++) {
				int index = x * size + z;
				int y = ground[index];
				if (y == NO_GROUND) {
					continue;
				}
				int blockZ = columns.blockZ(z);
				int waterHeight = water[index];
				rules.updateXZ(blockX, blockZ, gradient(ground, water, index, size, x, size, step, blockX), gradient(ground, water, index, 1, z, size, step, blockZ));
				rules.updateY(1 + dug[index], y - minY + 1, waterHeight, y);
				surface[index] = evaluator.tryApply(blockX, y, blockZ);
				biomes[index] = rules.getBiome();
				if (dug[index] > 0 && surface[index] != null && surface[index].is(Blocks.DIRT)) {
					rules.updateY(1, y - minY + 1, waterHeight, y);
					surface[index] = evaluator.tryApply(blockX, y, blockZ);
				} else if (biomes[index].is(Biomes.ERODED_BADLANDS)) {
					int spire = this.spire(blockX, blockZ, y, water[index]);
					CarvingMask holes = step <= CARVED_STEP ? this.carver.holes(blockX >> 4, blockZ >> 4) : null;
					while (holes != null && spire > y && holes.getColumn(blockX & 15, blockZ & 15).isCarved(spire)) {
						spire--;
					}
					if (spire > y) {
						y = spire;
						spires[index] = y;
						rules.updateY(1, y - minY + 1, waterHeight, y);
						surface[index] = evaluator.tryApply(blockX, y, blockZ);
					}
				} else if (biomes[index].is(Biomes.FROZEN_OCEAN) || biomes[index].is(Biomes.DEEP_FROZEN_OCEAN)) {
					Long2ObjectOpenHashMap<BlockState> blocks = icebergs;
					this.randomState.materialSystem().surfaceExtensions().extendFrozenOcean(rules.getMinSurfaceLevel(), biomes[index].value(), new BlockColumn() {
						@Override
						public BlockState getBlock(final int at) {
							BlockState placed = blocks.get(BlockPos.asLong(blockX, at, blockZ));
							return placed != null ? placed : at <= ground[index] ? NOT_AIR : at < water[index] ? LodSampler.this.settings.defaultFluid() : NoiseColumn.AIR;
						}

						@Override
						public void setBlock(final int at, final BlockState state) {
							blocks.put(BlockPos.asLong(blockX, at, blockZ), state);
						}
					}, blockX, blockZ, Math.max(ground[index] + 1, water[index]));
				} else if (biomes[index].is(Biomes.ICE_SPIKES) && step <= LodTrees.MAX_STEP) {
					BlockState below;
					do {
						soil[index]++;
						rules.updateY(soil[index] + 1, y - minY + 1 - soil[index], waterHeight, y - soil[index]);
						below = evaluator.tryApply(blockX, y - soil[index], blockZ);
					} while (below != null && below.is(BlockTags.SUBSTRATE_OVERWORLD) && soil[index] < WALL_DEPTH);
					soil[index]--;
				}
				if (near && !this.end && x >= border && z >= border && x < size - border && z < size - border) {
					int lowest = Math.min(Math.min(ground[index - 1], ground[index + 1]), Math.min(ground[index - size], ground[index + size]));
					int depth = lowest == NO_GROUND ? WALL_DEPTH : Math.min(WALL_DEPTH, y - lowest - 1);
					if (depth > 0) {
						walls[index] = new BlockState[depth];
						for (int i = 0; i < depth && y - 1 - i >= minY; i++) {
							rules.updateY(i + 2, y - minY - i, waterHeight, y - 1 - i);
							walls[index][i] = evaluator.tryApply(blockX, y - 1 - i, blockZ);
						}
					}
				}
				if (this.end) {
					overhangs.put(index, island(gaps[index], ground[index], surface[index]));
				} else if (gaps[index] != null && spires[index] == NO_GROUND) {
					overhangs.put(index, this.overhang(context, columns, rules, evaluator, gaps[index], ground[index], waterHeight, surface[index], blockX, blockZ));
				}
			}
		}
		// Only now, because the slopes the surface rules see are those from before.
		for (int i = 0; i < ground.length; i++) {
			ground[i] = Math.max(ground[i], spires[i]);
		}
		LodTrees.Growth growth = new LodTrees.Growth(null, Long2ObjectMaps.emptyMap());
		if (step <= LodTrees.MAX_STEP && !plain) {
			TreeLevel level = this.trees.level(
				ground, water, surface, size, columns.blockX(0), columns.blockZ(0), step, seaLevel, this.settings.defaultFluid(), reuse(biomes, ground, columns, blockBiomes)
			);
			level.soil = soil;
			// shortcut: from cells of two blocks on, the gaps in between are simply filled, upgrade if icebergs change shape while sharpening.
			icebergs.long2ObjectEntrySet().fastForEach(entry -> {
				BlockPos corner = BlockPos.of(entry.getLongKey());
				for (int i = 0; i < step * step; i++) {
					level.setBlock(corner.offset(i / step, 0, i % step), entry.getValue(), 0);
				}
			});
			Set<Holder<Biome>> present = new HashSet<>(Arrays.asList(biomes));
			present.remove(null);
			// Small islands float where there is no land to have a biome. The End has one per chunk.
			for (int i = 0; this.end && i < ground.length; i += Math.max(1, 16 / step)) {
				if (i / size % Math.max(1, 16 / step) == 0 && ground[i] == NO_GROUND) {
					present.add(noiseBiomes.getNoiseBiome(QuartPos.fromBlock(columns.blockX(i / size)), 0, QuartPos.fromBlock(columns.blockZ(i % size))));
				}
			}
			int[] before = overhangs.isEmpty() ? null : ground.clone();
			BlockState[] surfaceBefore = overhangs.isEmpty() ? null : surface.clone();
			growth = this.trees.grow(level, present, structures, originX, originZ, step);
			overhangs.int2ObjectEntrySet().forEach(entry -> {
				int index = entry.getIntKey();
				if (ground[index] != before[index] || surface[index] != surfaceBefore[index]) {
					entry.setValue(resurface(entry.getValue(), ground[index], surface[index]));
				}
			});
		} else if (!structures.isEmpty()) {
			growth = new LodTrees.Growth(LodTrees.outlines(structures, originX, originZ, step), Long2ObjectMaps.emptyMap());
		}
		return new Tile(border, ground, water, surface, biomes, walls, growth, overhangs);
	}

	/**
	 * Air under the ground that one can see into from the side, as pairs of its lowest block and the first solid one above, from the top down; null for ordinary columns.
	 * Starts at cliffs and follows the air inward, so land without any costs next to nothing and caves without an opening nearby stay filled.
	 */
	private int[] @Nullable [] findGaps(final SamplerContext context, final DensityVolume columns, final int[] ground, final int[] water) {
		int size = columns.sizeX();
		int step = columns.stepBlockX();
		int[] open = new int[ground.length];
		for (int i = 0; i < ground.length; i++) {
			open[i] = ground[i] == NO_GROUND ? Integer.MAX_VALUE : Math.max(ground[i] + 1, water[i]);
		}
		Gaps gaps = new Gaps(this.randomState.getSampler(this.settings.noiseRouter().finalDensity()).bind(context), columns, ground, open, new int[ground.length][], new boolean[ground.length]);
		int[] sides = {-size, size, -1, 1};
		int drop = Math.max(OVERHANG_DROP, 2 * step);
		long[] seen = new long[ground.length];
		// Cell and number of each gap that was just found open.
		IntArrayList edge = new IntArrayList();
		for (int cell = 0; cell < ground.length; cell++) {
			for (int side = 0; side < 4 && ground[cell] != NO_GROUND; side++) {
				int other = cell + sides[side];
				if (inside(cell, other, size) && ground[cell] + 1 - open[other] >= drop) {
					int[] own = this.gaps(gaps, cell);
					for (int gap = 0; own != null && gap < Math.min(own.length / 2, 64); gap++) {
						if (own[gap * 2 + 1] > open[other] && (seen[cell] >>> gap & 1L) == 0L) {
							seen[cell] |= 1L << gap;
							edge.add(cell << 6 | gap);
						}
					}
				}
			}
		}
		for (int distance = step; distance < OVERHANG_REACH && !edge.isEmpty(); distance += step) {
			IntArrayList last = edge;
			edge = new IntArrayList();
			for (int i = 0; i < last.size(); i++) {
				int cell = last.getInt(i) >> 6;
				int from = last.getInt(i) & 63;
				int[] own = gaps.found[cell];
				for (int side : sides) {
					int other = cell + side;
					// Where the land next door is lower than the air here, there is nothing left to hollow out.
					int[] next = inside(cell, other, size) && ground[other] != NO_GROUND && ground[other] > own[from * 2] ? this.gaps(gaps, other) : null;
					for (int gap = 0; next != null && gap < Math.min(next.length / 2, 64); gap++) {
						if ((seen[other] >>> gap & 1L) == 0L && next[gap * 2] < own[from * 2 + 1] && next[gap * 2 + 1] > own[from * 2]) {
							seen[other] |= 1L << gap;
							edge.add(other << 6 | gap);
						}
					}
				}
			}
		}
		int[][] result = new int[ground.length][];
		for (int cell = 0; cell < ground.length; cell++) {
			if (seen[cell] != 0L) {
				IntArrayList kept = new IntArrayList();
				for (int gap = 0; gap < Math.min(gaps.found[cell].length / 2, 64); gap++) {
					if ((seen[cell] >>> gap & 1L) != 0L) {
						kept.add(gaps.found[cell][gap * 2]);
						kept.add(gaps.found[cell][gap * 2 + 1]);
					}
				}
				result[cell] = kept.toIntArray();
			}
		}
		return result;
	}

	/** For floating land: the bottom of each column's highest rock, then tops and bottoms of what floats below, all exclusive tops and inclusive bottoms. */
	private int[] @Nullable [] findIslands(final SamplerContext context, final DensityVolume columns, final int[] ground) {
		DensitySampler.Bound density = this.randomState.getSampler(this.settings.noiseRouter().finalDensity()).bind(context);
		int size = columns.sizeX();
		int step = columns.stepBlockX();
		int minY = this.settings.noiseSettings().minY();
		int stepY = step <= EXACT_STEP ? ISLAND_CELL : STEP_Y;
		int group = Math.max(1, 16 / step);
		int[][] result = new int[ground.length][];
		for (int firstX = 0; firstX < size; firstX += group) {
			for (int firstZ = 0; firstZ < size; firstZ += group) {
				int endX = Math.min(size, firstX + group);
				int endZ = Math.min(size, firstZ + group);
				int high = NO_GROUND;
				for (int x = firstX; x < endX; x++) {
					for (int z = firstZ; z < endZ; z++) {
						high = Math.max(high, ground[x * size + z]);
					}
				}
				if (high == NO_GROUND) {
					continue;
				}
				DensityVolume lines = new DensityVolume(
					endX - firstX, (high - minY) / stepY + 1, endZ - firstZ, columns.blockX(firstX), minY, columns.blockZ(firstZ), step, stepY, step
				);
				try (ScopedDensityBuffer buffer = density.sampleVolume(lines)) {
					for (int x = firstX; x < endX; x++) {
						for (int z = firstZ; z < endZ; z++) {
							int top = ground[x * size + z];
							if (top != NO_GROUND) {
								result[x * size + z] = islands(lines, buffer, lines.indexUnchecked(x - firstX, 0, z - firstZ), top, Math.max(2, step / 2));
							}
						}
					}
				}
			}
		}
		return result;
	}

	private static int[] islands(final DensityVolume lines, final DensityBuffer density, final int base, final int top, final int thinnest) {
		IntArrayList edges = new IntArrayList();
		boolean solid = true;
		int stepY = lines.stepBlockY();
		// The ground itself is known better than from here, so start with the first corner of rock below it.
		int y = (top - lines.minBlockY()) / stepY;
		while (y > 0 && density.get(base + y) <= 0.0F) {
			y--;
		}
		for (; y > 0; y--) {
			float above = density.get(base + y);
			float below = density.get(base + y - 1);
			if (above > 0.0F == below > 0.0F) {
				continue;
			}
			// The lowest block of rock over air, or the lowest of air over rock.
			float share = below / (below - above) * stepY;
			int edge = lines.blockY(y - 1) + (solid ? Mth.floor(share) + 1 : Mth.ceil(share));
			solid = !solid;
			if (!edges.isEmpty() && edges.getInt(edges.size() - 1) - edge < thinnest) {
				// Too thin to see: leave out the slit or the sliver.
				edges.removeInt(edges.size() - 1);
			} else {
				edges.add(Math.min(edge, top));
			}
		}
		if (solid) {
			edges.add(lines.minBlockY());
		}
		return edges.toIntArray();
	}

	/** shortcut: all of one block, upgrade once the islands of other generators have layers. */
	private static Overhang island(final int[] edges, final int ground, final @Nullable BlockState surface) {
		List<LodTrees.Run> rock = new ArrayList<>();
		BlockState filling = surface == null ? NOT_AIR : surface;
		int top = ground + 1;
		for (int i = 0; i < edges.length; i += 2) {
			int bottom = edges[i];
			rock.add(new LodTrees.Run(bottom, top, filling));
			top = i + 1 < edges.length ? edges[i + 1] : bottom;
		}
		return new Overhang(NO_GROUND, NO_GROUND, filling, rock.reversed().toArray(LodTrees.Run[]::new));
	}

	/** The rock again after a lava pool or a village path changed the top of the land. */
	private static Overhang resurface(final Overhang overhang, final int ground, final @Nullable BlockState surface) {
		List<LodTrees.Run> rock = new ArrayList<>();
		boolean solid = false;
		for (LodTrees.Run run : overhang.rock()) {
			solid |= run.bottom() <= ground && ground < run.top();
			if (run.bottom() < ground) {
				rock.add(new LodTrees.Run(run.bottom(), Math.min(run.top(), ground), run.state()));
			}
		}
		if (!solid) {
			// Only air is left there, which real pools do not form over either.
			return overhang;
		}
		rock.add(new LodTrees.Run(ground, ground + 1, surface == null ? NOT_AIR : surface));
		return new Overhang(overhang.floor(), overhang.water(), overhang.surface(), rock.toArray(LodTrees.Run[]::new));
	}

	/** Whether the cell beside another one is still in the square; indices wrap around at its sides. */
	private static boolean inside(final int cell, final int other, final int size) {
		return other >= 0 && other < size * size && (other / size == cell / size || other % size == cell % size);
	}

	/** All the air under the ground so far, open or not. */
	private record Gaps(DensitySampler.Bound density, DensityVolume columns, int[] ground, int[] open, int[] @Nullable [] found, boolean[] known) {
	}

	/** Looks at 8 by 8 blocks at once, which cost little more than one column. */
	private int @Nullable [] gaps(final Gaps gaps, final int cell) {
		if (gaps.known[cell]) {
			return gaps.found[cell];
		}
		int size = gaps.columns.sizeX();
		int step = gaps.columns.stepBlockX();
		int group = Math.max(1, 8 / step);
		int reach = OVERHANG_REACH / step;
		int firstX = cell / size / group * group;
		int firstZ = cell % size / group * group;
		int endX = Math.min(size, firstX + group);
		int endZ = Math.min(size, firstZ + group);
		int low = Integer.MAX_VALUE;
		for (int x = Math.max(0, firstX - reach); x < Math.min(size, endX + reach); x++) {
			for (int z = Math.max(0, firstZ - reach); z < Math.min(size, endZ + reach); z++) {
				low = Math.min(low, gaps.open[x * size + z]);
			}
		}
		int high = NO_GROUND;
		for (int x = firstX; x < endX; x++) {
			for (int z = firstZ; z < endZ; z++) {
				gaps.known[x * size + z] = true;
				high = Math.max(high, gaps.ground[x * size + z]);
			}
		}
		int minY = this.settings.noiseSettings().minY();
		int from = Math.max(minY, minY + (Math.floorDiv(low - minY, STEP_Y) - 1) * STEP_Y);
		if (high < from) {
			// The bottom of deep water, below everything one can look into from around here.
			return null;
		}
		DensityVolume lines = new DensityVolume(endX - firstX, high - from + 1, endZ - firstZ, gaps.columns.blockX(firstX), from, gaps.columns.blockZ(firstZ), step, 1, step);
		try (ScopedDensityBuffer buffer = gaps.density.sampleVolume(lines)) {
			for (int x = firstX; x < endX; x++) {
				for (int z = firstZ; z < endZ; z++) {
					int top = gaps.ground[x * size + z];
					if (top == NO_GROUND) {
						continue;
					}
					CarvingMask holes = step <= CARVED_STEP ? this.carver.holes(gaps.columns.blockX(x) >> 4, gaps.columns.blockZ(z) >> 4) : null;
					CarvingMask.Column hole = holes == null ? null : holes.getColumn(gaps.columns.blockX(x) & 15, gaps.columns.blockZ(z) & 15);
					int base = lines.indexUnchecked(x - firstX, 0, z - firstZ) - from;
					IntArrayList found = new IntArrayList();
					int air = NO_GROUND;
					for (int y = top - 1; y >= from - 1; y--) {
						boolean solid = y < from || buffer.get(base + y) > 0.0F && (hole == null || !hole.isCarved(y));
						if (solid && air != NO_GROUND) {
							// Slits lower than half a cell would only flicker.
							if (air - y >= Math.max(1, step / 2) && air + 1 > low) {
								found.add(y + 1);
								found.add(air + 1);
							}
							air = NO_GROUND;
						} else if (!solid && air == NO_GROUND) {
							air = y;
						}
					}
					gaps.found[x * size + z] = found.isEmpty() ? null : found.toIntArray();
				}
			}
		}
		return gaps.found[cell];
	}

	private Overhang overhang(
		final SamplerContext context, final DensityVolume columns, final MaterialRuleContext rules, final RuleEvaluator evaluator, final int[] gaps, final int ground, final int waterHeight,
		final @Nullable BlockState surface, final int blockX, final int blockZ
	) {
		int step = columns.stepBlockX();
		List<LodTrees.Run> rock = new ArrayList<>();
		int top = ground + 1;
		for (int gap = 0; gap < gaps.length; gap += 2) {
			int bottom = gaps[gap + 1];
			int end = top;
			BlockState state = gap == 0 ? surface : null;
			for (int y = top - 1; y >= bottom; y--) {
				BlockState here = state;
				if (y == top - 1 ? gap > 0 : step <= LodMesher.NEAR_STEP && top - y > step) {
					rules.updateY(top - y, y - bottom + 1, gap == 0 ? waterHeight : NO_GROUND, y);
					here = top - y > WALL_DEPTH ? null : evaluator.tryApply(blockX, y, blockZ);
				}
				if (here != state && y < top - 1) {
					rock.add(new LodTrees.Run(y + 1, end, state == null ? NOT_AIR : state));
					end = y + 1;
				}
				state = here;
			}
			rock.add(new LodTrees.Run(bottom, end, state == null ? NOT_AIR : state));
			top = gaps[gap];
		}
		int floor = top - 1;
		int water = NO_GROUND;
		int seaLevel = this.settings.seaLevel();
		if (top < seaLevel && !this.settings.defaultFluid().isAir()) {
			// Only the aquifer knows whether a hole this deep is flooded.
			Fluids fluids = new Fluids(context, columns, null, null, null);
			BlockState below = this.aquifer(fluids, blockX, blockZ, blockX, blockZ, seaLevel + BARRIER_ABOVE).computeSubstance(blockX, top, blockZ, -1.0);
			water = below != NoiseColumn.SOLID && below.is(this.settings.defaultFluid().getBlock()) ? Math.min(seaLevel, gaps[gaps.length - 1]) : NO_GROUND;
		}
		rules.updateY(1, floor - this.settings.noiseSettings().minY() + 1, water, floor);
		BlockState state = evaluator.tryApply(blockX, floor, blockZ);
		return new Overhang(floor, water, state == null ? NOT_AIR : state, rock.reversed().toArray(LodTrees.Run[]::new));
	}

	/** Looking up a biome takes longer than planting a tree, so inside biomes the ones known from the surface will do. */
	private static BiomeResolver reuse(final Holder<Biome>[] known, final int[] ground, final DensityVolume columns, final BiomeResolver exact) {
		int size = columns.sizeX();
		return (x, y, z) -> {
			int cellX = Math.floorDiv(x - columns.minBlockX(), columns.stepBlockX());
			int cellZ = Math.floorDiv(z - columns.minBlockZ(), columns.stepBlockZ());
			if (cellX >= 0 && cellZ >= 0 && cellX < size - 1 && cellZ < size - 1) {
				int index = cellX * size + cellZ;
				Holder<Biome> biome = known[index];
				if (biome != null && biome == known[index + 1] && biome == known[index + size] && biome == known[index + size + 1] && y >= ground[index] - STEP_Y) {
					return biome;
				}
			}
			return exact.getBiome(x, y, z);
		};
	}

	/** The top of the eroded badlands spire on a column, or its ground if it has none. */
	private int spire(final int blockX, final int blockZ, final int y, final int water) {
		NoiseColumn column = new NoiseColumn(y, this.settings.noiseSettings().minY() + this.settings.noiseSettings().height() - y);
		column.setSolid(y);
		if (water != NO_GROUND) {
			column.setFluid(water - 1, this.settings.defaultFluid());
		}
		this.randomState.materialSystem().surfaceExtensions().extendErodedBadlands(column, blockX, blockZ);
		return column.findTopSolidBlockY();
	}

	/** Height change over two blocks, which is what the surface rules' steepness check expects. Like vanilla, it does not look into the next chunk. */
	private static int gradient(final int[] ground, final int[] water, final int index, final int stride, final int position, final int size, final int step, final int block) {
		int first = position == 0 || step == 1 && (block & 15) == 0 ? index : index - stride;
		int last = position == size - 1 || step == 1 && (block & 15) == 15 ? index : index + stride;
		int before = Math.max(ground[first], water[first] - (water[first] == NO_GROUND ? 0 : 1));
		int after = Math.max(ground[last], water[last] - (water[last] == NO_GROUND ? 0 : 1));
		return before == NO_GROUND || after == NO_GROUND ? 0 : Math.round((after - before) / (float)step);
	}

	/** Climate noise that ignores height is sampled for the whole tile at once instead of column by column. */
	private static DensitySampler.Bound prefilled(final DensitySampler.Bound sampler, final DensityFunction function, final DensityVolume columns) {
		if ((function.domainAxes() & DensityFunction.AXIS_Y) != 0) {
			return sampler;
		}
		DensityBuffer values = DensityBuffer.createUnpooled(columns.size());
		sampler.sampleVolume(values, columns);
		return new DensitySampler() {
			@Override
			public void sampleVolume(final SamplerContext context, final DensityBuffer output, final DensityVolume volume) {
				sampler.sampleVolume(output, volume);
			}

			@Override
			public float sampleValue(final SamplerContext context, final int x, final int y, final int z) {
				int index = columns.indexOfBlock(x, 0, z);
				return index != DensityVolume.NO_BLOCK ? values.get(index) : sampler.sampleValue(x, y, z);
			}
		}.bind(sampler.context());
	}
}
