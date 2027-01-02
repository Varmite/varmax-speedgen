package varmax.speedgen;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PathBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;
import org.jspecify.annotations.Nullable;

/** Just enough of a level for features and structures: LOD columns below, and the blocks they place above. One per tile, one thread. */
final class TreeLevel implements WorldGenLevel {
	final Long2ObjectOpenHashMap<BlockState> blocks = new Long2ObjectOpenHashMap<>();
	/** Those of them that belong to structures. */
	final LongOpenHashSet built = new LongOpenHashSet();
	/** Set while structures are placed: unlike features, they also replace the ground itself. */
	boolean building;
	/** Set while features such as ice spikes are placed, which count as built. */
	boolean landmark;
	/** Set while lava pools, boulders and icebergs are placed, which may dig into the ground. */
	boolean groundwork;
	/** Whether the current tree has vines, some of which fall off again, or grew into one half of a tall plant. */
	boolean fragile;
	/** What was placed in the ground, such as the air and lava of pools until digging reaches them. Not drawn, but later features look at it. */
	private final Long2ObjectOpenHashMap<BlockState> buried = new Long2ObjectOpenHashMap<>();
	/** The chunk whose features are placed, which can only reach the chunks around it; null for no limit. */
	@Nullable ChunkPos center;
	/** Same as that chunk's own in WorldGenRegion. */
	@Nullable RandomSource random;
	/** The layers of soil and rock under the surface. */
	private final @Nullable Underground underground;
	/** The ground before any lava pools were dug, where there are some. */
	private final Int2IntOpenHashMap undug = new Int2IntOpenHashMap();
	private final int[] ground;
	/** Exclusive top of the fluid on each cell, or NO_GROUND. */
	private final int[] water;
	private final BlockState[] surface;
	private final int size;
	private final int minX;
	private final int minZ;
	/** Cell size of the tile this is for; the land here is in blocks. */
	private final int step;
	/** Patches whose land is known, or null if all of it is from the start. */
	private final boolean @Nullable [] ready;
	/** About how high the land reaches. */
	int highestGround;
	/** Columns whose top block is no longer the one the land came with. */
	private final IntOpenHashSet reshaped = new IntOpenHashSet();
	private final int seaLevel;
	private final BlockState fluid;
	private final BiomeResolver biomes;
	private final long seed;
	private final @Nullable LodSource source;
	private final DimensionType dimension;
	/** Highest block placed per block column that counts for each of LIVE, as vanilla keeps them while features run. */
	private final short[][] placed;
	private @Nullable ChunkAccess scratch;
	private int scratchX;
	private int scratchZ;
	/** The last block placed that has more data, such as a chest or bee nest. */
	private @Nullable BlockPos entityPos;
	private @Nullable BlockState entityState;

	/** Side of the squares of land that are filled in at once. */
	static final int PATCH = 64;
	private static final int BLOB_DEPTH = 16;
	private static final int TALLEST_TREE = 48;
	private static final short NOTHING = Short.MIN_VALUE;
	private static final Heightmap.Types[] LIVE = {Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES};

	interface Underground {
		/** The block at or below the top one of a column. Null for plain rock. */
		@Nullable BlockState get(int column, int y);

		/** Fills in the land of one patch. */
		default void prepare(final int patchX, final int patchZ) {
		}
	}

	TreeLevel(
		final int[] ground, final int[] water, final BlockState[] surface, final int size, final int minX, final int minZ, final int step, final int seaLevel, final BlockState fluid,
		final BiomeResolver biomes, final @Nullable Underground underground, final boolean known, final long seed, final @Nullable LodSource source, final DimensionType dimension
	) {
		this.ground = ground;
		this.water = water;
		this.surface = surface;
		this.size = size;
		this.minX = minX;
		this.minZ = minZ;
		this.step = step;
		this.seaLevel = seaLevel;
		this.fluid = fluid;
		this.biomes = biomes;
		this.seed = seed;
		this.source = source;
		this.dimension = dimension;
		this.underground = underground;
		this.ready = known ? null : new boolean[Mth.square(size / PATCH)];
		this.placed = new short[LIVE.length][size * size];
		for (short[] heights : this.placed) {
			Arrays.fill(heights, NOTHING);
		}
	}

