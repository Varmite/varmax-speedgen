package varmax.speedgen;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Lays out the generator's own surface structures where the seed puts them and builds them on LOD land. Shared by all workers. */
final class LodStructures {
	/** How many chunks a structure can reach from the one it starts in, as in ChunkGenerator.createReferences. */
	private static final int REACH = 8;
	/** How far structures bend the land around them, as in Beardifier. */
	private static final int BEARD_RADIUS = 12;
	private static final int MAX_IDLE_STARTS = 4096;
	private static final Logger LOGGER = LogUtils.getLogger();

	private final LodSource source;
	private final LevelHeightAccessor heights;
	private final DimensionType dimension;
	private final ChunkGenerator generator;
	private final LodSampler sampler;
	private final ChunkGeneratorStructureState state;
	private final List<StructureSet> sets;
	/** Position among the structures of the same decoration step, which is part of the seed. */
	private final Map<Structure, Integer> indices = new HashMap<>();
	/** Laying out a village again takes a while, so only emptied when it gets large. */
	private final Map<Place, Optional<StructureStart>> starts = new ConcurrentHashMap<>();
	private final Set<Structure> reported = ConcurrentHashMap.newKeySet();

	/** Whether this thread is building a structure for LODs, for mixins into code that only gets to see the real level. */
	static final ThreadLocal<Boolean> BUILDING = ThreadLocal.withInitial(() -> false);

	private record Place(int set, long chunk) {
	}

	LodStructures(final LodSource source, final DimensionType dimension, final LodSampler sampler) {
		this.sampler = sampler;
		this.source = source;
		this.dimension = dimension;
		this.heights = LevelHeightAccessor.create(dimension.minY(), dimension.height());
		this.generator = source.generator();
		this.state = source.structureState();
		this.sets = !source.structureManager().shouldGenerateStructures() ? List.of() : this.state.possibleStructureSets().stream()
			.map(Holder::value)
			.filter(set -> set.structures().stream().anyMatch(entry -> isOnSurface(entry.structure().value())))
			.toList();
		Map<GenerationStep.Decoration, Integer> counts = new HashMap<>();
		// Same order as ChunkGenerator.applyBiomeDecoration.
		source.registries().lookupOrThrow(Registries.STRUCTURE).stream().forEach(structure -> this.indices.put(structure, counts.merge(structure.step(), 1, Integer::sum) - 1));
	}

	void rest() {
		if (this.starts.size() > MAX_IDLE_STARTS) {
			this.starts.clear();
		}
	}

	private static boolean isOnSurface(final Structure structure) {
		return structure.step() == GenerationStep.Decoration.SURFACE_STRUCTURES;
	}

	/** Every surface structure that touches these blocks or the land around them. */
	List<StructureStart> near(final int minX, final int minZ, final int maxX, final int maxZ) {
		List<StructureStart> result = new ArrayList<>();
		int minChunkX = (minX >> 4) - REACH;
		int minChunkZ = (minZ >> 4) - REACH;
		int maxChunkX = (maxX >> 4) + REACH;
		int maxChunkZ = (maxZ >> 4) + REACH;
		for (int set = 0; set < this.sets.size(); set++) {
			StructurePlacement placement = this.sets.get(set).placement();
			// Most sets have one candidate per grid square; checking just those saves going through every chunk.
			int spacing = placement instanceof RandomSpreadStructurePlacement spread ? spread.spacing() : 1;
			for (int x = Math.floorDiv(minChunkX, spacing); x <= Math.floorDiv(maxChunkX, spacing); x++) {
				for (int z = Math.floorDiv(minChunkZ, spacing); z <= Math.floorDiv(maxChunkZ, spacing); z++) {
					ChunkPos chunk = placement instanceof RandomSpreadStructurePlacement spread
						? spread.getPotentialStructureChunk(this.state.getLevelSeed(), x * spacing, z * spacing)
						: new ChunkPos(x, z);
					if (chunk.x() < minChunkX || chunk.z() < minChunkZ || chunk.x() > maxChunkX || chunk.z() > maxChunkZ || !placement.isStructureChunk(this.state, chunk.x(), chunk.z())) {
						continue;
					}
					Optional<StructureStart> start = this.starts.computeIfAbsent(new Place(set, chunk.pack()), this::start);
					if (start.isPresent() && start.get().getBoundingBox().intersects(minX, minZ, maxX, maxZ)) {
						result.add(start.get());
					}
				}
			}
		}
		return result;
	}

	private Optional<StructureStart> start(final Place place) {
		try {
			StructureStart start = this.sets.get(place.set).tryGenerateStartInChunk(
				this.generator, this.source.registries(), this.state, ChunkPos.unpack(place.chunk), this.heights, this.source.templates(), this.source.dimension(),
				this.state.randomState().createClimateSampler(SamplerContext.builder().enableCaches().build())
			);
			if (start == null || !isOnSurface(start.getStructure())) {
				return Optional.empty();
			}
			this.settle(start);
			return Optional.of(start);
		} catch (RuntimeException e) {
			LOGGER.warn("LODs miss a structure at chunk {}", ChunkPos.unpack(place.chunk), e);
			return Optional.empty();
		}
	}

