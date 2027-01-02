package varmax.speedgen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.world.level.ChunkPos;

/**
 * Which of two neighbouring chunks gets its trees first. A tree can block those of the next chunk, so the same seed grows different forests depending on who walks in from where.
 * Here a pattern of 2 by 2 chunks decides, for real chunks and LODs alike, and both end up with the same trees. Any order is one vanilla could have had too.
 * Also runs on dedicated servers, so nothing here may touch the client. shortcut: chunks further apart than one never affect each other's trees in vanilla, upgrade if a mod's giant trees differ.
 */
public final class DecorationOrder {
	/** How many chunks away from a chunk others can be that have to go first, one through the other. */
	public static final int REACH = 3;
	/** By the rank of a chunk, as distances from it. */
	private static final List<Needs> ALONE = IntStream.range(0, 4).mapToObj(rank -> needs(rank, 0)).toList();
	private static final List<Needs> WITH_NEIGHBOURS = IntStream.range(0, 4).mapToObj(rank -> needs(rank, 1)).toList();

	/** The chunks to decorate, in this order, and the chunks those need land from. */
	public record Needs(List<ChunkPos> decorated, List<ChunkPos> built) {
	}

	private DecorationOrder() {
	}

	/** Chunks with a lower rank go before their neighbours with a higher one. */
	static int rank(final int chunkX, final int chunkZ) {
		return chunkX & 1 | (chunkZ & 1) << 1;
	}

	private static Needs needs(final int rank, final int around) {
		int middleX = rank & 1;
		int middleZ = rank >> 1;
		Set<ChunkPos> result = new LinkedHashSet<>();
		Deque<ChunkPos> open = new ArrayDeque<>(ChunkPos.rangeClosed(new ChunkPos(middleX, middleZ), around).toList());
		while (!open.isEmpty()) {
			ChunkPos chunk = open.remove();
			if (result.add(chunk)) {
				ChunkPos.rangeClosed(chunk, 1).filter(other -> rank(other.x(), other.z()) < rank(chunk.x(), chunk.z())).forEach(open::add);
			}
		}
		List<ChunkPos> decorated = result.stream().sorted(Comparator.comparingInt(chunk -> rank(chunk.x(), chunk.z()))).map(chunk -> new ChunkPos(chunk.x() - middleX, chunk.z() - middleZ)).toList();
		return new Needs(decorated, decorated.stream().flatMap(chunk -> ChunkPos.rangeClosed(chunk, 1)).distinct().toList());
	}

	/** What has to happen before the features of a chunk, and of its neighbours if they count too, are placed. */
	public static Needs needs(final ChunkPos chunk, final boolean neighbours) {
		return (neighbours ? WITH_NEIGHBOURS : ALONE).get(rank(chunk.x(), chunk.z()));
	}

	/** All chunks of an area so that each comes after those it depends on, from west to east: nothing changes west of {@link #finished} any more. */
	static List<ChunkPos> sweep(final int minX, final int minZ, final int maxX, final int maxZ) {
		List<ChunkPos> result = new ArrayList<>(ChunkPos.rangeClosed(new ChunkPos(minX, minZ), new ChunkPos(maxX, maxZ)).toList());
		result.sort(Comparator.comparingInt((ChunkPos chunk) -> chunk.x() + rank(chunk.x(), chunk.z())).thenComparingInt(chunk -> rank(chunk.x(), chunk.z())).thenComparingInt(ChunkPos::z));
		return result;
	}

	/** The first block column that a chunk of {@link #sweep} or a later one may still change. */
	static int finished(final ChunkPos next) {
		return (next.x() + rank(next.x(), next.z()) - REACH - 1) * 16;
	}
}