	private int cell(final int x, final int z) {
		int column = Math.clamp(x - this.minX, 0, this.size - 1);
		int row = Math.clamp(z - this.minZ, 0, this.size - 1);
		if (this.ready != null) {
			int patch = column / PATCH * (this.size / PATCH) + row / PATCH;
			if (!this.ready[patch]) {
				this.ready[patch] = true;
				this.underground.prepare(column / PATCH, row / PATCH);
			}
		}
		return column * this.size + row;
	}

	/** Those on this land, in the order their features are placed. */
	List<ChunkPos> chunks() {
		return DecorationOrder.sweep(this.minX >> 4, this.minZ >> 4, this.minX + this.size - 1 >> 4, this.minZ + this.size - 1 >> 4);
	}

	private int column(final int x, final int z) {
		int column = x - this.minX;
		int row = z - this.minZ;
		return column < 0 || row < 0 || column >= this.size || row >= this.size ? -1 : column * this.size + row;
	}

	private @Nullable BlockState surface(final int cell) {
		return this.surface[cell] == null && this.underground != null ? this.underground.get(cell, this.ground[cell]) : this.surface[cell];
	}

	@Override
	public BlockState getBlockState(final BlockPos pos) {
		int cell = this.cell(pos.getX(), pos.getZ());
		int top = this.ground[cell];
		if (top == LodSampler.NO_GROUND || pos.getY() > top) {
			BlockState state = this.blocks.get(pos.asLong());
			return state != null ? state : top != LodSampler.NO_GROUND && pos.getY() < this.water[cell] ? this.fluid : Blocks.AIR.defaultBlockState();
		}
		BlockState state = this.buried.get(pos.asLong());
		if (state == null) {
			state = pos.getY() == top ? this.surface(cell) : this.underground != null ? this.underground.get(cell, pos.getY()) : null;
		}
		return state == null ? Blocks.STONE.defaultBlockState() : state;
	}

	@Override
	public boolean setBlock(final BlockPos pos, final BlockState state, final @Block.UpdateFlags int updateFlags, final int updateLimit) {
		if (!this.ensureCanWrite(pos)) {
			return false;
		}
		if (state.is(Blocks.BARRIER)) {
			// Templates put one where a chest or the like comes next.
			return true;
		}
		BlockState old = this.blocks.get(pos.asLong());
		this.fragile |= state.getBlock() instanceof VineBlock || old != null && old.getBlock() != state.getBlock() && (old.getBlock() instanceof DoublePlantBlock || old.getBlock() instanceof VineBlock);
		if (state.hasBlockEntity()) {
			this.entityPos = pos.immutable();
			this.entityState = state;
		}
		int cell = this.cell(pos.getX(), pos.getZ());
		if (this.ground[cell] != LodSampler.NO_GROUND && pos.getY() <= this.ground[cell]) {
			boolean pool = this.groundwork && (state.is(Blocks.CAVE_AIR) || state.getBlock() instanceof LiquidBlock);
			// Village paths, farmland and floors, and gravel, clay and podzol: the ground takes on their look.
			if (pos.getY() == this.ground[cell] && this.column(pos.getX(), pos.getZ()) >= 0 && coversGround(state)) {
				this.reshaped.add(cell);
				// Snow on top is drawn by the mesher.
				this.surface[cell] = state.hasProperty(BlockStateProperties.SNOWY) ? state.setValue(BlockStateProperties.SNOWY, false) : state;
				this.buried.remove(pos.asLong());
			} else {
				this.buried.put(pos.asLong(), state);
				if (pool) {
					this.dig(cell, pos.getX(), pos.getZ());
				}
			}
			return true;
		}
		if (state.isAir() || state == this.fluid && pos.getY() < this.water[cell]) {
			this.blocks.remove(pos.asLong());
			this.built.remove(pos.asLong());
			this.updateHeights(pos, state);
			return true;
		}
		this.blocks.put(pos.asLong(), state);
		// Coarse icebergs are not, so that they join the ones the surface rules make.
		if (this.building || this.landmark || this.groundwork && !(this.step == LodTrees.MAX_STEP && (state.is(BlockTags.ICE) || state.is(Blocks.SNOW_BLOCK)))) {
			this.built.add(pos.asLong());
		} else {
			this.built.remove(pos.asLong());
		}
		this.updateHeights(pos, state);
		return true;
	}