	/**
	 * Some pieces choose their height when first placed and keep it, so that must not depend on which tile comes first or how coarse it is.
	 */
	private void settle(final StructureStart start) {
		for (StructurePiece piece : start.getPieces()) {
			if (piece instanceof ScatteredFeaturePiece || piece instanceof ShipwreckPieces.ShipwreckPiece) {
				BoundingBox box = piece.getBoundingBox();
				// Rotated shipwrecks look at the land beside them.
				int minX = box.minX() - 32;
				int minZ = box.minZ() - 32;
				int size = Math.max(box.getXSpan(), box.getZSpan()) + 64;
				LodSampler.Land ground = this.sampler.land(minX, minZ, size);
				TreeLevel land = new TreeLevel(
					ground.ground(), ground.water(), new BlockState[size * size], size, minX, minZ, 1, this.generator.getSeaLevel(), Blocks.WATER.defaultBlockState(),
					this.source.biomes(), this.state.getLevelSeed(), this.source, this.dimension
				);
				BoundingBox column = new BoundingBox(box.minX(), this.heights.getMinY(), box.minZ(), box.maxX(), this.heights.getMaxY(), box.maxZ());
				place(land, () -> piece.postProcess(
					land, this.source.structureManager(), this.generator, this.random(start.getStructure(), start.getChunkPos()), column, start.getChunkPos(), box.getCenter()
				));
			}
		}
	}

	private static void place(final TreeLevel land, final Runnable pieces) {
		land.building = true;
		BUILDING.set(true);
		try {
			pieces.run();
		} finally {
			land.building = false;
			BUILDING.set(false);
		}
	}

	/** Seeded as in ChunkGenerator.applyBiomeDecoration. */
	private WorldgenRandom random(final Structure structure, final ChunkPos chunk) {
		WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
		random.setFeatureSeed(random.setDecorationSeed(this.state.getLevelSeed(), chunk.getMinBlockX(), chunk.getMinBlockZ()), this.indices.get(structure), structure.step().ordinal());
		return random;
	}

	/** What the structures do to the land, like Beardifier.forStructuresInChunk but for any area; null if nothing. */
	static @Nullable Beard beard(final List<StructureStart> starts) {
		List<Beardifier.Rigid> rigids = new ArrayList<>();
		List<JigsawJunction> junctions = new ArrayList<>();
		BoundingBox box = null;
		for (StructureStart start : starts) {
			TerrainAdjustment adjustment = start.getStructure().terrainAdaptation();
			if (adjustment == TerrainAdjustment.NONE) {
				continue;
			}
			for (StructurePiece piece : start.getPieces()) {
				PoolElementStructurePiece pool = piece instanceof PoolElementStructurePiece found ? found : null;
				if (pool == null || pool.getElement().getProjection() == StructureTemplatePool.Projection.RIGID) {
					rigids.add(new Beardifier.Rigid(piece.getBoundingBox(), adjustment, pool == null ? 0 : pool.getGroundLevelDelta()));
				}
				if (pool != null) {
					junctions.addAll(pool.getJunctions());
				}
				box = box == null ? piece.getBoundingBox() : BoundingBox.encapsulating(box, piece.getBoundingBox());
			}
		}
		if (box == null) {
			return null;
		}
		BoundingBox affected = box.inflatedBy(BEARD_RADIUS);
		return new Beard(new Beardifier(List.copyOf(rigids), List.copyOf(junctions), affected), affected);
	}

	record Beard(Beardifier density, BoundingBox box) {
	}

	/** Builds the parts of the structures that lie in one chunk. */
	void build(final TreeLevel land, final List<StructureStart> starts, final int chunkX, final int chunkZ) {
		ChunkPos chunk = new ChunkPos(chunkX, chunkZ);
		BoundingBox area = new BoundingBox(chunk.getMinBlockX(), this.heights.getMinY() + 1, chunk.getMinBlockZ(), chunk.getMaxBlockX(), this.heights.getMaxY(), chunk.getMaxBlockZ());
		for (StructureStart start : starts) {
			if (!start.getBoundingBox().intersects(area)) {
				continue;
			}
			Structure structure = start.getStructure();
			try {
				// Some pieces move to their height each time they are placed.
				synchronized (start) {
					place(land, () -> start.placeInChunk(land, this.source.structureManager(), this.generator, this.random(structure, chunk), area, chunk));
				}
			} catch (RuntimeException e) {
				if (this.reported.add(structure)) {
					LOGGER.warn("LODs may miss parts of {}", this.source.registries().lookupOrThrow(Registries.STRUCTURE).getKey(structure), e);
				}
			}
		}
	}
}
