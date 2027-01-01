package varmax.speedgen;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Turns sampled columns into packed quads: 16 bytes each, unpacked by lod.vsh. */
final class LodMesher {
	static final int QUAD_BYTES = 16;
	/** Largest cell size that gets light and see-through water. */
	static final int NEAR_STEP = 4;
	/** Largest cell size that gets textures. In coarser ones a texel is well below a pixel at any zoom, so flat colours look the same and draw faster. */
	private static final int TEXTURED_STEP = 2;
	private static final int CELLS = LodSampler.CELLS;
	/** The mesher's own arrays have one border cell on each side. */
	static final int SIZE = CELLS + 2;
	private static final int UP = 0;
	private static final int NORTH = 1;
	private static final int SOUTH = 2;
	private static final int WEST = 3;
	private static final int EAST = 4;
	private static final int DOWN = 5;
	private static final int[] NEIGHBOR = {0, -1, 1, -SIZE, SIZE};
	/** Depth of walls with nothing beside them, such as the rim of an End island. */
	private static final int VOID_WALL = 24;
	/** Coarser tiles never lie next to ones with see-through water. */
	private static final int MAX_SEA_WALL_STEP = 64;
	/** How bright distant ground under trees is, about what light leaves on nearer tiles. */
	private static final float TREE_SHADE = 0.75F;
	/** Look flag of faces that blend with what is behind them. */
	private static final long TRANSLUCENT = 1L << 48;
	private static final int FULL_BRIGHT = -1;
	/** What full brightness is on tiles coarser than blocks, which leaves room for brighter edges. Must match lod.vsh. */
	private static final int COARSE_BRIGHT = 225;
	private static final int EDGE = 15;
	private static final int OCCLUSION = 30;
	static final int MODEL = 6;
	static final int BLENDED = 7;
	/** What real caves beside a tile end at, see {@link #emitInside}. */
	static final int INSIDE = 8;
	/** Tiles are cut into this many parts along each side, and quads sorted by direction, plants and blended faces last, and then by part. What is out of sight can be skipped, and the rest needs few draws. */
	static final int PARTS = 4;
	private static final int PART = CELLS / PARTS;
	static final int SLOTS = (INSIDE + 1) * PARTS * PARTS;
	/** Along each side, how many squares of ground tell what is hidden behind them. */
	static final int SQUARES = 8;
	/** Opacity of the vanilla water texture. */
	private static final float WATER_ALPHA = 0.7F;
	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();

	private final LodSampler.Tile tile;
	private final LodSampler sampler;
	private final LodMaterials materials;
	private final int originX;
	private final int originZ;
	private final int step;
	private final boolean near;
	private final boolean smooth = LodOption.SMOOTH_LIGHTING.on();
	/** Top of the ground, exclusive. Looks are packed by {@link #pack}. */
	private final int[] top = new int[SIZE * SIZE];
	private final long[] topLook = new long[SIZE * SIZE];
	private final long[] sideLook = new long[SIZE * SIZE];
	private final long[] waterLook = new long[SIZE * SIZE];
	/** Top of the ground or of the highest tree or building on it. */
	private final int[] heights = new int[SIZE * SIZE];
	/** Top of the sea floor where coarse tiles draw the sea itself as solid ground. */
	private final int[] water = new int[SIZE * SIZE];
	private final int[] seaFloor = new int[SIZE * SIZE];
	private final CellTints tints = new CellTints();
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	private final Map<Strip, int[]> rows = new HashMap<>();
	private final Map<Strip, int[]> bands = new HashMap<>();
	/** Like {@link #bands}, for {@link #emitInside}. */
	private final Map<Strip, int[]> inside = new HashMap<>();
	private @Nullable LodLight light;
	/** Trees and overhanging rock by column, or null if there are none. */
	private final LodTrees.Run[] @Nullable [] runs;
	private final Scratch scratch = SCRATCH.get();
	private final int[] low = new int[PARTS * PARTS];
	private final int[] high = new int[PARTS * PARTS];

	private static final int DARK = 0x01010101 * Math.round(LodLight.brightness(0.0F) * 255.0F / 15.0F) * 15;
	/** Tiles of different detail find the same caves, but up to this many blocks apart sideways and down. */
	private static final int CAVE_NEAR = 8;
	private static final int CAVE_DEPTH = 8;
	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	/** Quads in the order they come, four ints each, and the slot each belongs to. Workers keep theirs from tile to tile. */
	private static final class Scratch {
		private int[] quads = new int[4 << 14];
		private short[] slots = new short[1 << 14];
		private int count;
	}

	/** {@code quads} is native memory that whoever takes the mesh has to free. Slot s is the quads from {@code starts[s]} to {@code starts[s + 1]}, see {@link #slot}. Parts reach from {@code low} to {@code high}, and squares are solid up to {@code solid} and have nothing above {@code peaks}. Ground is {@code flat} if none of it has a texture. */
	record Mesh(@Nullable ByteBuffer quads, int[] starts, int[] low, int[] high, int[] solid, int[] peaks, boolean flat) {
		int minY() {
			return Arrays.stream(this.low).min().getAsInt();
		}

		int maxY() {
			return Arrays.stream(this.high).max().getAsInt();
		}

		int count() {
			return this.starts[SLOTS];
		}
	}

