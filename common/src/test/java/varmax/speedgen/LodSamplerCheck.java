package varmax.speedgen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import varmax.speedgen.iris.LodShaderPatchCheck;

/** Compares LOD heights against vanilla's own columns and times tile generation. Fails if they drift apart. */
public final class LodSamplerCheck {
	public static void main(final String[] args) {
		LodHorizonCheck.main(args);
		LodShaderPatchCheck.main(args);
		checkOrder();
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		HolderLookup.Provider registries = VanillaRegistries.createWorldLookup();
		var dimensions = registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL).value().createWorldDimensions().dimensions();
		boolean ok = check(registries, (NoiseBasedChunkGenerator)dimensions.get(LevelStem.OVERWORLD).generator(), "overworld", LevelHeightAccessor.create(-64, 384), dimensions.get(LevelStem.OVERWORLD).type().value());
		ok &= check(registries, (NoiseBasedChunkGenerator)dimensions.get(LevelStem.END).generator(), "end", LevelHeightAccessor.create(0, 256), dimensions.get(LevelStem.END).type().value());
		buildOthers(registries, (NoiseBasedChunkGenerator)dimensions.get(LevelStem.OVERWORLD).generator(), dimensions.get(LevelStem.OVERWORLD).type().value());
		if (!ok) {
			throw new AssertionError("LOD heights do not match vanilla");
		}
	}

	/** LODs and real chunks are only alike if every chunk comes after its neighbours of lower rank in both. */
	private static void checkOrder() {
		List<ChunkPos> sweep = DecorationOrder.sweep(-5, -5, 6, 6);
		for (ChunkPos chunk : sweep) {
			List<ChunkPos> needed = DecorationOrder.needs(chunk, false).decorated().stream().map(away -> new ChunkPos(chunk.x() + away.x(), chunk.z() + away.z())).toList();
			for (ChunkPos other : needed) {
				boolean late = sweep.contains(other) && sweep.indexOf(other) > sweep.indexOf(chunk);
				if (late || other.getChessboardDistance(chunk) > DecorationOrder.REACH) {
					throw new AssertionError("Chunk " + other + " has to be decorated before " + chunk);
				}
			}
			if (!needed.getLast().equals(chunk)) {
				throw new AssertionError("Chunk " + chunk + " is not decorated last");
			}
		}
	}

	/** Land of other worlds must not throw. In the first one a tile at the start had deep water beside a cliff, which once did. */
	private static void buildOthers(final HolderLookup.Provider registries, final NoiseBasedChunkGenerator generator, final DimensionType dimension) {
		long start = System.nanoTime();
		for (long seed : new long[]{3779691519590079876L, 1L, 2L, 3L}) {
			RandomState randomState = RandomState.createForGenerator(registries.lookupOrThrow(Registries.NOISE), seed, generator, LevelHeightAccessor.create(-64, 384));
			LodSampler sampler = new LodSampler(randomState, generator, seed, dimension, null, new LodTrees.Contents(false, false, false, false));
			IntStream.range(0, 256).parallel().forEach(i -> {
				int step = 1 << i / 64;
				sampler.sample((i % 8 - 4) * 64 * step, (i / 8 % 8 - 4) * 64 * step, step);
			});
		}
		System.out.printf("1024 tiles of other worlds: %.0f ms%n", (System.nanoTime() - start) / 1e6);
	}

	/** Vanilla's base columns have no carved caves and ravines, so where one opens the ground there is nothing to compare with. */
	private static boolean isDug(final LodCarver carver, final int step, final int x, final int y, final int z) {
		CarvingMask holes = step > 2 ? null : carver.holes(x >> 4, z >> 4);
		return holes != null && holes.getColumn(x & 15, z & 15).isCarved(y);
	}

	/** Holes below sea level, such as ravines, have to be dry or flooded as in vanilla. */
	private static boolean checkWater(final LodSampler.Tile[] tiles, final int span, final int step, final NoiseBasedChunkGenerator generator, final LevelHeightAccessor heights, final RandomState randomState, final LodCarver carver) {
		int seaLevel = generator.getSeaLevel();
		List<int[]> dry = new ArrayList<>();
		List<int[]> wet = new ArrayList<>();
		for (int tile = 0; tile < tiles.length; tile++) {
			for (int cell = 0; cell < LodSampler.CELLS * LodSampler.CELLS; cell++) {
				int index = tiles[tile].index(cell / LodSampler.CELLS, cell % LodSampler.CELLS);
				if (tiles[tile].ground()[index] != LodSampler.NO_GROUND && tiles[tile].ground()[index] < seaLevel - 1) {
					(tiles[tile].water()[index] == LodSampler.NO_GROUND ? dry : wet).add(new int[]{tile, cell, tiles[tile].water()[index]});
				}
			}
		}
		int[] same = new int[2];
		int[] checked = new int[2];
		for (int kind = 0; kind < 2; kind++) {
			List<int[]> found = kind == 0 ? dry : wet;
			checked[kind] = Math.min(found.size(), 300);
			int count = checked[kind];
			same[kind] = (int)IntStream.range(0, count).parallel().filter(i -> {
				int[] place = found.get((int)((long)i * found.size() / count));
				int x = (place[0] % 4 - 2) * span + place[1] / LodSampler.CELLS * step;
				int z = (place[0] / 4 - 2) * span + place[1] % LodSampler.CELLS * step;
				NoiseColumn column = generator.getBaseColumn(x, z, heights, randomState);
				if (isDug(carver, step, x, column.findTopSolidBlockY(), z)) {
					return true;
				}
				boolean solid = column.topBlockY() == column.findTopSolidBlockY();
				return solid ? place[2] == LodSampler.NO_GROUND : place[2] == column.topBlockY() + 1;
			}).count();
		}
		System.out.printf("          below the sea: %d dry, %d of %d as in vanilla; %d flooded, %d of %d as in vanilla%n", dry.size(), same[0], checked[0], wet.size(), same[1], checked[1]);
		return same[0] >= checked[0] * 0.9 && same[1] >= checked[1] * 0.9;
	}

	private static boolean check(final HolderLookup.Provider registries, final NoiseBasedChunkGenerator generator, final String name, final LevelHeightAccessor heights, final DimensionType dimension) {
		RandomState randomState = RandomState.createForGenerator(registries.lookupOrThrow(Registries.NOISE), 12345L, generator, heights);
		LodSampler sampler = new LodSampler(randomState, generator, 12345L, dimension, null, LodTrees.Contents.ALL);
		LodCarver carver = new LodCarver(generator, randomState);
		// Has a carved cave in ground that was only found above the first scan.
		sampler.sample(64, 1856, 1);
		IntStream.range(0, 60).parallel().forEach(i -> sampler.sample(i * 256, 0, 4));

		boolean ok = true;
		for (int step : new int[]{1, 2, 4, 8, 16, 256, 65536}) {
			int span = step * LodSampler.CELLS;
			LodSampler.Tile[] tiles = new LodSampler.Tile[16];
			IntStream.range(0, tiles.length).parallel().forEach(i -> tiles[i] = sampler.sample((i % 4 - 2) * span, (i / 4 - 2) * span, step));
			int timed = 5;
			long start = System.nanoTime();
			for (int i = 0; i < timed; i++) {
				sampler.sample((i * 3 + 7) * span, (i - 2) * span, step);
			}
			double single = (System.nanoTime() - start) / 1e6 / timed;

			// Vanilla's column is the slow side of this comparison, so it is the part spread over every core.
			int[] errors = IntStream.range(0, 480).parallel().map(i -> {
				int tile = i % tiles.length;
				int cellX = i * 7 % LodSampler.CELLS;
				int cellZ = i * 13 % LodSampler.CELLS;
				int actual = tiles[tile].ground()[tiles[tile].index(cellX, cellZ)];
				int x = (tile % 4 - 2) * span + cellX * step;
				int z = (tile / 4 - 2) * span + cellZ * step;
				int expected = generator.getBaseColumn(x, z, heights, randomState).findTopSolidBlockY();
				if (isDug(carver, step, x, expected, z)) {
					return 0;
				}
				return actual == LodSampler.NO_GROUND ? (expected < heights.getMinY() ? 0 : 999) : Math.abs(expected - actual);
			}).sorted().toArray();
			long exact = Arrays.stream(errors).filter(e -> e == 0).count();
			System.out.printf("%-9s step %-6d %6.2f ms/tile  exact %5.1f%%  p95 %d  p99 %d  max %d%n", name, step, single, exact * 100.0 / errors.length,
				errors[errors.length * 95 / 100], errors[errors.length * 99 / 100], errors[errors.length - 1]);
			// The widest cells have no caves.
			ok &= errors[errors.length * 95 / 100] <= (step < 32 ? 2 : 8);
			ok &= step > 8 || exact >= errors.length * 0.97;
			ok &= step > 256 || checkWater(tiles, span, step, generator, heights, randomState, carver);
		}
		int tiles = 120;
		long start = System.nanoTime();
		IntStream.range(0, tiles).parallel().forEach(i -> sampler.sample((i % 25) * 256, (i / 25) * 256, 4));
		System.out.printf("%-9s %d tiles on all cores: %.0f ms%n", name, tiles, (System.nanoTime() - start) / 1e6);
		return ok;
	}
}
