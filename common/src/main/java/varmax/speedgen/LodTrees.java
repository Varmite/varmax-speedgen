package varmax.speedgen;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChorusFlowerBlock;
import net.minecraft.world.level.block.ChorusPlantBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.BambooFeature;
import net.minecraft.world.level.levelgen.feature.BlockBlobFeature;
import net.minecraft.world.level.levelgen.feature.BlockColumnFeature;
import net.minecraft.world.level.levelgen.feature.BlueIceFeature;
import net.minecraft.world.level.levelgen.feature.DiskFeature;
import net.minecraft.world.level.levelgen.feature.ChorusPlantFeature;
import net.minecraft.world.level.levelgen.feature.EndGatewayFeature;
import net.minecraft.world.level.levelgen.feature.EndIslandFeature;
import net.minecraft.world.level.levelgen.feature.EndSpikeFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FallenTreeFeature;
import net.minecraft.world.level.levelgen.feature.IcebergFeature;
import net.minecraft.world.level.levelgen.feature.LakeFeature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.SpikeFeature;
import net.minecraft.world.level.levelgen.feature.TemplateFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.VegetationPatchFeature;
import net.minecraft.world.level.levelgen.feature.VinesFeature;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.placement.FeaturePlacer;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.EndCityStructure;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Runs the generator's own tree features, with the seeds chunk decoration would use, on LOD heights. */
public final class LodTrees {
	/** Largest cell size that gets every tree where it really grows; coarser tiles use {@link #canopy}. */
	static final int MAX_STEP = 8;
	/** Blocks around a tile whose trees count too: they can lean in from the next chunk, and where those stand depends on the one after that. */
	static final int BORDER = 32;
	/** What is worth placing on a first look at coarse land. */
	private static final Set<Kind> QUICK = EnumSet.of(Kind.GROUNDWORK, Kind.TREE, Kind.ISLAND, Kind.LANDMARK);
	private static final Set<Block> SOIL = Set.of(Blocks.DIRT, Blocks.GRAVEL, Blocks.CLAY);
	/** End cities stand out against nothing but sky, so they stay visible for longer, see {@link #outlines}. */
	private static final int MAX_CITY_STEP = 32;
	/** Bridges are thinner than this, and would look as wide as towers in coarse cells. */
	private static final int MIN_OUTLINE = 6;
	/** Cells this wide get typical crowns of their biome, anything coarser only blends in their colour and height. */
	static final int CROWN_STEP = 16;
	/** Largest cell size that gets grass, kelp, stairs and other blocks that are not cubes. shortcut: beyond that plants are left out, upgrade if meadows or reefs visibly end. */
	static final int MAX_PLANT_STEP = 2;
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final int Y_OFFSET = 2048;
	private static final int Y_BITS = 13;
	private static final Canopy NO_CANOPY = new Canopy(0.0F, 0, null, new Run[0]);

	private final NoiseBasedChunkGenerator generator;
	private final PositionalRandomFactory regionRandom;
	private final long seed;
	private final @Nullable LodSource source;
	private final DimensionType dimension;
	private final Contents contents;
	private final @Nullable LodStructures structures;
	private final boolean end;
	private final List<Planting> plantings = new ArrayList<>();
	private final Map<CanopyKey, Canopy> canopies = new ConcurrentHashMap<>();
	private final Set<PlacedFeature> reported = ConcurrentHashMap.newKeySet();

	private enum Kind { TREE, WATER_PLANT, LAND_PLANT, GROUND, ISLAND, GROUNDWORK, LANDMARK, FROST }

	private record Planting(int step, int index, PlacedFeature feature, Kind kind) {
		/** Whether it looks for caves, which takes long and finds few. */
		private boolean searches() {
			return this.feature.placement().stream().anyMatch(EnvironmentScanPlacement.class::isInstance);
		}
	}

	/** What to put on the land. */
	public record Contents(boolean trees, boolean waterPlants, boolean landPlants, boolean structures) {
		public static final Contents ALL = new Contents(true, true, true, true);