	static int slot(final int part, final int group) {
		return group * PARTS * PARTS + part;
	}

	/** Faces that can merge: same direction, plane, extent across, look and corner brightness. */
	private record Strip(int direction, int plane, int from, int to, long look, int shades) {
	}

	private LodMesher(final LodSampler.Tile tile, final LodSampler sampler, final LodMaterials materials, final int originX, final int originZ, final int step) {
		this.tile = tile;
		this.sampler = sampler;
		this.materials = materials;
		this.originX = originX;
		this.originZ = originZ;
		this.step = step;
		this.near = step <= NEAR_STEP;
		this.scratch.count = 0;
		this.runs = tile.growth().runs() == null && (step == LodTrees.CROWN_STEP || !tile.overhangs().isEmpty()) ? new LodTrees.Run[SIZE * SIZE][] : tile.growth().runs();
	}

	static Mesh build(final LodSampler.Tile tile, final LodSampler sampler, final LodMaterials materials, final int originX, final int originZ, final int step) {
		LodMesher mesher = new LodMesher(tile, sampler, materials, originX, originZ, step);
		Arrays.fill(mesher.low, Integer.MAX_VALUE);
		Arrays.fill(mesher.high, Integer.MIN_VALUE);
		for (int x = -1; x <= CELLS; x++) {
			for (int z = -1; z <= CELLS; z++) {
				mesher.resolve(x, z);
			}
		}
		for (int i = 0; i < mesher.top.length; i++) {
			LodTrees.Run[] column = mesher.runs == null ? null : mesher.runs[i];
			mesher.heights[i] = column == null ? mesher.top[i] : Math.max(mesher.top[i], column[column.length - 1].top());
		}
		if (mesher.near) {
			boolean sea = sampler.fluid().getFluidState().is(FluidTags.WATER);
			if (!sea) {
				Arrays.fill(mesher.water, LodSampler.NO_GROUND);
			}
			mesher.light = new LodLight(mesher.top, mesher.runs, mesher.water, step, !sampler.isEnd());
			mesher.emitModels();
		}
		for (int x = 0; x < CELLS; x++) {
			for (int z = 0; z < CELLS; z++) {
				mesher.emitGround(x, z);
				mesher.emitTrees(x, z);
			}
			mesher.rows.forEach(mesher.closeRow(x));
			mesher.rows.clear();
		}
		mesher.bands.forEach(mesher::quad);
		mesher.inside.forEach(mesher::insideQuad);
		int[] starts = new int[SLOTS + 1];
		Scratch scratch = mesher.scratch;
		boolean flat = true;
		for (int i = 0; i < scratch.count; i++) {
			starts[scratch.slots[i] + 1]++;
			flat &= scratch.slots[i] >= slot(0, MODEL) || (scratch.quads[i * 4 + 3] & 0xFFFF) == 0;
		}
		for (int slot = 0; slot < SLOTS; slot++) {
			starts[slot + 1] += starts[slot];
		}
		int[] solid = new int[SQUARES * SQUARES];
		Arrays.fill(solid, Integer.MAX_VALUE);
		int[] peaks = new int[SQUARES * SQUARES];
		Arrays.fill(peaks, LodSampler.NO_GROUND);
		for (int x = 0; x < CELLS; x++) {
			for (int z = 0; z < CELLS; z++) {
				int square = x * SQUARES / CELLS + z * SQUARES / CELLS * SQUARES;
				solid[square] = Math.min(solid[square], mesher.top[index(x, z)]);
				peaks[square] = Math.max(peaks[square], Math.max(mesher.heights[index(x, z)], mesher.water[index(x, z)]));
			}
		}
		// Last, so that nothing can fail and leave it behind.
		ByteBuffer all = scratch.count == 0 ? null : MemoryUtil.memAlloc(scratch.count * QUAD_BYTES);
		int[] next = starts.clone();
		for (int i = 0; i < scratch.count; i++) {
			int at = next[scratch.slots[i]]++ * QUAD_BYTES;
			for (int j = 0; j < 4; j++) {
				all.putInt(at + j * Integer.BYTES, scratch.quads[i * 4 + j]);
			}
		}
		return new Mesh(all, starts, mesher.low, mesher.high, solid, peaks, flat);
	}

	private static int index(final int x, final int z) {
		return (x + 1) * SIZE + z + 1;
	}

	private static long pack(final int tint, final int material) {
		return tint & 0xFFFFFFL | (long)material << 32;
	}

	/** Brightness only counts on far tiles; near ones light every corner. */
	private long look(final BlockState state, final Direction face, final float brightness) {
		LodMaterials.Material material = this.materials.get(state, face);
		int tint = state.is(Blocks.WATER) ? this.waterTint() : material.tint(state, this.tints, this.pos);
		// Lava keeps its material, which makes it glow.
		return this.step <= TEXTURED_STEP || state.is(Blocks.LAVA) ? pack(tint, material.id()) : pack(similar(material.average(tint, this.near ? 1.0F : brightness)), 0);
	}

	private int waterTint() {
		return this.tints.getBlockTint(this.pos, (at, blockX, blockZ) -> at.getWaterColor()) & 0xFFFFFF;
	}

	/** Distant colours in steps too small to see, so that far more faces merge. */
	private static int similar(final int color) {
		return color & 0xF8F8F8 | 0x040404;
	}