	@Override
	public boolean ensureCanWrite(final BlockPos pos) {
		return this.center == null || this.center.getChessboardDistance(pos.getX() >> 4, pos.getZ() >> 4) <= 1;
	}

	/** As in Heightmap.update. */
	private void updateHeights(final BlockPos pos, final BlockState state) {
		int column = this.column(pos.getX(), pos.getZ());
		for (int i = 0; column >= 0 && i < LIVE.length; i++) {
			short[] heights = this.placed[i];
			if (LIVE[i].isOpaque().test(state)) {
				heights[column] = (short)Math.max(heights[column], pos.getY());
			} else if (heights[column] == pos.getY()) {
				int ground = this.ground[this.cell(pos.getX(), pos.getZ())];
				int y = pos.getY() - 1;
				BlockState below = null;
				while (y > ground && y >= this.getMinY() && ((below = this.blocks.get(BlockPos.asLong(pos.getX(), y, pos.getZ()))) == null || !LIVE[i].isOpaque().test(below))) {
					y--;
				}
				heights[column] = y > ground && y >= this.getMinY() ? (short)y : NOTHING;
			}
		}
	}

	/** Whether a biome can have snow anywhere on this land, by the lowest temperature of Biome.getHeightAdjustedTemperature. */
	boolean mayFreeze(final Biome biome) {
		int highest = this.highestGround + TALLEST_TREE;
		return biome.hasPrecipitation() && biome.getBaseTemperature() - Math.max(0, highest + 8 - this.seaLevel - 17) * 0.05F / 40.0F < 0.15F;
	}

	/** Copies what features did to the top of a block column to a cell of a coarse tile. */
	void copyTop(final int x, final int z, final int index, final int[] ground, final BlockState[] surface) {
		// Not cell(), which would fill in land that nothing grew on.
		int cell = this.column(x, z);
		if (cell >= 0 && this.reshaped.contains(cell)) {
			BlockState top = this.surface(cell);
			// Not the bit of dirt under each trunk.
			if (this.undug.containsKey(cell) || top != null && !top.is(Blocks.DIRT)) {
				ground[index] = this.ground[cell];
				surface[index] = top;
			}
		}
	}

	int groundAt(final int x, final int z) {
		return this.ground[this.cell(x, z)];
	}

	/** Lowers the ground while its highest block is air. shortcut: land that hangs over a pool stays filled, upgrade if pools in slopes look too small. */
	private void dig(final int cell, final int x, final int z) {
		BlockState top = this.buried.get(BlockPos.asLong(x, this.ground[cell], z));
		BlockState before = top != null && top.isAir() ? this.surface(cell) : null;
		if (top != null && top.isAir()) {
			this.undug.putIfAbsent(cell, this.ground[cell]);
		}
		while (top != null && top.isAir()) {
			this.ground[cell]--;
			this.reshaped.add(cell);
			top = this.buried.get(BlockPos.asLong(x, this.ground[cell], z));
			this.surface[cell] = top != null ? top : before != null && before.is(Blocks.GRASS_BLOCK) ? Blocks.DIRT.defaultBlockState() : before;
		}
	}

	private static boolean coversGround(final BlockState state) {
		return state.getBlock() instanceof LiquidBlock || state.getBlock() instanceof PathBlock || state.getBlock() instanceof FarmlandBlock
			|| state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
	}

