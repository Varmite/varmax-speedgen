package varmax.speedgen;

import net.minecraft.world.level.chunk.ChunkAccess;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Compares LOD trees with the ones the server really generated. Lives here to see the sampler's internals. */
public final class TreeCheck {
	public static int[] findForest(final ServerLevel level) {
		BlockPos found = level.findClosestBiome3d(biome -> biome.is(BiomeTags.IS_FOREST), new BlockPos(0, 80, 0), 6400, 32, 64).getFirst();
		level.getChunk(found);
		return new int[]{found.getX(), level.getHeight(Heightmap.Types.WORLD_SURFACE, found.getX(), found.getZ()), found.getZ()};
	}

	public static void compareForests(final ServerLevel level) {
		int real = 0;
		int same = 0;
		int trunks = 0;
		int coarse = 0;
		for (ResourceKey<Biome> biome : List.of(Biomes.FOREST, Biomes.BIRCH_FOREST, Biomes.TAIGA, Biomes.SAVANNA, Biomes.DARK_FOREST)) {
			for (int start = 0; start < 3; start++) {
				BlockPos found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(start * 3000, 80, start * 3000), 6400, 32, 64).getFirst();
				int[] result = compare(level, biome.identifier().getPath(), found.getX() >> 6 << 6, found.getZ() >> 6 << 6);
				real += result[0];
				same += result[1];
				trunks += result[2];
				coarse += result[3];
			}
		}
		comparePlants(level);
		System.out.printf("[speedgen] %d of %d real logs are in the same place in LODs, and %d of %d trunks in coarse ones%n", same, real, coarse, trunks);
		// The same order on both sides leaves only differences in the land itself.
		if (same < real * 0.95 || coarse < trunks * 0.95) {
			throw new AssertionError("LOD trees do not match the generated ones");
		}
	}

	/** Seagrass, kelp and corals: how many of the real ones LODs have at the same block. */
	private static void comparePlants(final ServerLevel level) {
		int real = 0;
		int same = 0;
		for (ResourceKey<Biome> biome : List.of(Biomes.OCEAN, Biomes.COLD_OCEAN, Biomes.WARM_OCEAN, Biomes.RIVER)) {
			BlockPos found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(0, 60, 0), 6400, 32, 64).getFirst();
			int originX = found.getX() >> 6 << 6;
			int originZ = found.getZ() >> 6 << 6;
			LodSampler.Tile tile = sampler(level).sample(originX, originZ, 1);
			int before = real;
			int sameBefore = same;
			for (int x = originX; x < originX + 64; x++) {
				for (int z = originZ; z < originZ + 64; z++) {
					level.getChunk(x >> 4, z >> 4);
					for (int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z); y < level.getSeaLevel(); y++) {
						BlockState state = level.getBlockState(new BlockPos(x, y, z));
						if (!state.getFluidState().isEmpty() && !state.is(Blocks.WATER)) {
							real++;
							BlockState lod = tile.growth().models().get(BlockPos.asLong(x, y, z));
							same += lod != null && lod.is(state.getBlock()) ? 1 : 0;
						}
					}
				}
			}
			System.out.printf("[speedgen] %s: %d real plant blocks, %d in LODs, %d the same%n", biome.identifier().getPath(), real - before, tile.growth().models().size(), same - sameBefore);
		}
		if (same < real * 0.6) {
			throw new AssertionError("LOD water plants do not match the generated ones");
		}
	}

	public static int[] findVillage(final ServerLevel level) {
		BlockPos found = level.findNearestMapStructure(StructureTags.VILLAGE, BlockPos.ZERO, 100, false);
		level.getChunk(found);
		return new int[]{found.getX(), level.getHeight(Heightmap.Types.WORLD_SURFACE, found.getX(), found.getZ()), found.getZ()};
	}

	/** Buildings of villages, and grass and flowers in meadows: how many of the real blocks LODs have in the same place. */
	public static void compareDetails(final ServerLevel level) {
		int[] village = findVillage(level);
		boolean fits = true;
		for (int i = 0; i < 4; i++) {
			fits &= compareBlocks(level, "village", (village[0] >> 6) - (i & 1) << 6, (village[2] >> 6) - (i >> 1) << 6, state -> state.is(BlockTags.PLANKS) || state.is(BlockTags.STAIRS)
				|| state.is(BlockTags.SLABS) || state.is(BlockTags.FENCES) || state.is(BlockTags.DOORS) || state.is(BlockTags.WALLS) || state.is(Blocks.COBBLESTONE) || state.is(Blocks.GLASS_PANE)
				|| state.is(Blocks.WALL_TORCH) || state.is(Blocks.TORCH), 0.7);
		}
		for (ResourceKey<Biome> biome : List.of(Biomes.PLAINS, Biomes.FLOWER_FOREST, Biomes.SAVANNA, Biomes.DESERT)) {
			BlockPos found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(0, 80, 0), 6400, 32, 64).getFirst();
			fits &= compareBlocks(level, biome.identifier().getPath(), found.getX() >> 6 << 6, found.getZ() >> 6 << 6, state -> !state.isAir() && state.getFluidState().isEmpty()
				&& state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() && !state.is(Blocks.SNOW), 0.5);
		}
		if (!fits) {
			throw new AssertionError("LOD structures or plants do not match the generated ones");
		}
	}

	/** Boulders, ice spikes, icebergs, desert wells and the pillars of the End against the real ones. Returns the middle of one of each in the overworld. */
	public static List<BlockPos> compareLandmarks(final ServerLevel level, final ServerLevel end) {
		boolean fits = compareBlocks(end, "end pillars", 0, 0, state -> state.is(Blocks.OBSIDIAN), 0.95) & compareBlocks(end, "end pillars", -64, -64, state -> state.is(Blocks.OBSIDIAN), 0.95);
		List<BlockPos> places = new ArrayList<>();
		for (ResourceKey<Biome> biome : List.of(Biomes.OLD_GROWTH_PINE_TAIGA, Biomes.ICE_SPIKES, Biomes.DEEP_FROZEN_OCEAN)) {
			BlockPos found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(0, 80, 0), 12800, 32, 64).getFirst();
			// Whole tiles of it, as there is little to see at its edge.
			List<BlockPos> tiles = BlockPos.betweenClosedStream(-10, 0, -10, 10, 0, 10).map(at -> new BlockPos((found.getX() >> 6) + at.getX() << 6, 0, (found.getZ() >> 6) + at.getZ() << 6))
				.filter(at -> IntStream.range(0, 9).allMatch(i -> level.getUncachedBiome(at.getX() + i / 3 * 31, 80, at.getZ() + i % 3 * 31).is(biome)))
				.sorted(Comparator.comparingDouble(found::distSqr)).limit(4).toList();
			places.add(tiles.getFirst().offset(32, 80, 32));
			for (BlockPos tile : tiles) {
				fits &= compareBlocks(level, biome.identifier().getPath(), tile.getX(), tile.getZ(),
					state -> state.is(Blocks.MOSSY_COBBLESTONE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE), 0.5);
			}
		}
		BlockPos well = findWell(level);
		places.add(well);
		fits &= compareBlocks(level, "desert well", well.getX() >> 6 << 6, well.getZ() >> 6 << 6, state -> state.is(Blocks.SANDSTONE) || state.is(Blocks.SANDSTONE_SLAB), 0.8);
		if (!fits) {
			throw new AssertionError("LOD landmarks do not match the generated ones");
		}
		return places;
	}

	/** Columns with lava on top, in the same place and at the same height: where LODs have some, and in as many places where they have none. */
	public static BlockPos comparePools(final ServerLevel level) {
		LodSampler sampler = sampler(level);
		List<BlockPos> origins = new ArrayList<>();
		for (ResourceKey<Biome> biome : List.of(Biomes.PLAINS, Biomes.DESERT, Biomes.SAVANNA, Biomes.FOREST)) {
			BlockPos found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(0, 80, 0), 6400, 32, 64).getFirst();
			for (int i = 0; i < 49; i++) {
				origins.add(new BlockPos((found.getX() >> 6) - 3 + i / 7 << 6, 0, (found.getZ() >> 6) - 3 + i % 7 << 6));
			}
		}
		List<LodSampler.Tile> tiles = origins.parallelStream().map(origin -> sampler.sample(origin.getX(), origin.getZ(), 1)).toList();
		int[] checked = new int[2];
		int real = 0;
		int same = 0;
		int lods = 0;
		TreeMap<Integer, BlockPos> places = new TreeMap<>();
		TreeMap<String, Integer> instead = new TreeMap<>();
		for (int i = 0; i < tiles.size(); i++) {
			LodSampler.Tile tile = tiles.get(i);
			if (checked[Arrays.stream(tile.surface()).anyMatch(state -> state != null && state.is(Blocks.LAVA)) ? 0 : 1]++ >= 12) {
				continue;
			}
			int before = same;
			BlockPos place = null;
			for (int x = 0; x < 64; x++) {
				for (int z = 0; z < 64; z++) {
					int blockX = origins.get(i).getX() + x;
					int blockZ = origins.get(i).getZ() + z;
					level.getChunk(blockX >> 4, blockZ >> 4);
					int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ) - 1;
					BlockState state = level.getBlockState(new BlockPos(blockX, y, blockZ));
					int index = tile.index(x, z);
					boolean lod = tile.surface()[index] != null && tile.surface()[index].is(Blocks.LAVA);
					boolean lava = state.is(Blocks.LAVA);
					real += lava ? 1 : 0;
					lods += lod ? 1 : 0;
					if (lava && lod && tile.ground()[index] == y) {
						same++;
						place = new BlockPos(blockX, y, blockZ);
					} else if (lava || lod) {
						instead.merge("%s, LOD %s, %d,%d".formatted(state.getBlock().getDescriptionId().substring(16), tile.surface()[index], blockX >> 4, blockZ >> 4), 1, Integer::sum);
					}
				}
			}
			if (place != null) {
				places.put(same - before, place);
			}
		}
		System.out.printf("[speedgen] lava pools: %d real columns, %d in LODs, %d the same; %s%n", real, lods, same, most(instead, 12));
		if (places.isEmpty() || same < real * 0.6 || same < lods * 0.6) {
			throw new AssertionError("LOD lava pools do not match the generated ones");
		}
		return places.lastEntry().getValue();
	}

	/** They are rare, so LODs look for one. */
	private static BlockPos findWell(final ServerLevel level) {
		LodSampler sampler = sampler(level);
		BlockPos desert = level.findClosestBiome3d(holder -> holder.is(Biomes.DESERT), new BlockPos(0, 80, 0), 12800, 32, 64).getFirst();
		int size = 24;
		return IntStream.range(0, size * size).parallel().mapToObj(i -> sampler.sample((desert.getX() >> 7) - size / 2 + i / size << 7, (desert.getZ() >> 7) - size / 2 + i % size << 7, 2))
			.flatMap(tile -> tile.growth().models().long2ObjectEntrySet().stream())
			// Four slabs around the one full block in the middle of its roof.
			.filter(entry -> entry.getValue().is(Blocks.SANDSTONE_SLAB)).map(entry -> BlockPos.of(entry.getLongKey()))
			.min(Comparator.comparingDouble(pos -> pos.distSqr(desert))).orElseThrow(() -> new AssertionError("No desert well in LODs"));
	}

	/** Everything built out of anything but plain ground and plants, for one structure of each kind; returns where they are. */
	public static List<int[]> compareStructures(final ServerLevel level) {
		List<ResourceKey<Structure>> structures = level.dimension() == Level.END ? List.of(BuiltinStructures.END_CITY) : List.of(
			BuiltinStructures.DESERT_PYRAMID, BuiltinStructures.JUNGLE_TEMPLE, BuiltinStructures.SWAMP_HUT, BuiltinStructures.PILLAGER_OUTPOST, BuiltinStructures.IGLOO,
			BuiltinStructures.WOODLAND_MANSION, BuiltinStructures.SHIPWRECK, BuiltinStructures.OCEAN_MONUMENT, BuiltinStructures.OCEAN_RUIN_COLD, BuiltinStructures.RUINED_PORTAL_STANDARD
		);
		List<int[]> places = new ArrayList<>();
		List<String> wrong = new ArrayList<>();
		for (ResourceKey<Structure> key : structures) {
			String name = key.identifier().getPath();
			var found = level.getChunkSource().getGenerator().findNearestMapStructure(
				level, HolderSet.direct(level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(key)), BlockPos.ZERO, 100, false
			);
			if (found == null) {
				System.out.printf("[speedgen] no %s near spawn%n", name);
				continue;
			}
			BlockPos pos = found.getFirst();
			boolean fits = compareBlocks(level, name, pos.getX() - 24, pos.getZ() - 24, state -> !state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
				&& !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS) && !state.is(BlockTags.DIRT) && !state.is(Blocks.GRASS_BLOCK) && !state.is(Blocks.AZALEA) && !state.is(BlockTags.BASE_STONE_OVERWORLD) && !state.is(BlockTags.SAND) && !state.is(BlockTags.ICE)
				&& !state.is(Blocks.SNOW) && !state.is(Blocks.SNOW_BLOCK) && !state.is(Blocks.GRAVEL) && !state.is(Blocks.CACTUS) && !state.is(Blocks.BAMBOO), 0.7);
			if (!fits) {
				wrong.add(name);
			}
			places.add(new int[]{pos.getX(), level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()), pos.getZ()});
		}
		System.out.printf("[speedgen] structures that differ: %s%n", wrong);
		if (!wrong.isEmpty()) {
			throw new AssertionError("LOD structures do not match the generated ones: " + wrong);
		}
		return places;
	}

	private static boolean compareBlocks(final ServerLevel level, final String name, final int originX, final int originZ, final Predicate<BlockState> wanted, final double share) {
		LodSampler.Tile tile = sampler(level).sample(originX, originZ, 1);
		int real = 0;
		int same = 0;
		int lod = (int)tile.growth().models().values().stream().filter(wanted).count();
		TreeMap<String, Integer> missing = new TreeMap<>();
		for (int x = 0; x < 64; x++) {
			for (int z = 0; z < 64; z++) {
				BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(originX + x, 0, originZ + z);
				level.getChunk(pos);
				LodTrees.Run[] runs = tile.growth().runs() == null ? null : tile.growth().runs()[(x + 1) * LodMesher.SIZE + z + 1];
				for (LodTrees.Run run : runs == null ? new LodTrees.Run[0] : runs) {
					lod += wanted.test(run.state()) ? run.top() - run.bottom() : 0;
				}
				for (int y = Math.max(level.getMinY(), tile.ground()[tile.index(x, z)] + 1); y <= level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()); y++) {
					BlockState state = level.getBlockState(pos.setY(y));
					if (!wanted.test(state)) {
						continue;
					}
					real++;
					BlockState built = tile.growth().models().get(pos.asLong());
					for (LodTrees.Run run : runs == null ? new LodTrees.Run[0] : runs) {
						built = run.bottom() <= y && y < run.top() ? run.state() : built;
					}
					if (built != null && built.is(state.getBlock())) {
						same++;
					} else {
						missing.merge(state.getBlock().getDescriptionId() + (built == null ? "" : " as " + built.getBlock().getDescriptionId()), 1, Integer::sum);
					}
				}
			}
		}
		System.out.printf("[speedgen] %s: %d real small or built blocks, %d in LODs, %d the same; missing %s%n", name, real, lod, same, missing);
		// A few ores and mushrooms next to a buried structure say nothing about it.
		return real - same < 10 || same >= real * share;
	}

	/** The topmost cube or water of every column, without trees and small blocks: how much of the bare land is as in real chunks. */
	public static void compareLand(final ServerLevel level) {
		int same = 0;
		int columns = 0;
		TreeMap<String, Integer> all = new TreeMap<>();
		for (ResourceKey<Biome> biome : List.of(
			Biomes.PLAINS, Biomes.FOREST, Biomes.TAIGA, Biomes.SWAMP, Biomes.RIVER, Biomes.BEACH, Biomes.DESERT, Biomes.ERODED_BADLANDS, Biomes.BADLANDS, Biomes.WINDSWEPT_HILLS, Biomes.JAGGED_PEAKS,
			Biomes.SNOWY_SLOPES, Biomes.STONY_PEAKS, Biomes.FROZEN_OCEAN, Biomes.OCEAN, Biomes.JUNGLE, Biomes.MUSHROOM_FIELDS, Biomes.ICE_SPIKES
		)) {
			var found = level.findClosestBiome3d(holder -> holder.is(biome), new BlockPos(0, 80, 0), 12800, 32, 64);
			if (found == null) {
				continue;
			}
			int originX = found.getFirst().getX() >> 6 << 6;
			int originZ = found.getFirst().getZ() >> 6 << 6;
			LodSampler.Tile tile = sampler(level).sample(originX, originZ, 1);
			TreeMap<String, Integer> wrong = new TreeMap<>();
			int heights = 0;
			int right = 0;
			for (int x = 0; x < 64; x++) {
				for (int z = 0; z < 64; z++) {
					int index = tile.index(x, z);
					BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(originX + x, 0, originZ + z);
					level.getChunk(pos);
					pos.setY(level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()) - 1);
					BlockState real = level.getBlockState(pos);
					while (pos.getY() > level.getMinY() && !real.is(Blocks.POWDER_SNOW) && !(real.getBlock() instanceof LiquidBlock) && (real.is(BlockTags.LEAVES) || real.is(BlockTags.LOGS) || !real.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))) {
						if (real.getFluidState().is(FluidTags.WATER)) {
							real = Blocks.WATER.defaultBlockState();
							break;
						}
						real = level.getBlockState(pos.move(0, -1, 0));
					}
					real = real.is(Blocks.ICE) ? Blocks.WATER.defaultBlockState() : real;
					int top = tile.ground()[index];
					BlockState lod = tile.surface()[index] == null ? Blocks.STONE.defaultBlockState() : tile.surface()[index];
					if (tile.water()[index] != LodSampler.NO_GROUND) {
						top = tile.water()[index] - 1;
						lod = Blocks.WATER.defaultBlockState();
					}
					LodTrees.Run[] runs = tile.growth().runs() == null ? null : tile.growth().runs()[(x + 1) * LodMesher.SIZE + z + 1];
					for (LodTrees.Run run : runs == null ? new LodTrees.Run[0] : runs) {
						if (run.top() - 1 > top && !run.state().is(BlockTags.LEAVES) && !run.state().is(BlockTags.LOGS)) {
							top = run.top() - 1;
							lod = run.state();
						}
					}
					heights += top == pos.getY() ? 1 : 0;
					if (top == pos.getY() && lod.is(real.getBlock())) {
						right++;
					} else {
						String kind = real.getBlock().getDescriptionId().substring(16) + (lod.is(real.getBlock()) ? "" : "<-" + lod.getBlock().getDescriptionId().substring(16)) + (top == pos.getY() ? "" : top > pos.getY() ? " lower" : " higher");
						wrong.merge(kind, 1, Integer::sum);
						all.merge(kind, 1, Integer::sum);
					}
				}
			}
			same += right;
			columns += 4096;
			System.out.printf("[speedgen] land %s: %.1f%% same height, %.1f%% same block too; %s%n", biome.identifier().getPath(), heights / 40.96, right / 40.96, most(wrong, 8));
		}
		System.out.printf("[speedgen] land overall: %.1f%% the same; real<-LOD %s%n", same * 100.0 / columns, most(all, 25));
		if (same < columns * 0.95) {
			throw new AssertionError("LOD land does not match the generated one");
		}
	}

	private static String most(final TreeMap<String, Integer> counts, final int limit) {
		return counts.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(limit).map(entry -> entry.getKey() + "=" + entry.getValue()).toList().toString();
	}

	/** The middle of the tile with the most dry land below the sea, such as a ravine. */
	public static int[] findDryHole(final ServerLevel level) {
		LodSampler sampler = sampler(level);
		return IntStream.range(0, 400).parallel().mapToObj(i -> {
			int originX = (i % 20 - 10) * 256;
			int originZ = (i / 20 - 10) * 256;
			LodSampler.Tile tile = sampler.sample(originX, originZ, 4);
			int count = 0;
			long sumX = 0;
			long sumZ = 0;
			for (int x = 0; x < 64; x++) {
				for (int z = 0; z < 64; z++) {
					int index = tile.index(x, z);
					if (tile.water()[index] == LodSampler.NO_GROUND && tile.ground()[index] < level.getSeaLevel() - 6) {
						count++;
						sumX += x;
						sumZ += z;
					}
				}
			}
			return new int[]{originX + (int)(sumX * 4 / Math.max(1, count)), level.getSeaLevel(), originZ + (int)(sumZ * 4 / Math.max(1, count)), count};
		}).max(Comparator.comparingInt(found -> found[3])).orElseThrow();
	}

	/** Tiles worked out from a server's answer must be the ones its own level gives, down to every tree and house. */
	public static void compareRemote(final ServerLevel level, final Minecraft minecraft) {
		LodSampler real = sampler(level);
		LodSampler remote = LodRemote.open(minecraft, minecraft.level, LodTrees.Contents.ALL);
		// Holds up the game meanwhile, which a server only waits 30 seconds for.
		int blocks = IntStream.range(0, 48).parallel().map(i -> {
			int step = 1 << i % 4;
			int originX = (i * 7 % 13 - 6) * 512;
			int originZ = (i * 5 % 11 - 5) * 512;
			// Exact ones are too slow for all of them.
			LodSampler.Detail detail = i < 12 ? LodSampler.Detail.EXACT : LodSampler.Detail.QUICK;
			Runnable nothing = () -> {
			};
			LodSampler.Tile a = real.sample(originX, originZ, step, detail, nothing);
			LodSampler.Tile b = remote.sample(originX, originZ, step, detail, nothing);
			boolean same = Arrays.equals(a.ground(), b.ground()) && Arrays.equals(a.water(), b.water()) && Arrays.equals(a.surface(), b.surface())
				&& Arrays.deepEquals(a.growth().runs(), b.growth().runs()) && a.growth().models().equals(b.growth().models());
			if (!same) {
				throw new AssertionError("Step " + step + " tile at " + originX + " " + originZ + " differs from the server's");
			}
			return a.growth().models().size();
		}).sum();
		System.out.printf("[speedgen] 48 tiles of %s are the same as on the server, with %d small blocks%n", level.dimension().identifier(), blocks);
	}

	/** Where to stand and how to turn for the clearest view of a place: x, y, z, yaw. */
	private static int[] viewpoint(final ServerLevel level, final int[] place) {
		int[] best = null;
		int lowest = Integer.MAX_VALUE;
		for (int yaw = 0; yaw < 360; yaw += 30) {
			int highest = 0;
			double toX = -Math.sin(Math.toRadians(yaw));
			double toZ = Math.cos(Math.toRadians(yaw));
			for (int distance = 30; distance <= 110; distance += 10) {
				highest = Math.max(highest, level.getChunkSource().getGenerator().getFirstFreeHeight(
					place[0] - (int)(toX * distance), place[2] - (int)(toZ * distance), Heightmap.Types.WORLD_SURFACE_WG, level, level.getChunkSource().randomState()
				));
			}
			if (highest < lowest) {
				lowest = highest;
				best = new int[]{place[0] - (int)(toX * 100), Math.max(highest + 12, place[1] + 5), place[2] - (int)(toZ * 100), yaw};
			}
		}
		return best;
	}

	/** The places with the most overhanging rock, and how much of what LODs say about air under rock is true. */
	public static List<int[]> findOverhangs(final ServerLevel level) {
		LodSampler sampler = sampler(level);
		List<int[]> places = new ArrayList<>();
		for (int i = 0; i < 144; i++) {
			int originX = (i % 12 - 6) * 256;
			int originZ = (i / 12 - 6) * 256;
			LodSampler.Tile tile = sampler.sample(originX, originZ, 4, LodSampler.Detail.QUICK, () -> {
			});
			int count = 0;
			long sumX = 0;
			long sumY = 0;
			long sumZ = 0;
			for (Int2ObjectMap.Entry<LodSampler.Overhang> entry : tile.overhangs().int2ObjectEntrySet()) {
				int x = entry.getIntKey() / (LodSampler.CELLS + 2 * tile.border()) - tile.border();
				int z = entry.getIntKey() % (LodSampler.CELLS + 2 * tile.border()) - tile.border();
				if (x >= 0 && z >= 0 && x < LodSampler.CELLS && z < LodSampler.CELLS && tile.water()[entry.getIntKey()] == LodSampler.NO_GROUND) {
					count++;
					sumX += x;
					sumY += entry.getValue().rock()[0].bottom();
					sumZ += z;
				}
			}
			if (count > 0) {
				places.add(new int[]{originX + (int)(sumX * 4 / count), (int)(sumY / count), originZ + (int)(sumZ * 4 / count), count});
			}
		}
		places.sort(Comparator.comparingInt(place -> -place[3]));
		List<int[]> best = List.copyOf(places.subList(0, Math.min(4, places.size())));
		for (int[] place : best) {
			int originX = Math.floorDiv(place[0], 64) * 64;
			int originZ = Math.floorDiv(place[2], 64) * 64;
			LodSampler.Tile tile = sampler.sample(originX, originZ, 1);
			int right = 0;
			int total = 0;
			int columns = 0;
			int floors = 0;
			for (int x = 0; x < 64; x++) {
				for (int z = 0; z < 64; z++) {
					LodSampler.Overhang overhang = tile.overhangs().get(tile.index(x, z));
					if (overhang == null) {
						continue;
					}
					columns++;
					ChunkAccess chunk = level.getChunk(originX + x >> 4, originZ + z >> 4);
					BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
					floors += chunk.getBlockState(pos.set(originX + x, overhang.floor(), originZ + z)).isAir() ? 0 : 1;
					for (int y = overhang.floor() + 1; y <= tile.ground()[tile.index(x, z)]; y++) {
						int at = y;
						boolean rock = Arrays.stream(overhang.rock()).anyMatch(run -> run.bottom() <= at && run.top() > at);
						boolean solid = chunk.getBlockState(pos.set(originX + x, y, originZ + z)).isCollisionShapeFullBlock(level, pos);
						total++;
						right += rock == solid ? 1 : 0;
					}
				}
			}
			System.out.printf("[speedgen] overhangs at %d %d %d: %d columns, %d %% of their blocks and %d %% of their floors as in real chunks%n", place[0], place[1], place[2], columns, right * 100 / Math.max(1, total), floors * 100 / Math.max(1, columns));
		}
		return best.stream().map(place -> viewpoint(level, place)).toList();
	}

	private static LodSampler sampler(final ServerLevel level) {
		return new LodSampler(
			level.getChunkSource().randomState(), (NoiseBasedChunkGenerator)level.getChunkSource().getGenerator(), level.getSeed(), level.dimensionType(), LodSource.of(level), LodTrees.Contents.ALL
		);
	}

	private static int[] compare(final ServerLevel level, final String name, final int originX, final int originZ) {
		LodSampler.Tile tile = sampler(level).sample(originX, originZ, 1);
		Set<BlockPos> real = new HashSet<>();
		Set<BlockPos> grown = new HashSet<>();
		TreeMap<Integer, Integer> groundErrors = new TreeMap<>();
		int biomeErrors = 0;
		for (int x = 0; x < 64; x++) {
			for (int z = 0; z < 64; z++) {
				LodTrees.Run[] runs = tile.growth().runs() == null ? null : tile.growth().runs()[(x + 1) * LodMesher.SIZE + z + 1];
				for (LodTrees.Run run : runs == null ? new LodTrees.Run[0] : runs) {
					for (int y = run.bottom(); y < run.top() && run.state().is(BlockTags.LOGS); y++) {
						grown.add(new BlockPos(originX + x, y, originZ + z));
					}
				}
				BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(originX + x, 0, originZ + z);
				level.getChunk(pos);
				pos.setY(level.getHeight(Heightmap.Types.OCEAN_FLOOR, pos.getX(), pos.getZ()) - 1);
				for (BlockState state = level.getBlockState(pos); !state.is(BlockTags.DIRT) && !state.is(BlockTags.BASE_STONE_OVERWORLD) && !state.is(BlockTags.SAND) && pos.getY() > 30; state = level.getBlockState(pos)) {
					if (state.is(BlockTags.LOGS)) {
						real.add(pos.immutable());
					}
					pos.move(0, -1, 0);
				}
				groundErrors.merge(Math.clamp((pos.getY() - tile.ground()[tile.index(x, z)] + (level.getBlockState(pos.above()).is(Blocks.GRASS_BLOCK) ? 1 : 0)) / 2, -4, 4), 1, Integer::sum);
				biomeErrors += level.getBiome(pos) == tile.biomes()[tile.index(x, z)] ? 0 : 1;
			}
		}
		Set<BlockPos> both = new HashSet<>(real);
		both.retainAll(grown);
		Set<Long> realColumns = new HashSet<>();
		Set<Long> grownColumns = new HashSet<>();
		real.forEach(pos -> realColumns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ())));
		grown.forEach(pos -> grownColumns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ())));
		int columns = realColumns.size();
		int coarse = 0;
		for (int step = 2; step <= LodTrees.MAX_STEP; step *= 2) {
			int size = LodSampler.CELLS * step;
			int cornerX = Math.floorDiv(originX, size) * size;
			int cornerZ = Math.floorDiv(originZ, size) * size;
			LodTrees.Run[][] runs = sampler(level).sample(cornerX, cornerZ, step).growth().runs();
			for (long column : realColumns) {
				coarse += runs != null && runs[((BlockPos.getX(column) - cornerX) / step + 1) * LodMesher.SIZE + (BlockPos.getZ(column) - cornerZ) / step + 1] != null ? 1 : 0;
			}
		}
		realColumns.retainAll(grownColumns);
		System.out.printf("[speedgen] %s: %d real logs, %d LOD logs, %d same block; %d real trunk columns, %d LOD, %d same; ground error in 2-block steps %s; %d biome errors%n",
			name, real.size(), grown.size(), both.size(), columns, grownColumns.size(), realColumns.size(), groundErrors, biomeErrors);
		return new int[]{real.size(), both.size(), columns * 3, coarse};
	}

	/** Places in long caves around the origin, with the direction to look in. */
	public static List<int[]> findCaves(final ServerLevel level) {
		List<int[]> caves = new ArrayList<>();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = -96; x <= 96 && caves.size() < 6; x += 8) {
			for (int z = -96; z <= 96 && caves.size() < 6; z += 8) {
				search:
				for (int y = -48; y <= 24; y += 4) {
					for (int yaw = 0; yaw < 360; yaw += 90) {
						int stepX = yaw == 90 ? -1 : yaw == 270 ? 1 : 0;
						int stepZ = yaw == 0 ? 1 : yaw == 180 ? -1 : 0;
						int length = 0;
						while (length < 56 && level.getBlockState(pos.set(x + stepX * length, y + 1, z + stepZ * length)).isAir()) {
							length++;
						}
						int fromX = x;
						int fromZ = z;
						if (length == 56 && caves.stream().allMatch(cave -> Math.abs(cave[0] - fromX) + Math.abs(cave[2] - fromZ) > 24)) {
							caves.add(new int[]{x, y, z, yaw});
							break search;
						}
					}
				}
			}
		}
		System.out.println("[speedgen] long caves: " + caves.stream().map(java.util.Arrays::toString).toList());
		if (caves.isEmpty()) {
			throw new AssertionError("No long caves");
		}
		return caves;
	}

	/** Whether islands of the End have the same top, underside and holes as real ones; returns a city to look at. */
	public static BlockPos compareIslands(final ServerLevel level) {
		BlockPos city = level.getChunkSource().getGenerator().findNearestMapStructure(
			level, HolderSet.direct(level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.END_CITY)), new BlockPos(1200, 0, 0), 100, false
		).getFirst();
		for (int step : new int[]{1, 2, 4, 8}) {
			int real = 0;
			int lods = 0;
			int same = 0;
			for (int[] place : new int[][]{{1200, 0}, {city.getX() - 32, city.getZ() - 32}}) {
				LodSampler.Tile tile = sampler(level).sample(place[0] / 8 * 8, place[1] / 8 * 8, step);
				BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
				for (int cell = 0; cell < 4096; cell++) {
					int x = cell / 64;
					int z = cell % 64;
					pos.set(place[0] / 8 * 8 + x * step, 0, place[1] / 8 * 8 + z * step);
					if (x * step >= 128 || z * step >= 128) {
						continue;
					}
					level.getChunk(pos);
					LodSampler.Overhang island = tile.overhangs().get(tile.index(x, z));
					for (int y = 0; y < 128; y++) {
						int at = y;
						boolean rock = level.getBlockState(pos.setY(y)).is(Blocks.END_STONE);
						boolean lod = island != null && java.util.Arrays.stream(island.rock()).anyMatch(run -> run.bottom() <= at && at < run.top());
						real += rock ? 1 : 0;
						lods += lod ? 1 : 0;
						same += rock && lod ? 1 : 0;
					}
				}
			}
			System.out.printf("[speedgen] islands, step %d: %d real blocks, %d in LODs, %d the same%n", step, real, lods, same);
			if (same < 0.97 * Math.max(real, lods)) {
				throw new AssertionError("LOD islands do not match the generated ones");
			}
		}
		int real = 0;
		int same = 0;
		BlockPos small = level.findClosestBiome3d(holder -> holder.is(Biomes.SMALL_END_ISLANDS), new BlockPos(1200, 64, 0), 6400, 64, 64).getFirst();
		for (int i = 0; i < 9; i++) {
			int originX = (small.getX() >> 6) + i % 3 - 1 << 6;
			int originZ = (small.getZ() >> 6) + i / 3 - 1 << 6;
			LodSampler.Tile tile = sampler(level).sample(originX, originZ, 1);
			LodTrees.Run[][] runs = tile.growth().runs();
			for (int cell = 0; cell < 4096; cell++) {
				LodTrees.Run[] column = runs == null ? null : runs[(cell / 64 + 1) * LodMesher.SIZE + cell % 64 + 1];
				LodSampler.Overhang island = tile.overhangs().get(tile.index(cell / 64, cell % 64));
				for (int y = 0; y < 128; y++) {
					int at = y;
					if (level.getChunk(originX + cell / 64 >> 4, originZ + cell % 64 >> 4).getBlockState(new BlockPos(originX + cell / 64, y, originZ + cell % 64)).is(Blocks.END_STONE)) {
						real++;
						same += java.util.stream.Stream.of(column, island == null ? null : island.rock()).filter(java.util.Objects::nonNull).flatMap(java.util.Arrays::stream).anyMatch(run -> run.bottom() <= at && at < run.top()) ? 1 : 0;
					}
				}
			}
		}
		System.out.printf("[speedgen] small islands at %s: %d real blocks, %d the same%n", small, real, same);
		if (real == 0 || same < 0.95 * real) {
			throw new AssertionError("LODs miss small islands of the End");
		}
		return new BlockPos(city.getX(), level.getHeight(Heightmap.Types.WORLD_SURFACE, city.getX(), city.getZ()), city.getZ());
	}
}