	private boolean freezes(final Biome biome, final int y) {
		return biome.hasPrecipitation() && biome.coldEnoughToSnow(this.pos.set(this.pos.getX(), y, this.pos.getZ()), this.sampler.seaLevel());
	}

	private void resolve(final int x, final int z) {
		int index = index(x, z);
		int column = this.tile.index(x, z);
		int ground = this.tile.ground()[column];
		int water = this.water[index] = this.tile.water()[column];
		if (ground == LodSampler.NO_GROUND) {
			this.top[index] = LodSampler.NO_GROUND;
			return;
		}
		LodSampler.Overhang overhang = this.tile.overhangs().get(column);
		if (overhang != null) {
			ground = overhang.floor();
			water = this.water[index] = overhang.water();
			this.runs[index] = stack(overhang.rock(), this.runs[index]);
			if (ground == LodSampler.NO_GROUND) {
				// shortcut: chorus is left out from cells of 16 blocks on, upgrade if its end shows.
				this.top[index] = LodSampler.NO_GROUND;
				return;
			}
		}
		Holder<Biome> biomeHolder = this.tile.biomes()[column];
		Biome biome = biomeHolder.value();
		this.tints.move(x, z);
		this.pos.set(this.originX + x * this.step, ground + 1, this.originZ + z * this.step);
		int seaLevel = this.sampler.seaLevel();
		BlockState fluid = this.sampler.fluid();
		boolean submerged = water != LodSampler.NO_GROUND;
		BlockState surface = overhang != null ? overhang.surface() : this.tile.surface()[column] == null ? STONE : this.tile.surface()[column];
		float light = submerged ? LodLight.brightness(15 - (water - 1 - ground)) : 1.0F;
		if (this.step == LodTrees.CROWN_STEP && !submerged) {
			LodTrees.Run crown = this.sampler.trees().canopy(biomeHolder, surface).crown(this.hash(x, z));
			this.runs[index] = crown == null ? null : new LodTrees.Run[]{new LodTrees.Run(ground + 1 + crown.bottom(), ground + 1 + crown.top(), crown.state())};
		}
		boolean snowy = !submerged && !this.hasTrees(index) && !(surface.getBlock() instanceof LiquidBlock) && this.freezes(biome, ground + 1);
		if (!this.near && this.hasTrees(index)) {
			light *= TREE_SHADE;
		}

		this.top[index] = ground + 1;
		this.topLook[index] = this.look(snowy ? SNOW : surface, Direction.UP, light);
		BlockState side = snowy ? surface.trySetValue(BlockStateProperties.SNOWY, true) : surface;
		this.sideLook[index] = this.near ? this.look(side, Direction.NORTH, light) : this.topLook[index];

		if (submerged) {
			int floor = this.materials.get(surface, Direction.UP).average(this.materials.get(surface, Direction.UP).tint(surface, this.tints, this.pos), light);
			this.waterLook[index] = this.waterLook(fluid, biome, floor, water);
			if (!this.near) {
				this.seaFloor[index] = ground + 1;
				this.top[index] = water;
				this.topLook[index] = this.sideLook[index] = this.waterLook[index];
			}
		} else if (this.step > LodTrees.CROWN_STEP) {
			// Up to a pixel higher, so that more of them line up.
			int unit = this.step / LodTrees.CROWN_STEP;
			this.top[index] = seaLevel - Math.floorDiv(seaLevel - this.top[index], unit) * unit;
			this.coverWithTrees(index, x, z, biomeHolder, surface);
		}
	}

	/** Trees go on top of the rock they grow on. */
	private static LodTrees.Run[] stack(final LodTrees.Run[] rock, final LodTrees.Run @Nullable [] trees) {
		if (trees == null) {
			return rock;
		}
		List<LodTrees.Run> result = new ArrayList<>(List.of(rock));
		int top = rock[rock.length - 1].top();
		for (LodTrees.Run run : trees) {
			if (run.top() > top) {
				result.add(new LodTrees.Run(Math.max(run.bottom(), top), run.top(), run.state()));
			}
		}
		return result.toArray(LodTrees.Run[]::new);
	}

	/** How many of a column's runs are rock. */
	private int rocks(final int index) {
		LodSampler.Overhang overhang = this.tile.overhangs().get(this.tile.index(index / SIZE - 1, index % SIZE - 1));
		return overhang == null ? 0 : overhang.rock().length;
	}

	private long waterLook(final BlockState fluid, final Biome biome, final int floor, final int water) {
		if (!fluid.getFluidState().is(FluidTags.WATER)) {
			return this.look(fluid, Direction.UP, 1.0F);
		}
		boolean ice = this.freezes(biome, water - 1);
		LodMaterials.Material material = this.materials.get(ice ? Blocks.ICE.defaultBlockState() : fluid, Direction.UP);
		int tint = ice ? 0xFFFFFF : this.waterTint();
		if (this.near) {
			return pack(tint, material.id()) | TRANSLUCENT;
		}
		return pack(similar(mix(floor, material.average(tint, 1.0F), WATER_ALPHA)), 0);
	}

