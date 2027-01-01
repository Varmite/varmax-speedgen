package varmax.speedgen;

import java.util.Arrays;

/**
 * Finds land behind nearer land: in every direction it remembers how steeply solid ground already rises, ring by ring outward from the camera.
 * Boxes are squares seen from above, relative to the camera, that must not contain it. Slopes are height by horizontal distance.
 */
final class LodHorizon {
	private static final int DIRECTIONS = 2048;
	private static final int RINGS_PER_DOUBLING = 8;
	private static final int RINGS = 32 * RINGS_PER_DOUBLING;
	/** View bobbing moves the eye a little, and water is drawn a bit lower than its block. */
	private static final float MARGIN = 1.0F;

	private final float[] steepest = new float[DIRECTIONS];
	/** Boxes by ring as linked lists: grounds by the ring they end in, targets by the one they start in. */
	private final int[] grounds = new int[RINGS];
	private final int[] targets = new int[RINGS];
	private int[] next = new int[4096];
	private int[] ids = new int[4096];
	private float[] boxes = new float[4 * 4096];
	private int count;

	interface Hidden {
		void accept(int id);
	}

	void clear() {
		Arrays.fill(this.steepest, Float.NEGATIVE_INFINITY);
		Arrays.fill(this.grounds, -1);
		Arrays.fill(this.targets, -1);
		this.count = 0;
	}

	/** Everything in the box up to {@code top} is solid. */
	void addGround(final float x, final float z, final float size, final float top) {
		this.add(this.grounds, ring(farthest(x, z, size)), 0, x, z, size, top - MARGIN);
	}

	/** Something that is nowhere higher than {@code top}. */
	void addTarget(final int id, final float x, final float z, final float size, final float top) {
		this.add(this.targets, ring(nearest(x, z, size)), id, x, z, size, top);
	}

	private void add(final int[] lists, final int ring, final int id, final float x, final float z, final float size, final float top) {
		if (this.count == this.ids.length) {
			this.next = Arrays.copyOf(this.next, this.count * 2);
			this.ids = Arrays.copyOf(this.ids, this.count * 2);
			this.boxes = Arrays.copyOf(this.boxes, this.count * 8);
		}
		int entry = this.count++;
		this.ids[entry] = id;
		this.boxes[entry * 4] = x;
		this.boxes[entry * 4 + 1] = z;
		this.boxes[entry * 4 + 2] = size;
		this.boxes[entry * 4 + 3] = top;
		this.next[entry] = lists[ring];
		lists[ring] = entry;
	}

	void findHidden(final Hidden hidden) {
		for (int ring = 0; ring < RINGS; ring++) {
			// Ground that ends in this ring may not be in front of targets that start in it.
			for (int entry = this.targets[ring]; entry >= 0; entry = this.next[entry]) {
				if (this.visit(entry, false)) {
					hidden.accept(this.ids[entry]);
				}
			}
			for (int entry = this.grounds[ring]; entry >= 0; entry = this.next[entry]) {
				this.visit(entry, true);
			}
		}
	}

	/** Raises the horizon by a box of ground, or tells whether a target is below it everywhere. */
	private boolean visit(final int entry, final boolean ground) {
		float x = this.boxes[entry * 4];
		float z = this.boxes[entry * 4 + 1];
		float size = this.boxes[entry * 4 + 2];
		float top = this.boxes[entry * 4 + 3];
		float first = direction(x, z);
		float from = 0.0F;
		float to = 0.0F;
		for (int corner = 1; corner < 4; corner++) {
			float turn = direction(x + (corner & 1) * size, z + (corner >> 1) * size) - first;
			turn = turn > DIRECTIONS / 2 ? turn - DIRECTIONS : turn < -DIRECTIONS / 2 ? turn + DIRECTIONS : turn;
			from = Math.min(from, turn);
			to = Math.max(to, turn);
		}
		int start = (int)Math.floor(first + from);
		int end = (int)Math.floor(first + to);
		if (ground) {
			float slope = top / (top > 0.0F ? farthest(x, z, size) : nearest(x, z, size));
			// Only directions that it fills from side to side.
			for (int i = start + 1; i < end; i++) {
				this.steepest[i & DIRECTIONS - 1] = Math.max(this.steepest[i & DIRECTIONS - 1], slope);
			}
			return false;
		}
		float slope = top / (top > 0.0F ? nearest(x, z, size) : farthest(x, z, size));
		for (int i = start; i <= end; i++) {
			if (this.steepest[i & DIRECTIONS - 1] < slope) {
				return false;
			}
		}
		return true;
	}

	/** Grows with the angle like atan2, but is much faster. */
	private static float direction(final float x, final float z) {
		float part = x / (Math.abs(x) + Math.abs(z));
		return (z >= 0.0F ? 1.0F - part : 3.0F + part) * (DIRECTIONS / 4);
	}

	static float nearest(final float x, final float z, final float size) {
		float dx = Math.max(0.0F, Math.max(x, -x - size));
		float dz = Math.max(0.0F, Math.max(z, -z - size));
		return (float)Math.sqrt(dx * dx + dz * dz);
	}

	private static float farthest(final float x, final float z, final float size) {
		float dx = Math.max(-x, x + size);
		float dz = Math.max(-z, z + size);
		return (float)Math.sqrt(dx * dx + dz * dz);
	}

	private static int ring(final float distance) {
		// The exponent and the first bits after it, which is a logarithm that is straight within each doubling.
		return Math.min((Float.floatToRawIntBits(Math.max(1.0F, distance)) >> 20) - (127 << 3), RINGS - 1);
	}
}
