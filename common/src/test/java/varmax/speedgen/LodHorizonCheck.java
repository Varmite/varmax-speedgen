package varmax.speedgen;

import java.util.Random;

/** Looks along random lines at everything the horizon calls hidden: solid ground must be in the way of each. */
final class LodHorizonCheck {
	private static final int COUNT = 48;
	private static final int SIZE = 16;

	public static void main(final String[] args) {
		Random random = new Random(1L);
		LodHorizon horizon = new LodHorizon();
		int hidden = 0;
		for (int round = 0; round < 60; round++) {
			float[] tops = new float[COUNT * COUNT];
			double slopeX = random.nextDouble() * 0.4;
			double slopeZ = random.nextDouble() * 0.4;
			for (int i = 0; i < tops.length; i++) {
				tops[i] = (float)(40.0 * Math.sin(i / COUNT * slopeX) * Math.cos(i % COUNT * slopeZ) + random.nextDouble() * 10.0);
			}
			float eyeX = random.nextFloat() * COUNT * SIZE;
			float eyeZ = random.nextFloat() * COUNT * SIZE;
			float eye = tops[(int)(eyeX / SIZE) * COUNT + (int)(eyeZ / SIZE)] + 1.0F + random.nextFloat() * 30.0F;
			horizon.clear();
			float[] targets = new float[tops.length];
			for (int i = 0; i < tops.length; i++) {
				float x = i / COUNT * SIZE - eyeX;
				float z = i % COUNT * SIZE - eyeZ;
				targets[i] = tops[i] + random.nextFloat() * 12.0F;
				if (LodHorizon.nearest(x, z, SIZE) > 0.0F) {
					horizon.addTarget(i, x, z, SIZE, targets[i] - eye);
					horizon.addGround(x, z, SIZE, tops[i] - eye);
				}
			}
			int[] found = new int[1];
			horizon.findHidden(i -> {
				found[0]++;
				for (int line = 0; line < 40; line++) {
					double x = i / COUNT * SIZE + random.nextDouble() * SIZE;
					double z = i % COUNT * SIZE + random.nextDouble() * SIZE;
					if (!blocked(tops, eyeX, eye, eyeZ, x, targets[i], z)) {
						throw new AssertionError("Box %d can be seen from %f %f %f".formatted(i, eyeX, eye, eyeZ));
					}
				}
			});
			hidden += found[0];
		}
		System.out.println("horizon: " + hidden + " of " + 60 * COUNT * COUNT + " boxes hidden, none in sight");
		if (hidden < 60 * COUNT * COUNT / 10) {
			throw new AssertionError("The horizon hides too little");
		}
	}

	private static boolean blocked(final float[] tops, final double eyeX, final double eyeY, final double eyeZ, final double x, final double y, final double z) {
		int steps = 4000;
		for (int i = 0; i < steps; i++) {
			double part = (double)i / steps;
			int squareX = (int)((eyeX + (x - eyeX) * part) / SIZE);
			int squareZ = (int)((eyeZ + (z - eyeZ) * part) / SIZE);
			if (eyeY + (y - eyeY) * part < tops[squareX * COUNT + squareZ]) {
				return true;
			}
		}
		return false;
	}
}