	private void coverWithTrees(final int index, final int x, final int z, final Holder<Biome> biome, final BlockState surface) {
		LodTrees.Canopy canopy = this.sampler.trees().canopy(biome, surface);
		if (canopy.leaves() == null) {
			return;
		}
		int crown = this.top[index] + canopy.height();
		boolean snowy = this.freezes(biome.value(), crown);
		int leaves = (int)this.look(snowy ? SNOW : canopy.leaves(), Direction.UP, 1.0F);
		float share = canopy.coverage();
		this.top[index] += Math.round(canopy.height() * share);
		this.topLook[index] = this.sideLook[index] = pack(similar(mix((int)this.topLook[index], leaves, share)), 0);
	}

	/** The same for a cell whichever tile asks. */
	private long hash(final int x, final int z) {
		long hash = (this.originX / this.step + x) * 0x9E3779B97F4A7C15L ^ (this.originZ / this.step + z) * 0xC2B2AE3D27D4EB4FL;
		hash = (hash ^ hash >>> 32) * 0xD6E8FEB86659FD93L;
		return hash ^ hash >>> 32;
	}

	private static int mix(final int from, final int to, final float share) {
		int result = 0;
		for (int shift = 16; shift >= 0; shift -= 8) {
			int a = from >> shift & 0xFF;
			int b = to >> shift & 0xFF;
			result |= Math.round(a + (b - a) * share) << shift;
		}
		return result;
	}

	private boolean hasTrees(final int index) {
		return this.runs != null && this.runs[index] != null;
	}

	private void emitGround(final int x, final int z) {
		int index = index(x, z);
		int top = this.top[index];
		if (top == LodSampler.NO_GROUND) {
			return;
		}
		this.top(UP, x, z, top, this.topLook[index], !this.near && this.waterLook[index] != 0L ? this.even(FULL_BRIGHT) : this.shades(UP, x, top - 1, z));
		if (this.near && this.waterLook[index] != 0L) {
			LodSampler.Overhang overhang = this.tile.overhangs().get(this.tile.index(x, z));
			int water = overhang == null ? this.tile.water()[this.tile.index(x, z)] : overhang.water();
			// Fluids are lit flat, by the brighter of their own space and the one above.
			this.top(UP, x, z, water, this.waterLook[index], this.even(this.light.flat(x, water, z)));
		}
		for (int direction = NORTH; direction <= EAST; direction++) {
			boolean tileEdge = direction == NORTH ? z == 0 : direction == SOUTH ? z == CELLS - 1 : direction == WEST ? x == 0 : x == CELLS - 1;
			int bottom = this.wallBottom(index, index + NEIGHBOR[direction], tileEdge);
			if (!this.tile.overhangs().isEmpty() && (this.near || this.waterLook[index] == 0L) && atEdge(direction, x, z)) {
				// The land next door may be hollow in other places than this tile thinks, and sky would show through it. Caves are dark, but not where heights just differ a little.
				int lowest = this.lowest(x, z);
				int skirt = Math.min(bottom, top) - Math.max(4, this.step * 2);
				if (lowest < skirt) {
					bottom = skirt;
					this.extend(new Strip(direction, direction <= SOUTH ? z : x, lowest, skirt, this.look(STONE, Direction.NORTH, 1.0F), DARK), direction <= SOUTH ? x : z);
				}
			}
			int along = direction <= SOUTH ? z : x;
			boolean quarterEdge = along == (direction == NORTH || direction == WEST ? CELLS / 2 : CELLS / 2 - 1);
			if (!this.near && this.waterLook[index] != 0L && this.step <= MAX_SEA_WALL_STEP && (tileEdge || quarterEdge)) {
				// Finer water next door is see-through; without a wall down to the sea floor, sky would show below this tile.
				bottom = Math.min(bottom, this.seaFloor[index] - this.step * 2);
			}
			if (this.step == 1 && (along & 15) == (direction == NORTH || direction == WEST ? 0 : 15) && this.sampler.hasFloor()) {
				this.emitInside(direction, x, z, index, bottom);
			}
			if (bottom < top && !this.near && this.waterLook[index] != 0L) {
				// Hidden behind the surface next door except for the odd pixel along its edge, which must not be darker than the surface.
				this.extend(new Strip(direction, along, bottom, top, seaWallLook(this.waterLook[index], direction), this.even(FULL_BRIGHT)), direction <= SOUTH ? x : z);
			} else if (bottom < top) {
				this.emitWall(direction, x, z, index, bottom, top);
			}
		}
	}

	/** The colour that ends up like the water's surface after lod.vsh shades it as a wall. */
	private static long seaWallLook(final long look, final int direction) {
		if (look >>> 32 != 0L) {
			// Glows the same from all sides.
			return look;
		}
		float shade = direction <= SOUTH ? 0.8F : 0.6F;
		int color = 0;
		for (int shift = 16; shift >= 0; shift -= 8) {
			color |= Math.min(255, Math.round((look >> shift & 0xFF) / shade)) << shift;
		}
		return pack(color, 0);
	}

	private int wallBottom(final int index, final int neighbor, final boolean tileEdge) {
		if (this.top[neighbor] == LodSampler.NO_GROUND) {
			return this.top[index] - VOID_WALL;
		}
		int bottom = this.top[neighbor];
		// A coarser tile may sit next door with slightly different heights; a skirt hides the crack.
		boolean flat = bottom == this.top[index] && this.topLook[index] == this.topLook[neighbor];
		return tileEdge && !flat ? Math.min(bottom, this.top[index]) - Math.min(this.step * 2, 64) : bottom;
	}

