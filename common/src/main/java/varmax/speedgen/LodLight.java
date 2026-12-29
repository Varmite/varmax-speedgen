package varmax.speedgen;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/** Sky light and ambient occlusion of a tile's columns, by the rules real chunks use (vanilla's light engine, Sodium's AoFaceData). */
final class LodLight {
	private static final int SIZE = LodMesher.SIZE;
	private static final int FULL = 15;
	private static final byte OPEN = 0;
	/** Lets light through but darkens corners, like leaves. */
	private static final byte LEAVES = 1;
	private static final byte OPAQUE = 2;
	private static final byte WATER = 3;
	private static final int[] NEIGHBORS = {-SIZE, SIZE, -1, 1};
	/** Per direction, up to down: the block in front of the face. */
	private static final int[][] NORMALS = {{0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}, {0, -1, 0}};
	/** Same corner order as lod.vsh. */
	private static final int[][][] CORNERS = {
		{{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
		{{0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0}},
		{{1, 0, 1}, {1, 1, 1}, {0, 1, 1}, {0, 0, 1}},
		{{0, 0, 1}, {0, 1, 1}, {0, 1, 0}, {0, 0, 0}},
		{{1, 0, 0}, {1, 1, 0}, {1, 1, 1}, {1, 0, 1}},
		{{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}}
	};
	/** Brightness by light level in quarters, as four levels get averaged. */
	private static final float[] BRIGHTNESS = new float[FULL * 4 + 1];

	private final int step;
	private final boolean sky;
	private final int baseY;
	private final int height;
	/** Both indexed by column, then height. */
	private final byte[] kinds;
	private final byte[] light;

	static {
		for (int i = 0; i < BRIGHTNESS.length; i++) {
			BRIGHTNESS[i] = brightness(i / 4.0F);
		}
	}

	/** Relative to full sky light, through the curve lightmap.fsh applies at default brightness. */
	static float brightness(final float skyLight) {
		float level = Math.max(0.0F, skyLight) / FULL;
		float linear = 0.04F + 0.96F * level / (4.0F - 3.0F * level);
		float inverse = 1.0F - linear;
		return (linear + 1.0F - inverse * inverse * inverse * inverse) / 2.0F;
	}

	/** Tops are exclusive, NO_GROUND for the void; water is the exclusive top of the sea on them, or NO_GROUND. */
	LodLight(final int[] tops, final LodTrees.Run[][] runs, final int[] water, final int step, final boolean sky) {
		this.step = step;
		this.sky = sky;
		int low = Integer.MAX_VALUE;
		int high = Integer.MIN_VALUE;
		for (int column = 0; column < tops.length; column++) {
			if (tops[column] != LodSampler.NO_GROUND) {
				low = Math.min(low, tops[column]);
				high = Math.max(high, Math.max(tops[column], water[column]));
			}
			if (runs != null && runs[column] != null) {
				low = Math.min(low, runs[column][0].bottom());
				high = Math.max(high, runs[column][runs[column].length - 1].top());
			}
		}
		this.baseY = low == Integer.MAX_VALUE ? 0 : low - 1;
		this.height = low == Integer.MAX_VALUE ? 1 : high + 2 - this.baseY;
		this.kinds = new byte[tops.length * this.height];
		this.light = new byte[this.kinds.length];
		int[] dimTops = new int[tops.length];
		for (int column = 0; column < tops.length; column++) {
			this.fill(column, tops[column], runs == null ? null : runs[column], water[column], dimTops);
		}
		this.spread(dimTops);
	}

	private void fill(final int column, final int top, final LodTrees.Run[] runs, final int water, final int[] dimTops) {
		int start = column * this.height;
		if (top != LodSampler.NO_GROUND) {
			Arrays.fill(this.kinds, start, start + top - this.baseY, OPAQUE);
			if (top < water) {
				Arrays.fill(this.kinds, start + top - this.baseY, start + water - this.baseY, WATER);
			}
		}
		if (runs != null) {
			for (LodTrees.Run run : runs) {
				byte kind = kind(run.state());
				int from = top == LodSampler.NO_GROUND ? run.bottom() : Math.max(run.bottom(), top);
				if (kind != OPEN && from < run.top()) {
					Arrays.fill(this.kinds, start + from - this.baseY, start + run.top() - this.baseY, kind);
				}
			}
		}
		int level = FULL;
		for (int y = this.height - 1; y >= 0; y--) {
			byte kind = this.kinds[start + y];
			level = kind == OPAQUE ? 0 : !this.sky || kind == OPEN && level == FULL ? FULL : Math.max(0, level - 1);
			this.light[start + y] = (byte)level;
			if (level < FULL && kind != OPAQUE && dimTops[column] == 0) {
				dimTops[column] = y + 1;
			}
		}
	}

	private static byte kind(final BlockState state) {
		return !state.isLightPermeable() ? OPAQUE : state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) ? LEAVES : OPEN;
	}

	/** Sky light reaching sideways under trees and into shaded water. */
	private void spread(final int[] dimTops) {
		IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
		for (int column = 0; column < dimTops.length; column++) {
			for (int y = 0; y < dimTops[column]; y++) {
				for (int side = 0; side < 4; side++) {
					int neighbor = neighbor(column, side);
					if (neighbor >= 0) {
						this.raise(column * this.height + y, this.light[neighbor * this.height + y] - this.step, queue);
					}
				}
			}
		}
		while (!queue.isEmpty()) {
			int cell = queue.dequeueInt();
			int column = cell / this.height;
			int y = cell % this.height;
			int level = this.light[cell];
			for (int side = 0; side < 4; side++) {
				int neighbor = neighbor(column, side);
				if (neighbor >= 0) {
					this.raise(neighbor * this.height + y, level - this.step, queue);
				}
			}
			if (y > 0) {
				this.raise(cell - 1, level - 1, queue);
			}
			if (y < this.height - 1) {
				this.raise(cell + 1, level - 1, queue);
			}
		}
	}

	private void raise(final int cell, final int level, final IntArrayFIFOQueue queue) {
		if (level > this.light[cell] && this.kinds[cell] != OPAQUE) {
			this.light[cell] = (byte)level;
			queue.enqueue(cell);
		}
	}

	private static int neighbor(final int column, final int side) {
		int row = column % SIZE;
		boolean outside = side == 0 ? column < SIZE : side == 1 ? column >= SIZE * (SIZE - 1) : side == 2 ? row == 0 : row == SIZE - 1;
		return outside ? -1 : column + NEIGHBORS[side];
	}

	private int cell(final int x, final int y, final int z) {
		return ((x + 1) * SIZE + z + 1) * this.height + Math.clamp(y - this.baseY, 0, this.height - 1);
	}

	/** Brightness of a block's own space, for faces without smooth lighting. */
	int flat(final int x, final int y, final int z) {
		return 0x01010101 * Math.round(BRIGHTNESS[this.light[this.cell(x, y, z)] * 4] * 255.0F);
	}

	boolean opaque(final int x, final int y, final int z) {
		return this.kinds[this.cell(x, y, z)] == OPAQUE;
	}

	/** The same for all corners: the brightness of the block in front, as without smooth lighting. */
	int front(final int direction, final int x, final int y, final int z) {
		int[] normal = NORMALS[direction];
		return this.flat(x + normal[0], y + normal[1], z + normal[2]);
	}

	/** Brightness of the four corners of a block face, one byte each. For 1-block cells; coarser ones are shaded by LodMesher. */
	int smooth(final int direction, final int x, final int y, final int z) {
		int[] normal = NORMALS[direction];
		int frontX = x + normal[0];
		int frontY = y + normal[1];
		int frontZ = z + normal[2];
		int result = 0;
		for (int i = 0; i < 4; i++) {
			int[] corner = CORNERS[direction][i];
			int sideX = corner[0] * 2 - 1;
			int sideY = corner[1] * 2 - 1;
			int sideZ = corner[2] * 2 - 1;
			int front = this.cell(frontX, frontY, frontZ);
			int first = normal[0] == 0 ? this.cell(frontX + sideX, frontY, frontZ) : this.cell(frontX, frontY + sideY, frontZ);
			int second = normal[2] == 0 ? this.cell(frontX, frontY, frontZ + sideZ) : this.cell(frontX, frontY + sideY, frontZ);
			int diagonal = this.kinds[first] == OPAQUE && this.kinds[second] == OPAQUE
				? first
				: this.cell(normal[0] == 0 ? frontX + sideX : frontX, normal[1] == 0 ? frontY + sideY : frontY, normal[2] == 0 ? frontZ + sideZ : frontZ);
			result |= this.round(this.corner(front, first, second, diagonal)) << 8 * i;
		}
		return result;
	}

	/** LODs start where blocks are a few pixels wide, so few distinct values will do and far more faces merge. */
	private int round(final int brightness) {
		return (brightness + 7) / 15 * 15;
	}

	private int corner(final int a, final int b, final int c, final int d) {
		int solid = this.solid(a) + this.solid(b) + this.solid(c) + this.solid(d);
		float shade = 1.0F - 0.2F * solid;
		// Solid blocks have no light of their own and take the darkest lit one, as vanilla does.
		int lowest = FULL + 1;
		for (int i = 0; i < 4; i++) {
			int level = this.light[i == 0 ? a : i == 1 ? b : i == 2 ? c : d];
			lowest = level > 0 ? Math.min(lowest, level) : lowest;
		}
		lowest = lowest > FULL ? 0 : lowest;
		int total = Math.max(this.light[a], lowest) + Math.max(this.light[b], lowest) + Math.max(this.light[c], lowest) + Math.max(this.light[d], lowest);
		return Math.round(shade * BRIGHTNESS[total] * 255.0F);
	}

	private int solid(final int cell) {
		return this.kinds[cell] == OPAQUE || this.kinds[cell] == LEAVES ? 1 : 0;
	}
}