	@Override
	public int getHeight(final Heightmap.Types type, final int x, final int z) {
		int cell = this.cell(x, z);
		// The WG height maps are frozen before features run.
		boolean frozen = type == Heightmap.Types.OCEAN_FLOOR_WG || type == Heightmap.Types.WORLD_SURFACE_WG;
		int top = frozen ? this.undug.getOrDefault(cell, this.ground[cell]) : this.ground[cell];
		boolean floor = type == Heightmap.Types.OCEAN_FLOOR || type == Heightmap.Types.OCEAN_FLOOR_WG;
		if (this.water[cell] > top && !floor) {
			top = this.water[cell] - 1;
		}
		int column = this.column(x, z);
		if (column < 0 && this.building) {
			// Structures level themselves by all the land under them, which can lie outside this area.
			// The generator treats every type but WORLD_SURFACE as the floor below water.
			Heightmap.Types closest = floor ? type : Heightmap.Types.WORLD_SURFACE_WG;
			return this.source().generator().getFirstFreeHeight(x, z, closest, this, this.source().structureState().randomState());
		}
		if (column >= 0 && !frozen) {
			short highest = this.placed[Arrays.asList(LIVE).indexOf(type)][column];
			top = highest == NOTHING ? top : Math.max(top, highest);
		}
		return top == LodSampler.NO_GROUND ? this.getMinY() : top + 1;
	}

	@Override
	public Holder<Biome> getBiome(final int x, final int y, final int z) {
		return this.biomes.getBiome(x, y, z);
	}

	@Override
	public Holder<Biome> getUncachedBiome(final int x, final int y, final int z) {
		return this.biomes.getBiome(x, y, z);
	}

	@Override
	public FluidState getFluidState(final BlockPos pos) {
		return this.getBlockState(pos).getFluidState();
	}

	@Override
	public boolean isStateAtPosition(final BlockPos pos, final Predicate<BlockState> predicate) {
		return predicate.test(this.getBlockState(pos));
	}

	@Override
	public boolean isFluidAtPosition(final BlockPos pos, final Predicate<FluidState> predicate) {
		return predicate.test(this.getFluidState(pos));
	}

	@Override
	public boolean removeBlock(final BlockPos pos, final boolean movedByPiston) {
		return this.setBlock(pos, Blocks.AIR.defaultBlockState(), 3, 0);
	}

	@Override
	public boolean destroyBlock(final BlockPos pos, final boolean dropResources, final @Nullable Entity breaker, final int updateLimit) {
		return this.setBlock(pos, Blocks.AIR.defaultBlockState(), 3, 0);
	}

	@Override
	public long getSeed() {
		return this.seed;
	}

	@Override
	public int getSeaLevel() {
		return this.seaLevel;
	}

	@Override
	public DimensionType dimensionType() {
		return this.dimension;
	}

	@Override
	public RegistryAccess registryAccess() {
		return this.source().registries();
	}

	@Override
	public boolean hasChunk(final int chunkX, final int chunkZ) {
		return true;
	}

	@Override
	public long getGameTime() {
		return 0L;
	}

	@Override
	public long nextSubTickCount() {
		return 0L;
	}

	@Override
	public LevelTickAccess<Block> getBlockTicks() {
		return BlackholeTickAccess.emptyLevelList();
	}

	@Override
	public LevelTickAccess<Fluid> getFluidTicks() {
		return BlackholeTickAccess.emptyLevelList();
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return LevelLightEngine.EMPTY;
	}

	@Override
	public FeatureFlagSet enabledFeatures() {
		return FeatureFlags.REGISTRY.allFlags();
	}

	@Override
	public RandomSource getRandom() {
		return this.random != null ? this.random : RandomSource.create(this.seed);
	}

	/** Filling chests and bee nests uses up random numbers, which decide where the next tree goes. */
	@Override
	public @Nullable BlockEntity getBlockEntity(final BlockPos pos) {
		return pos.equals(this.entityPos) ? ((EntityBlock)this.entityState.getBlock()).newBlockEntity(pos, this.entityState) : null;
	}

	@Override
	public @Nullable MinecraftServer getServer() {
		return null;
	}

	@Override
	public boolean isClientSide() {
		return false;
	}

	@Override
	public int getSkyDarken() {
		return 0;
	}

	@Override
	public List<Entity> getEntities(final @Nullable Entity except, final AABB bounds, final Predicate<? super Entity> selector) {
		return List.of();
	}

	@Override
	public <T extends Entity> List<T> getEntities(final EntityTypeTest<Entity, T> type, final AABB bounds, final Predicate<? super T> selector) {
		return List.of();
	}