	/**
	 * Where a column and the one in the next chunk are both solid, down to the bottom of the world. A real chunk there may have caves that lead under this one, where LODs are filled: without a wall one would look through into the sky.
	 * Only drawn beside real chunks, as other LODs know where their neighbours are hollow. {@code bottom} is how far down the ground has a side already.
	 */
	private void emitInside(final int direction, final int x, final int z, final int index, final int bottom) {
		int neighbor = index + NEIGHBOR[direction];
		int top = this.top[index];
		// Not up to the surface: quads are drawn a little larger, and the dark edge would show there.
		this.inside(direction, x, z, this.sampler.minY(), Math.min(top - 1, bottom));
		if (atEdge(direction, x, z)) {
			// Sides there are drawn whole.
			return;
		}
		int rocks = this.rocks(neighbor);
		for (int i = 0; i < rocks; i++) {
			LodTrees.Run rock = this.runs[neighbor][i];
			this.inside(direction, x, z, Math.max(bottom, rock.bottom()), Math.min(top - 1, rock.top()));
		}
		int own = this.rocks(index);
		for (int i = 0; i < own; i++) {
			LodTrees.Run run = this.runs[index][i];
			this.inside(direction, x, z, run.bottom(), Math.min(run.top() - 1, this.top[neighbor]));
			for (int j = 0; j < rocks; j++) {
				LodTrees.Run rock = this.runs[neighbor][j];
				this.inside(direction, x, z, Math.max(Math.max(run.bottom(), rock.bottom()), this.top[neighbor]), Math.min(run.top() - 1, rock.top()));
			}
		}
	}

	private void inside(final int direction, final int x, final int z, final int from, final int to) {
		if (from < to) {
			this.extendInside(new Strip(direction, direction <= SOUTH ? z : x, from, to, this.look(STONE, Direction.NORTH, 1.0F), DARK), direction <= SOUTH ? x : z);
		}
	}

	private void extendInside(final Strip key, final int position) {
		int[] band = this.inside.get(key);
		if (band != null && band[1] == position && position % PART != 0) {
			band[1]++;
			return;
		}
		if (band != null) {
			this.insideQuad(key, band);
		}
		this.inside.put(key, new int[]{position, position + 1});
	}

	private void insideQuad(final Strip strip, final int[] band) {
		this.quad(strip, band, INSIDE);
	}

	/** How deep caves next to a cell could be, or the highest number if there are none nearby. */
	private int lowest(final int x, final int z) {
		int reach = Math.min(this.tile.border(), CAVE_NEAR / this.step);
		int low = Integer.MAX_VALUE;
		for (int nextX = x - reach; nextX <= x + reach; nextX++) {
			for (int nextZ = z - reach; nextZ <= z + reach; nextZ++) {
				LodSampler.Overhang overhang = this.tile.overhangs().get(this.tile.index(nextX, nextZ));
				low = overhang == null ? low : Math.min(low, overhang.floor() - CAVE_DEPTH);
			}
		}
		return low;
	}

	/** The surface block's own side first, then whatever the surface rules put below it. */
	private void emitWall(final int direction, final int x, final int z, final int index, final int bottom, final int top) {
		int upper = this.near ? Math.max(bottom, top - this.step) : bottom;
		this.openSide(direction, x, z, upper, top, this.sideLook[index]);
		if (upper == bottom) {
			return;
		}
		BlockState[] below = this.rocks(index) > 0 ? null : this.tile.walls()[this.tile.index(x, z)];
		this.tints.move(x, z);
		int from = upper;
		while (from > bottom) {
			BlockState state = wallBlock(below, top - 1 - from);
			int to = from - 1;
			while (to > bottom && wallBlock(below, top - 1 - to) == state) {
				to--;
			}
			this.openSide(direction, x, z, to, from, this.look(state, Direction.NORTH, 1.0F));
			from = to;
		}
	}

	/** Leaves out what rock hanging next door covers. */
	private void openSide(final int direction, final int x, final int z, final int bottom, final int top, final long look) {
		int neighbor = index(x, z) + NEIGHBOR[direction];
		int rocks = this.rocks(neighbor);
		int from = bottom;
		for (int i = 0; i < rocks && !atEdge(direction, x, z); i++) {
			LodTrees.Run rock = this.runs[neighbor][i];
			if (rock.top() > from && rock.bottom() < top) {
				if (rock.bottom() > from) {
					this.side(direction, x, z, from, rock.bottom(), look);
				}
				from = rock.top();
			}
		}
		if (from < top) {
			this.side(direction, x, z, from, top, look);
		}
	}

	/** Whether a tile of another detail may be next door: at the rim, and in the middle, as each quarter can be replaced alone. */
	private static boolean atEdge(final int direction, final int x, final int z) {
		return (direction <= SOUTH ? z : x) % (CELLS / 2) == (direction == NORTH || direction == WEST ? 0 : CELLS / 2 - 1);
	}

	private static BlockState wallBlock(final BlockState @Nullable [] below, final int depth) {
		return below == null || depth >= below.length || below[depth] == null ? STONE : below[depth];
	}