		private boolean has(final Kind kind) {
			return switch (kind) {
				case TREE -> this.trees;
				case WATER_PLANT -> this.waterPlants;
				case LAND_PLANT -> this.landPlants;
				case GROUNDWORK, LANDMARK -> this.structures;
				case GROUND, ISLAND, FROST -> true;
			};
		}
	}

	/** Vertical stretch of one block in a cell; top is exclusive. */
	record Run(int bottom, int top, BlockState state) {
	}

	/** What share of the land a biome's trees cover, how far their tops are above the ground, and with what. */
	record Canopy(float coverage, int height, @Nullable BlockState leaves, @Nullable Run[] crowns) {
		/** One of the measured crowns, or null for a clearing; the same hash always gives the same one. Heights are above the ground. */
		@Nullable Run crown(final long hash) {
			return this.crowns.length == 0 ? null : this.crowns[(int)Long.remainderUnsigned(hash, this.crowns.length)];
		}
	}

	private record CanopyKey(Holder<Biome> biome, BlockState surface) {
	}

	LodTrees(
		final NoiseBasedChunkGenerator generator, final long seed, final DimensionType dimension, final @Nullable LodSource source,
		final Contents contents, final LodSampler sampler, final RandomState randomState
	) {
		this.regionRandom = randomState.getOrCreateRandomFactory(Identifier.withDefaultNamespace("worldgen_region_random"));
		this.contents = contents;
		this.end = sampler.isEnd();
		this.structures = contents.structures && source != null ? new LodStructures(source, dimension, sampler) : null;
		this.generator = generator;
		this.seed = seed;
		this.source = source;
		this.dimension = dimension;
		// Same call as ChunkGenerator.featuresPerStep, because a feature's position in this list is part of its seed.
		List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
			List.copyOf(generator.getBiomeSource().possibleBiomes()), biome -> generator.getBiomeGenerationSettings(biome).features(), true
		);
		for (int step = 0; step < steps.size(); step++) {
			List<PlacedFeature> features = steps.get(step).features();
			for (int index = 0; index < features.size(); index++) {
				List<Feature> parts = features.get(index).getFeatures().map(Holder::value).toList();
				// Patches of moss in pale gardens; those in caves are not seen.
				boolean moss = parts.stream().anyMatch(VegetationPatchFeature.class::isInstance) && features.get(index).placement().stream().anyMatch(HeightmapPlacement.class::isInstance);
				Kind kind = moss || parts.stream().anyMatch(DiskFeature.class::isInstance) || source != null && parts.stream().allMatch(LodTrees::isSoil) ? Kind.GROUND
					: parts.stream().anyMatch(EndIslandFeature.class::isInstance) ? Kind.ISLAND
					: parts.stream().anyMatch(SnowAndFreezeFeature.class::isInstance) ? Kind.FROST
					: parts.stream().anyMatch(LodTrees::isAquatic) ? Kind.WATER_PLANT
					: parts.stream().anyMatch(LodTrees::isTree) ? Kind.TREE
					: parts.stream().anyMatch(LodTrees::isGroundwork) ? Kind.GROUNDWORK
					: isLandmark(parts, step) ? Kind.LANDMARK
					: step == GenerationStep.Decoration.VEGETAL_DECORATION.ordinal() && parts.stream().anyMatch(LodTrees::isLandPlant) ? Kind.LAND_PLANT
					: null;
				if (kind != null) {
					this.plantings.add(new Planting(step, index, features.get(index), kind));
				}
			}
		}
	}

	/** Blobs of dirt, gravel or clay in the rock: plants grow on them but not on stone. Those that depend on air nearby would need every cave, but none of vanilla's soil does. */
	private static boolean isSoil(final Feature feature) {
		return feature instanceof OreFeature ore && ore.discardChanceOnAirExposure() == 0.0F && ore.targetStates().stream().allMatch(target -> SOIL.contains(target.state().getBlock()));
	}

	/** Lava pools, boulders and icebergs, which are there before anything gets built on them. */
	private static boolean isGroundwork(final Feature feature) {
		return feature instanceof LakeFeature || feature instanceof BlockBlobFeature || feature instanceof IcebergFeature || feature instanceof BlueIceFeature;
	}

	/** Desert wells, ice spikes, and the pillars and gateways of the End. shortcut: springs are left out because LODs have no flowing water, upgrade if waterfalls are missed. */
	private static boolean isLandmark(final List<Feature> parts, final int step) {
		return parts.stream().anyMatch(feature -> feature instanceof SpikeFeature || feature instanceof EndSpikeFeature || feature instanceof EndGatewayFeature
			// In other steps these are fossils, deep under the ground.
			|| feature instanceof TemplateFeature && step == GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal());
	}

	private static boolean isTree(final Feature feature) {
		return feature instanceof TreeFeature || feature instanceof FallenTreeFeature || feature instanceof AbstractHugeMushroomFeature || feature instanceof ChorusPlantFeature;
	}

	/** Whether a feature places blocks that stand in water, such as seagrass, kelp and corals. */
	private static boolean isAquatic(final Feature feature) {
		List<Holder<BlockStateProvider>> providers = switch (feature) {
			case SimpleBlockFeature simple -> List.of(simple.toPlace());
			case BlockColumnFeature column -> column.layers().stream().map(BlockColumnFeature.Layer::state).toList();
			default -> List.of();
		};
		try {
			return providers.stream().anyMatch(provider -> isPlant(provider.value().getState(null, RandomSource.create(0L), BlockPos.ZERO)));
		} catch (RuntimeException e) {
			// Providers that look at the world around them do not place water plants in vanilla.
			return false;
		}
	}

	/** Grass, flowers, sugar cane, cactus, bamboo, vines and the like. */
	private static boolean isLandPlant(final Feature feature) {
		return feature instanceof SimpleBlockFeature || feature instanceof BlockColumnFeature || feature instanceof BambooFeature || feature instanceof VinesFeature;
	}

	/** For mixins, which cannot see the level itself. */
	public static boolean isLodLevel(final Object level) {
		return level instanceof TreeLevel;
	}

	/** Whether updates after a tree has grown would change more than its leaves' distances. */
	public static boolean needsUpdates(final WorldGenLevel level) {
		if (!(level instanceof TreeLevel lods)) {
			return true;
		}
		boolean fragile = lods.fragile;
		lods.fragile = false;
		return fragile;
	}

	public static ChunkGenerator generatorOf(final WorldGenLevel level) {
		return ((TreeLevel)level).generator();
	}

	public static StructureTemplateManager templatesOf(final WorldGenLevel level) {
		return ((TreeLevel)level).templates();
	}

	public static boolean isBuildingStructures() {
		return LodStructures.BUILDING.get();
	}

	private static boolean isPlant(final BlockState state) {
		return state.getFluidState().is(FluidTags.WATER) && !(state.getBlock() instanceof LiquidBlock) && !isVisible(state);
	}

	/** Blocks drawn as plain cubes; everything else keeps its model. */
	private static boolean isVisible(final BlockState state) {
		return !(state.getBlock() instanceof HalfTransparentBlock) && (
			// shortcut: water and lava of wells and pits are full opaque cubes and do not flow, upgrade if they stand out.
			state.getBlock() instanceof LiquidBlock || state.getBlock() instanceof LeavesBlock || state.getBlock() instanceof ChorusPlantBlock || state.getBlock() instanceof ChorusFlowerBlock
				|| state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
		);
	}

	/** Stairs, slabs and fences of buildings fill whole cells once those are bigger than a block. */
	private static boolean fills(final BlockState state) {
		return isVisible(state) || !state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
	}

	/** Runs per cell, bottom to top, indexed like {@link LodMesher}'s columns, and blocks that are not cubes by position. */
	record Growth(Run[] @Nullable [] runs, Long2ObjectMap<BlockState> models) {
	}

	void rest() {
		if (this.structures != null) {
			this.structures.rest();
		}
	}

	/** The structures on and around a tile. */
	List<StructureStart> structures(final int originX, final int originZ, final int step) {
		int span = LodSampler.CELLS * step;
		return this.structures == null || step > (this.end ? MAX_CITY_STEP : MAX_STEP) ? List.of() : this.structures.near(originX - BORDER, originZ - BORDER, originX + span + BORDER - 1, originZ + span + BORDER - 1);
	}

	/** Those that can shape an area's land. */
	List<StructureStart> structuresIn(final int minX, final int minZ, final int maxX, final int maxZ) {
		return this.structures == null ? List.of() : this.structures.near(minX - LodStructures.BEARD_RADIUS, minZ - LodStructures.BEARD_RADIUS, maxX + LodStructures.BEARD_RADIUS, maxZ + LodStructures.BEARD_RADIUS);
	}

	/** The boxes around the parts of buildings, moved to whole cells. */
	static Run[] @Nullable [] outlines(final List<StructureStart> starts, final int originX, final int originZ, final int step) {
		Run[][] result = new Run[LodMesher.SIZE * LodMesher.SIZE][];
		for (StructureStart start : starts) {
			for (StructurePiece piece : start.getStructure() instanceof EndCityStructure ? start.getPieces() : List.<StructurePiece>of()) {
				BoundingBox box = piece.getBoundingBox();
				if (Math.min(box.getXSpan(), box.getZSpan()) < MIN_OUTLINE) {
					continue;
				}
				int countX = Math.max(1, Math.round(box.getXSpan() / (float)step));
				int countZ = Math.max(1, Math.round(box.getZSpan() / (float)step));
				int firstX = Math.round((box.minX() + box.getXSpan() / 2.0F - originX) / step - countX / 2.0F) + 1;
				int firstZ = Math.round((box.minZ() + box.getZSpan() / 2.0F - originZ) / step - countZ / 2.0F) + 1;
				for (int x = Math.max(0, firstX); x < Math.min(LodMesher.SIZE, firstX + countX); x++) {
					for (int z = Math.max(0, firstZ); z < Math.min(LodMesher.SIZE, firstZ + countZ); z++) {
						int cell = x * LodMesher.SIZE + z;
						result[cell] = join(result[cell], box.minY(), box.maxY() + 1);
					}
				}
			}
		}
		return result;
	}

	/** Adds a run of purpur to others, which become one where they touch. */
	private static Run[] join(final Run @Nullable [] runs, final int bottom, final int top) {
		List<Run> result = new ArrayList<>();
		int from = bottom;
		int to = top;
		for (Run run : runs == null ? new Run[0] : runs) {
			if (run.top() < from || run.bottom() > to) {
				result.add(run);
			} else {
				from = Math.min(from, run.bottom());
				to = Math.max(to, run.top());
			}
		}
		result.add(new Run(from, to, Blocks.PURPUR_BLOCK.defaultBlockState()));
		result.sort(Comparator.comparingInt(Run::bottom));
		return result.toArray(Run[]::new);
	}

	/** {@code ground} is that of the tile's cells, which starts {@code border} cells before its origin. {@code pause} runs between chunks; without it coarse land gets only trees and buildings. */
	Growth grow(
		final TreeLevel level, final Set<Holder<Biome>> biomes, final List<StructureStart> starts, final int originX, final int originZ, final int step, final int[] ground, final int border,
		final @Nullable Runnable pause
	) {
		int span = LodSampler.CELLS * step;
		if (step == MAX_STEP) {
			return new Growth(this.crowns(level, biomes, starts, originX, originZ, pause), new Long2ObjectOpenHashMap<>());
		}
		this.plant(level, biomes, starts, pause == null && step > MAX_PLANT_STEP ? QUICK : EnumSet.allOf(Kind.class), pause, finished -> {
		});
		Long2ObjectOpenHashMap<BlockState> models = new Long2ObjectOpenHashMap<>();
		if (level.blocks.isEmpty()) {
			return new Growth(null, models);
		}

		// Layers of the coarsest crowns are two blocks high, which halves their faces.
		int layer = Math.max(1, step / 2);
		Int2IntOpenHashMap weights = new Int2IntOpenHashMap();
		Int2ObjectOpenHashMap<BlockState> states = new Int2ObjectOpenHashMap<>();
		level.blocks.long2ObjectEntrySet().fastForEach(entry -> {
			long pos = entry.getLongKey();
			int x = Math.floorDiv(BlockPos.getX(pos) - originX, step) + 1;
			int z = Math.floorDiv(BlockPos.getZ(pos) - originZ, step) + 1;
			BlockState state = entry.getValue();
			boolean built = level.built.contains(pos);
			if (!built && isFrost(state)) {
				return;
			}
			if (step <= MAX_PLANT_STEP && x > 0 && z > 0 && x <= LodSampler.CELLS && z <= LodSampler.CELLS && !isVisible(state) && state.getRenderShape() == RenderShape.MODEL) {
				// Plants stand on the cell as it is drawn.
				int drawn = ground[(x - 1 + border) * (LodSampler.CELLS + 2 * border) + z - 1 + border];
				int land = level.groundAt(BlockPos.getX(pos), BlockPos.getZ(pos));
				// At the rims of islands only one of them may be there.
				int lift = step == 1 || built || drawn == LodSampler.NO_GROUND || land == LodSampler.NO_GROUND ? 0 : drawn - land;
				models.put(BlockPos.asLong(BlockPos.getX(pos), BlockPos.getY(pos) + lift, BlockPos.getZ(pos)), state);
			}
			if (x >= 0 && z >= 0 && x < LodMesher.SIZE && z < LodMesher.SIZE && (isVisible(state) || built && step > MAX_PLANT_STEP && fills(state))) {
				int key = x * LodMesher.SIZE + z << Y_BITS | (BlockPos.getY(pos) + Y_OFFSET) / layer;
				// Trunks and walls are thinner than coarse cells but still have to hold up crowns and roofs.
				weights.addTo(key, built || state.is(BlockTags.LOGS) ? step : 1);
				states.putIfAbsent(key, state);
			}
		});
		int[] keys = weights.int2IntEntrySet().stream().filter(entry -> entry.getIntValue() * 5 >= step * step * layer * 2).mapToInt(Int2IntOpenHashMap.Entry::getIntKey).sorted().toArray();
		Run[][] result = new Run[LodMesher.SIZE * LodMesher.SIZE][];
		List<Run> column = new ArrayList<>();
		for (int i = 0; i < keys.length; ) {
			int start = i;
			BlockState state = states.get(keys[i]);
			do {
				i++;
			} while (i < keys.length && keys[i] == keys[i - 1] + 1 && states.get(keys[i]) == state);
			int cell = keys[start] >> Y_BITS;
			int bottom = (keys[start] & (1 << Y_BITS) - 1) * layer - Y_OFFSET;
			column.add(new Run(bottom, bottom + (i - start) * layer, state));
			if (i == keys.length || keys[i] >> Y_BITS != cell) {
				// On slopes the cell can be lower than the block that a trunk or wall stands on.
				Run first = column.getFirst();
				int top = ground[(cell / LodMesher.SIZE - 1 + border) * (LodSampler.CELLS + 2 * border) + cell % LodMesher.SIZE - 1 + border];
				int floor = top + 1;
				if (step > 1 && top != LodSampler.NO_GROUND && !(first.state.getBlock() instanceof LeavesBlock) && first.bottom > floor && first.bottom - floor <= 2 * step) {
					column.set(0, new Run(floor, first.top, first.state));
				}
				result[cell] = column.toArray(Run[]::new);
				column.clear();
			}
		}
		return new Growth(result, models);
	}

	/** One box of leaves per cell that a tree stands in or that leaves mostly cover, and one with a roof per cell of a building. */
	private Run[] @Nullable [] crowns(final TreeLevel level, final Set<Holder<Biome>> biomes, final List<StructureStart> starts, final int originX, final int originZ, final @Nullable Runnable pause) {
		int cells = LodMesher.SIZE * LodMesher.SIZE;
		// One bit per block column of a cell.
		long[] columns = new long[cells];
		boolean[] trunks = new boolean[cells];
		int[] bottoms = new int[cells];
		int[] tops = new int[cells];
		BlockState[] leaves = new BlockState[cells];
		Arrays.fill(bottoms, Integer.MAX_VALUE);
		Arrays.fill(tops, Integer.MIN_VALUE);
		Building[] buildings = new Building[cells];
		// Thousands of trees would not fit in memory at once.
		this.plant(level, biomes, starts, pause == null ? QUICK : EnumSet.allOf(Kind.class), pause, finished -> {
			level.blocks.long2ObjectEntrySet().fastForEach(entry -> {
				if (BlockPos.getX(entry.getLongKey()) >= finished) {
					return;
				}
				int blockX = BlockPos.getX(entry.getLongKey()) - originX + MAX_STEP;
				int blockZ = BlockPos.getZ(entry.getLongKey()) - originZ + MAX_STEP;
				BlockState state = entry.getValue();
				if (blockX < 0 || blockZ < 0 || blockX >= LodMesher.SIZE * MAX_STEP || blockZ >= LodMesher.SIZE * MAX_STEP) {
					return;
				}
				int cell = blockX / MAX_STEP * LodMesher.SIZE + blockZ / MAX_STEP;
				long column = 1L << (blockX % MAX_STEP * MAX_STEP + blockZ % MAX_STEP);
				if (level.built.contains(entry.getLongKey())) {
					if (fills(state)) {
						buildings[cell] = buildings[cell] == null ? new Building() : buildings[cell];
						buildings[cell].add(BlockPos.getY(entry.getLongKey()), column, state);
					}
					return;
				}
				if (!isVisible(state) || isFrost(state)) {
					return;
				}
				trunks[cell] |= isTrunk(state);
				if (!isTrunk(state)) {
					int y = BlockPos.getY(entry.getLongKey());
					columns[cell] |= column;
					bottoms[cell] = Math.min(bottoms[cell], y);
					tops[cell] = Math.max(tops[cell], y + 1);
					leaves[cell] = leaves[cell] == null ? state : leaves[cell];
				}
			});
			level.blocks.long2ObjectEntrySet().removeIf(entry -> BlockPos.getX(entry.getLongKey()) < finished);
			level.built.removeIf(pos -> BlockPos.getX(pos) < finished);
		});
		Run[][] result = new Run[cells][];
		for (int cell = 0; cell < cells; cell++) {
			int covered = Long.bitCount(columns[cell]);
			// Chorus is too thin for whole cells, so only as many of them are filled as it really covers. The multiplication scrambles the bits.
			boolean chorus = leaves[cell] != null && (leaves[cell].getBlock() instanceof ChorusPlantBlock || leaves[cell].getBlock() instanceof ChorusFlowerBlock);
			if (chorus ? (columns[cell] * 0x9E3779B97F4A7C15L >>> 58) < covered : leaves[cell] != null && (trunks[cell] || covered * 5 >= MAX_STEP * MAX_STEP * 2)) {
				// Even heights, so that more neighbours line up and share faces.
				result[cell] = new Run[]{new Run(bottoms[cell] & ~1, tops[cell] + 1 & ~1, leaves[cell])};
			}
			// Buildings stay even if a tree reaches over them.
			if (buildings[cell] != null && Long.bitCount(buildings[cell].columns) * 5 >= MAX_STEP * MAX_STEP) {
				result[cell] = buildings[cell].runs();
			}
		}
		return result;
	}

	/** What the blocks of a building in one coarse cell add up to: its highest one as the roof, on walls of the lowest one that is well above the floor. */
	private static final class Building {
		private long columns;
		private int bottom = Integer.MAX_VALUE;
		private int top = Integer.MIN_VALUE;
		private int wallY = Integer.MIN_VALUE;
		private BlockState roof;
		private BlockState wall;

		void add(final int y, final long column, final BlockState state) {
			this.columns |= column;
			if (y + 1 > this.top) {
				this.top = y + 1;
				this.roof = state;
			}
			this.bottom = Math.min(this.bottom, y);
			if (isVisible(state) && !isTrunk(state) && Math.abs(y - this.bottom - 2) < Math.abs(this.wallY - this.bottom - 2)) {
				this.wallY = y;
				this.wall = state;
			}
		}

		Run[] runs() {
			int roofBottom = this.top - 2;
			return this.wall == null || roofBottom <= this.bottom
				? new Run[]{new Run(this.bottom, this.top, this.roof)}
				: new Run[]{new Run(this.bottom, roofBottom, this.wall), new Run(roofBottom, this.top, this.roof)};
		}
	}

	/** Far too thin to fill a coarse cell. */
	private static boolean isTrunk(final BlockState state) {
		return state.is(BlockTags.LOGS) || state.is(Blocks.MUSHROOM_STEM);
	}

	/** Snow and ice only matter to what grows next to them; the mesher has its own. */
	private static boolean isFrost(final BlockState state) {
		return state.is(Blocks.SNOW) || state.is(Blocks.ICE);
	}

	/**
	 * Chunk by chunk, each in the order of ChunkGenerator.applyBiomeDecoration, because everything placed can block what comes later.
	 * From time to time, {@code harvest} hears west of which block column nothing will change any more.
	 */
	private void plant(final TreeLevel level, final Set<Holder<Biome>> biomes, final List<StructureStart> starts, final Set<Kind> kinds, final @Nullable Runnable pause, final IntConsumer harvest) {
		boolean freezes = biomes.stream().anyMatch(biome -> level.mayFreeze(biome.value()));
		List<Planting> local = this.plantings.stream().filter(planting -> kinds.contains(planting.kind) && this.contents.has(planting.kind) && (planting.kind != Kind.FROST || freezes) && (pause != null || !planting.searches()) && biomes.stream().anyMatch(biome -> this.grows(biome, planting))).toList();
		if (local.isEmpty() && starts.isEmpty()) {
			return;
		}
		FeaturePlacer placer = new FeaturePlacer(level, this.generator);
		WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
		int finished = Integer.MIN_VALUE;
		for (ChunkPos chunk : level.chunks()) {
			if (pause != null) {
				pause.run();
			}
			if (DecorationOrder.finished(chunk) > finished) {
				finished = DecorationOrder.finished(chunk);
				harvest.accept(finished);
			}
			BlockPos origin = new BlockPos(chunk.getMinBlockX(), this.dimension.minY(), chunk.getMinBlockZ());
			long decorationSeed = random.setDecorationSeed(this.seed, origin.getX(), origin.getZ());
			level.center = chunk;
			level.random = this.regionRandom.at(chunk.getWorldPosition());
			boolean built = starts.isEmpty();
			for (Planting planting : local) {
				if (!built && planting.step >= GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal()) {
					this.structures.build(level, starts, chunk);
					built = true;
				}
				random.setFeatureSeed(decorationSeed, planting.index, planting.step);
				level.landmark = planting.kind == Kind.LANDMARK;
				level.groundwork = planting.kind == Kind.GROUNDWORK;
				// Keeps the crystals on the pillars of the End out of the real world.
				LodStructures.BUILDING.set(level.landmark);
				try {
					placer.placeWithBiomeCheck(planting.feature, random, origin);
				} catch (RuntimeException e) {
					// A modded tree may ask for more than TreeLevel has; the rest of the forest should still grow.
					placer = new FeaturePlacer(level, this.generator);
					if (this.reported.add(planting.feature)) {
						LOGGER.warn("LODs may miss some trees of {}", planting.feature.feature().getRegisteredName(), e);
					}
				} finally {
					level.landmark = level.groundwork = false;
					LodStructures.BUILDING.set(false);
				}
			}
			if (!built) {
				this.structures.build(level, starts, chunk);
			}
		}
		harvest.accept(Integer.MAX_VALUE);
	}

	private boolean grows(final Holder<Biome> biome, final Planting planting) {
		List<HolderSet<PlacedFeature>> features = this.generator.getBiomeGenerationSettings(biome).features();
		return planting.step < features.size() && features.get(planting.step).stream().anyMatch(feature -> feature.value() == planting.feature);
	}

	/** Measured once per biome and ground block by growing a small flat forest. */
	Canopy canopy(final Holder<Biome> biome, final BlockState surface) {
		return this.canopies.computeIfAbsent(new CanopyKey(biome, surface), this::measure);
	}

	private Canopy measure(final CanopyKey key) {
		int chunks = 6;
		int size = chunks * 16;
		int ground = 100;
		int[] heights = new int[size * size];
		BlockState[] surface = new BlockState[size * size];
		int[] dry = new int[size * size];
		Arrays.fill(dry, LodSampler.NO_GROUND);
		Arrays.fill(heights, ground);
		Arrays.fill(surface, key.surface);
		TreeLevel level = this.level(heights, dry, surface, size, 0, 0, 1, Integer.MIN_VALUE, key.surface, (x, y, z) -> key.biome, null, true);
		this.plant(level, Set.of(key.biome), List.of(), EnumSet.of(Kind.TREE, Kind.ISLAND), null, finished -> {
		});

		int[] tops = new int[size * size];
		BlockState[] states = new BlockState[size * size];
		int[] bottoms = new int[size * size];
		Arrays.fill(bottoms, Integer.MAX_VALUE);
		level.blocks.long2ObjectEntrySet().fastForEach(entry -> {
			int x = BlockPos.getX(entry.getLongKey());
			int z = BlockPos.getZ(entry.getLongKey());
			int height = BlockPos.getY(entry.getLongKey()) - ground;
			if (x >= 0 && z >= 0 && x < size && z < size && isVisible(entry.getValue())) {
				if (height > tops[x * size + z]) {
					tops[x * size + z] = height;
					states[x * size + z] = entry.getValue();
				}
				if (!isTrunk(entry.getValue())) {
					bottoms[x * size + z] = Math.min(bottoms[x * size + z], height - 1);
				}
			}
		});
		int covered = 0;
		long total = 0L;
		Map<BlockState, Integer> counts = new HashMap<>();
		for (int i = 0; i < tops.length; i++) {
			if (tops[i] > 0) {
				covered++;
				total += tops[i];
				counts.merge(states[i].getBlock().defaultBlockState(), 1, Integer::sum);
			}
		}
		if (covered == 0) {
			return NO_CANOPY;
		}
		// shortcut: past CROWN_STEP mixed forests take their most common leaves, upgrade if they look too uniform.
		BlockState leaves = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
		return new Canopy(covered / (float)tops.length, Math.round(total / (float)covered), leaves, crowns(tops, bottoms, states, size));
	}

	/** The measured forest cut into cells. Thin ones are left out so that the rest covers about as much land as the trees did. */
	private static @Nullable Run[] crowns(final int[] tops, final int[] bottoms, final BlockState[] states, final int size) {
		int side = size / CROWN_STEP;
		Run[] result = new Run[side * side];
		float open = 0.0F;
		for (int cell = 0; cell < result.length; cell++) {
			int count = 0;
			int bottom = Integer.MAX_VALUE;
			int top = 0;
			BlockState leaves = null;
			for (int i = 0; i < CROWN_STEP * CROWN_STEP; i++) {
				int column = (cell / side * CROWN_STEP + i / CROWN_STEP) * size + cell % side * CROWN_STEP + i % CROWN_STEP;
				if (tops[column] > 0 && !isTrunk(states[column])) {
					count++;
					bottom = Math.min(bottom, bottoms[column]);
					if (tops[column] > top) {
						top = tops[column];
						leaves = states[column];
					}
				}
			}
			open += count / (float)(CROWN_STEP * CROWN_STEP);
			if (leaves != null && open >= 0.5F) {
				open -= 1.0F;
				result[cell] = new Run(bottom & ~1, top + 1 & ~1, leaves);
			}
		}
		return result;
	}

	TreeLevel level(
		final int[] ground, final int[] water, final BlockState[] surface, final int size, final int minX, final int minZ, final int step, final int seaLevel, final BlockState fluid,
		final BiomeResolver biomes, final TreeLevel.@Nullable Underground underground, final boolean known
	) {
		return new TreeLevel(ground, water, surface, size, minX, minZ, step, seaLevel, fluid, biomes, underground, known, this.seed, this.source, this.dimension);
	}
}