	@Override
	public List<? extends Player> players() {
		return List.of();
	}

	@Override
	public void playSound(final @Nullable Entity except, final BlockPos pos, final SoundEvent sound, final SoundSource source, final float volume, final float pitch) {
	}

	@Override
	public void addParticle(final ParticleOptions particle, final double x, final double y, final double z, final double xd, final double yd, final double zd) {
	}

	@Override
	public void levelEvent(final @Nullable Entity source, final int type, final BlockPos pos, final int data) {
	}

	@Override
	public void gameEvent(final Holder<GameEvent> gameEvent, final Vec3 position, final GameEvent.Context context) {
	}

	@Override
	public ChunkAccess getChunk(final int chunkX, final int chunkZ, final ChunkStatus status, final boolean loadOrGenerate) {
		// Features only leave notes for later generation steps here, which LODs do not have.
		if (this.scratch == null) {
			this.scratch = new ProtoChunk(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY, this, PalettedContainerFactory.create(this.registryAccess()), null) {
				@Override
				public LevelChunkSection getSection(final int index) {
					return new Window(super.getSection(index), TreeLevel.this.scratchX << 4, TreeLevel.this.getSectionYFromSectionIndex(index) << 4, TreeLevel.this.scratchZ << 4);
				}
			};
		}
		this.scratchX = chunkX;
		this.scratchZ = chunkZ;
		return this.scratch;
	}

	@Override
	public ChunkSource getChunkSource() {
		throw unsupported();
	}

	private LodSource source() {
		if (this.source == null) {
			throw unsupported();
		}
		return this.source;
	}

	StructureTemplateManager templates() {
		return this.source().templates();
	}

	ChunkGenerator generator() {
		return this.source().generator();
	}

	/** Null on someone else's server. Vanilla only passes it on to mobs, which are never made, or is patched by a mixin. */
	@Override
	public @Nullable ServerLevel getLevel() {
		return this.source().level();
	}

	@Override
	public LevelData getLevelData() {
		return this.getLevel().getLevelData();
	}

	@Override
	public DifficultyInstance getCurrentDifficultyAt(final BlockPos pos) {
		// Only for mobs of structures, which are never spawned.
		return new DifficultyInstance(Difficulty.PEACEFUL, 0L, 0L, 0.0F);
	}

	@Override
	public WorldBorder getWorldBorder() {
		throw unsupported();
	}

	@Override
	public EnvironmentAttributeReader environmentAttributes() {
		return this.getLevel() != null ? this.getLevel().environmentAttributes() : EnvironmentAttributeSystem.builder().addConstantLayer(this.dimension.attributes()).build();
	}

	private static UnsupportedOperationException unsupported() {
		return new UnsupportedOperationException("Not available while building LODs");
	}

	/** Blobs of gravel and dirt go straight into chunk sections; this passes them on. */
	private final class Window extends LevelChunkSection {
		private final int minX;
		private final int minY;
		private final int minZ;

		Window(final LevelChunkSection empty, final int minX, final int minY, final int minZ) {
			super(empty.getStates(), empty.getBiomes());
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
		}

		@Override
		public BlockState getBlockState(final int x, final int y, final int z) {
			BlockPos pos = new BlockPos(this.minX + x, this.minY + y, this.minZ + z);
			// shortcut: blobs further down are left out, upgrade if something that grows in deep caves is missed.
			return TreeLevel.this.ground[TreeLevel.this.cell(pos.getX(), pos.getZ())] - pos.getY() > BLOB_DEPTH ? Blocks.AIR.defaultBlockState() : TreeLevel.this.getBlockState(pos);
		}

		@Override
		public BlockState setBlockState(final int x, final int y, final int z, final BlockState state, final boolean checkThreading) {
			BlockPos pos = new BlockPos(this.minX + x, this.minY + y, this.minZ + z);
			BlockState old = TreeLevel.this.getBlockState(pos);
			TreeLevel.this.setBlock(pos, state, 0, 0);
			return old;
		}

		@Override
		public void acquire() {
		}

		@Override
		public void release() {
		}
	}
}