	private void emitTrees(final int x, final int z) {
		int index = index(x, z);
		if (!this.hasTrees(index)) {
			return;
		}
		LodTrees.Run[] runs = this.runs[index];
		int rocks = this.rocks(index);
		this.tints.move(x, z);
		for (int i = 0; i < runs.length; i++) {
			LodTrees.Run run = runs[i];
			this.pos.set(this.originX + x * this.step, run.bottom(), this.originZ + z * this.step);
			// Leaves on rock are see-through.
			if (i < rocks || i + 1 == runs.length || runs[i + 1].bottom() > run.top()) {
				boolean snowy = i + 1 == runs.length && (i < rocks && !(run.state().getBlock() instanceof LiquidBlock) || run.state().getBlock() instanceof LeavesBlock || run.state().is(Blocks.PACKED_ICE)) && this.top[index] != LodSampler.NO_GROUND
					&& this.freezes(this.tile.biomes()[this.tile.index(x, z)].value(), run.top());
				this.top(UP, x, z, run.top(), this.look(snowy ? SNOW : run.state(), Direction.UP, 1.0F), this.shades(UP, x, run.top() - 1, z));
			}
			if ((i == 0 || runs[i - 1].top() < run.bottom()) && run.bottom() > this.top[index]) {
				this.top(DOWN, x, z, run.bottom(), this.look(run.state(), Direction.DOWN, 1.0F), this.shades(DOWN, x, run.bottom(), z));
			}
			long look = this.look(run.state(), i < rocks && !this.near ? Direction.UP : Direction.NORTH, 1.0F);
			for (int direction = NORTH; direction <= EAST; direction++) {
				if (i < rocks && atEdge(direction, x, z)) {
					// Next door the gap may be elsewhere, so close the rock here.
					this.side(direction, x, z, run.bottom(), run.top(), look);
					continue;
				}
				int neighbor = index + NEIGHBOR[direction];
				this.emitTreeSide(direction, x, z, neighbor, run, look, i < rocks ? this.rocks(neighbor) : this.hasTrees(neighbor) ? this.runs[neighbor].length : 0);
			}
		}
	}

	/** Only the parts of a run that the neighbouring column and the first few of its runs leave open. */
	private void emitTreeSide(final int direction, final int x, final int z, final int neighbor, final LodTrees.Run run, final long look, final int covering) {
		int from = Math.max(run.bottom(), this.top[neighbor]);
		for (int i = 0; i < covering; i++) {
			LodTrees.Run other = this.runs[neighbor][i];
			if (other.top() > from && other.bottom() < run.top()) {
				if (other.bottom() > from) {
					this.side(direction, x, z, from, other.bottom(), look);
				}
				from = other.top();
			}
		}
		if (from < run.top()) {
			this.side(direction, x, z, from, run.top(), look);
		}
	}

	private int shades(final int direction, final int x, final int y, final int z) {
		if (this.step == 1) {
			return this.smooth ? this.light.smooth(direction, x, y, z) : this.light.front(direction, x, y, z);
		}
		int front = this.light == null ? FULL_BRIGHT : this.light.front(direction, x, y, z);
		return this.smooth && direction == UP ? this.relief(front, index(x, z), y + 1) : this.even(front);
	}

	/** The same brightness at all corners. */
	private int even(final int shades) {
		return this.step == 1 ? shades : 0x01010101 * scale(shades & 0xFF, COARSE_BRIGHT);
	}

	private static int scale(final int light, final int brightness) {
		return Math.round(light * brightness / 255.0F / 15.0F) * 15;
	}

	/** Corners of a coarse cell's top get darker by how far the cells around them rise, compared to the cell size, and brighter where they drop. */
	private int relief(final int light, final int index, final int y) {
		int result = 0;
		for (int i = 0; i < 4; i++) {
			int sideX = i < 2 ? -SIZE : SIZE;
			int sideZ = i == 0 || i == 3 ? -1 : 1;
			float first = this.rise(index + sideX, y);
			float second = this.rise(index + sideZ, y);
			float diagonal = this.rise(index + sideX + sideZ, y);
			int solid = Math.round(Math.max(first, 0.0F) + Math.max(second, 0.0F) + Math.max(diagonal, 0.0F));
			int brightness = solid > 0 ? COARSE_BRIGHT - OCCLUSION * solid : Math.min(first, second) <= -0.5F ? COARSE_BRIGHT + EDGE : COARSE_BRIGHT;
			result |= scale(light & 0xFF, brightness) << 8 * i;
		}
		return result;
	}

	private float rise(final int index, final int y) {
		return Math.clamp((this.heights[index] - (float)y) / this.step, -1.0F, 1.0F);
	}

	/** Coarse walls get darker towards the ground in front and brighter at their upper edge, which costs no extra faces. */
	private int wallShades(final int light, final int index, final int neighbor, final int bottom, final int top) {
		if (!this.smooth) {
			return this.even(light);
		}
		float size = Math.min(1.0F, (top - bottom) / (float)this.step);
		int lower = scale(light & 0xFF, bottom <= this.heights[neighbor] ? COARSE_BRIGHT - Math.round(2 * OCCLUSION * size) : COARSE_BRIGHT);
		int upper = scale(light & 0xFF, top >= this.heights[index] && size >= 0.5F ? COARSE_BRIGHT + EDGE : COARSE_BRIGHT);
		return lower | upper << 8 | upper << 16 | lower << 24;
	}

	/** Grass, stairs, torches and the like: each face of their models, at their exact block. */
	private void emitModels() {
		Long2ObjectMap<BlockState> models = this.tile.growth().models();
		for (Long2ObjectMap.Entry<BlockState> entry : models.long2ObjectEntrySet()) {
			this.pos.set(entry.getLongKey());
			int blockX = this.pos.getX() - this.originX;
			int blockZ = this.pos.getZ() - this.originZ;
			int x = blockX / this.step;
			int z = blockZ / this.step;
			int y = this.pos.getY();
			this.tints.move(x, z);
			BlockState state = entry.getValue();
			// Vanilla shifts plants by whole 1/30ths of a block.
			int shiftX = 15 + (int)Math.round(state.getOffset(this.pos).x * 60.0);
			int shiftZ = 15 + (int)Math.round(state.getOffset(this.pos).z * 60.0);
			long below = BlockPos.offset(entry.getLongKey(), Direction.DOWN);
			boolean continues = models.get(below) == state;
			int height = 1;
			for (long above = BlockPos.offset(entry.getLongKey(), Direction.UP); models.get(above) == state; above = BlockPos.offset(above, Direction.UP)) {
				height++;
			}
			for (LodMaterials.ModelQuad quad : this.materials.modelQuads(state)) {
				if (quad.stacks() && continues || quad.spare() && this.step > 1) {
					continue;
				}
				Direction side = quad.side();
				if (side != null && this.light.opaque(
					Math.floorDiv(blockX + side.getStepX(), this.step), y + side.getStepY(), Math.floorDiv(blockZ + side.getStepZ(), this.step)
				)) {
					continue;
				}
				int top = quad.stacks() ? y + height : y + 1;
				int tint = quad.tint() == null ? 0xFFFFFF : quad.tint().colorInWorld(state, this.tints, this.pos);
				int bottomShade = Math.round((this.light.flat(x, y, z) & 0xFF) * quad.shade());
				int topShade = Math.round((this.light.flat(x, top - 1, z) & 0xFF) * quad.shade());
				this.write(
					blockX | blockZ << 8 | shiftX << 16 | shiftZ << 21 | MODEL << 28, y, top, pack(tint, quad.id()),
					quad.shades(bottomShade, topShade), MODEL
				);
			}
		}
	}

	/** Whether brightness stays the same along the first or the second axis of a face, so neighbours can merge that way. */
	private static boolean constant(final int shades, final boolean alongFirst) {
		return alongFirst ? shades == Integer.rotateLeft(shades & 0x00FF00FF, 8) + (shades & 0x00FF00FF) : (shades & 0xFF) == shades >>> 24 && (shades >> 8 & 0xFF) == (shades >> 16 & 0xFF);
	}

	/** Cells arrive with z ascending inside x, so horizontal faces first grow along z and then, as rows, along x. */
	private void top(final int direction, final int x, final int z, final int y, final long look, final int shades) {
		if (!constant(shades, direction == UP)) {
			this.extend(new Strip(direction, y, z, z + 1, look, shades), x);
			return;
		}
		Strip key = new Strip(direction, y, 0, 0, look, shades);
		int[] row = this.rows.get(key);
		if (row != null && row[1] == z && z % PART != 0) {
			row[1]++;
			return;
		}
		if (row != null) {
			this.extend(new Strip(direction, y, row[0], row[1], look, shades), x);
		}
		this.rows.put(key, new int[]{z, z + 1});
	}

	private BiConsumer<Strip, int[]> closeRow(final int x) {
		return (key, row) -> this.extend(new Strip(key.direction, key.plane, row[0], row[1], key.look, key.shades), x);
	}

	private void side(final int direction, final int x, final int z, final int bottom, final int top, final long look) {
		boolean alongX = direction == NORTH || direction == SOUTH;
		int plane = alongX ? z : x;
		int position = alongX ? x : z;
		// Skirts sit behind the neighbouring ground; they are lit like the block just above it.
		int index = index(x, z);
		int open = this.top[index + NEIGHBOR[direction]];
		if (this.step > 1) {
			// From this far a face can do with the light at its middle.
			int middle = Math.max((bottom + top) / 2, open);
			int light = this.light == null ? FULL_BRIGHT : this.light.front(direction, x, middle, z);
			if (this.light != null && this.light.opaque(x + (direction == WEST ? -1 : direction == EAST ? 1 : 0), middle, z + (direction == NORTH ? -1 : direction == SOUTH ? 1 : 0))) {
				// The middle lies inside a trunk or rock next door, where it is always dark.
				light = Math.max(light & 0xFF, Math.max(this.light.front(direction, x, bottom, z) & 0xFF, this.light.front(direction, x, top - 1, z) & 0xFF)) * 0x01010101;
			}
			this.extend(new Strip(direction, plane, bottom, top, look, this.wallShades(light, index, index + NEIGHBOR[direction], bottom, top)), position);
			return;
		}
		int from = bottom;
		int shades = this.shades(direction, x, Math.max(from, open), z);
		for (int y = from + 1; y < top; y++) {
			int next = this.shades(direction, x, Math.max(y, open), z);
			if (next != shades || !constant(shades, true)) {
				this.extend(new Strip(direction, plane, from, y, look, shades), position);
				from = y;
				shades = next;
			}
		}
		this.extend(new Strip(direction, plane, from, top, look, shades), position);
	}

	private void extend(final Strip key, final int position) {
		if (!constant(key.shades, key.direction == DOWN)) {
			this.quad(key, new int[]{position, position + 1});
			return;
		}
		int[] band = this.bands.get(key);
		if (band != null && band[1] == position && position % PART != 0) {
			band[1]++;
			return;
		}
		if (band != null) {
			this.quad(key, band);
		}
		this.bands.put(key, new int[]{position, position + 1});
	}

	private void quad(final Strip strip, final int[] band) {
		this.quad(strip, band, (strip.look & TRANSLUCENT) != 0L ? BLENDED : strip.direction);
	}

	private void quad(final Strip strip, final int[] band, final int group) {
		int length = band[1] - band[0];
		int across = strip.to - strip.from;
		int shape = switch (strip.direction) {
			case UP, DOWN -> band[0] | strip.from << 7 | length << 14 | across << 21;
			case NORTH, SOUTH -> band[0] | strip.plane << 7 | length << 14 | 1 << 21;
			default -> strip.plane | band[0] << 7 | 1 << 14 | length << 21;
		};
		boolean flat = strip.direction == UP || strip.direction == DOWN;
		this.write(shape | strip.direction << 28, flat ? strip.plane : strip.from, flat ? strip.plane : strip.to, strip.look, strip.shades, group);
	}

	/** Heights fit 12 bits: dimensions reach from -2032 to 2031. */
	private void write(final int shape, final int bottom, final int top, final long look, final int shades, final int group) {
		int part = group == MODEL
			? (shape & 0xFF) / (PART * this.step) + (shape >> 8 & 0xFF) / (PART * this.step) * PARTS
			: (shape & 0x7F) / PART + (shape >> 7 & 0x7F) / PART * PARTS;
		int slot = slot(part, group);
		Scratch scratch = this.scratch;
		if (scratch.count == scratch.slots.length) {
			scratch.slots = Arrays.copyOf(scratch.slots, scratch.count * 2);
			scratch.quads = Arrays.copyOf(scratch.quads, scratch.count * 8);
		}
		int[] target = scratch.quads;
		int at = scratch.count * 4;
		scratch.slots[scratch.count++] = (short)slot;
		// Like Sodium, split the quad along its brighter diagonal.
		boolean flip = (shades & 0xFF) + (shades >> 16 & 0xFF) < (shades >> 8 & 0xFF) + (shades >>> 24);
		target[at] = shape | (flip ? 1 << 31 : 0);
		target[at + 1] = Math.max(bottom, -2048) & 0xFFF | (top & 0xFFF) << 12 | shades << 24;
		target[at + 2] = (int)look & 0xFFFFFF | (shades >> 8 & 0xFF) << 24;
		target[at + 3] = (int)(look >>> 32) & 0xFFFF | shades >>> 16 << 16;
		if (group == INSIDE) {
			// Never more than what shows of the ground above it.
			return;
		}
		this.low[part] = Math.min(this.low[part], bottom);
		this.high[part] = Math.max(this.high[part], top);
	}

	/** Gives block tint sources the biome of the current cell, blended like the default 5x5 biome blend. */
	private final class CellTints implements BlockAndTintGetter {
		private final List<Biome> around = new ArrayList<>();

		void move(final int x, final int z) {
			this.around.clear();
			LodSampler.Tile tile = LodMesher.this.tile;
			Biome center = tile.biomes()[tile.index(x, z)] == null ? null : tile.biomes()[tile.index(x, z)].value();
			int reach = Math.min(tile.border() - 1, 2 / LodMesher.this.step);
			boolean uniform = true;
			for (int dx = -reach; dx <= reach; dx++) {
				for (int dz = -reach; dz <= reach; dz++) {
					Holder<Biome> biome = tile.biomes()[tile.index(x + dx, z + dz)];
					if (biome != null) {
						this.around.add(biome.value());
						uniform &= biome.value() == center;
					}
				}
			}
			if (uniform && center != null) {
				this.around.clear();
				this.around.add(center);
			}
		}

		@Override
		public int getBlockTint(final BlockPos pos, final ColorResolver color) {
			int red = 0;
			int green = 0;
			int blue = 0;
			for (Biome biome : this.around) {
				int value = color.getColor(biome, pos.getX(), pos.getZ());
				red += value >> 16 & 0xFF;
				green += value >> 8 & 0xFF;
				blue += value & 0xFF;
			}
			int count = Math.max(1, this.around.size());
			return 0xFF000000 | red / count << 16 | green / count << 8 | blue / count;
		}

		@Override
		public CardinalLighting cardinalLighting() {
			return CardinalLighting.DEFAULT;
		}

		@Override
		public LevelLightEngine getLightEngine() {
			return LevelLightEngine.EMPTY;
		}

		@Override
		public @Nullable BlockEntity getBlockEntity(final BlockPos pos) {
			return null;
		}

		@Override
		public BlockState getBlockState(final BlockPos pos) {
			return Blocks.AIR.defaultBlockState();
		}

		@Override
		public FluidState getFluidState(final BlockPos pos) {
			return this.getBlockState(pos).getFluidState();
		}

		@Override
		public int getHeight() {
			return 0;
		}

		@Override
		public int getMinY() {
			return 0;
		}
	}
}
