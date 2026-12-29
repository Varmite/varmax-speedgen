package varmax.speedgen;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

/** Covers the whole world with a quadtree of tiles whose cells double in size with distance. Render thread only, except {@link Job}. */
public final class LodRenderer {
	public static final LodRenderer INSTANCE = new LodRenderer();
	public static final float FAR_PLANE = 1.0E8F;
	private static final Logger LOGGER = LogUtils.getLogger();
	/** Level 0 has 1-block cells; the four tiles of the top level span the full 60 million block world. */
	private static final int TOP_LEVEL = 19;
	private static final int WORLD_LIMIT = 30_000_000;
	private static final int MASK_CHUNKS = 128;
	private static final int MASK_BYTES = MASK_CHUNKS * MASK_CHUNKS;
	private static final int UPLOADS_PER_FRAME = 4;
	private static final int UNUSED_FRAMES = 600;
	private static final int UNTOUCHED = 0;
	private static final int PARTLY = 1;
	private static final int GONE = 2;
	/** Higher values follow finished land more closely, but less evenly. */
	private static final double REVEAL_SPEED = 2.0;
	private static final int COVERED = Integer.MAX_VALUE;
	/** Levels a stand-in may differ from the detail it replaces while a world opens, so it never shows as giant cubes. */
	private static final int MAX_FALLBACK = 2;

	/** The field of view has to be this much narrower than the setting to count as zooming; sprinting and bows change it all the time. */
	private static final double MIN_ZOOM = 1.3;
	/** Longest fade while zoomed in, in tenths of a second. */
	private static final int ZOOM_FADE = 2;
	/** Land further away than this stays as it is while zoomed in: haze hides most of it, and there is far too much. */
	private static final double ZOOM_REACH = 10_000.0;
	/** Zoomed land can do with cells a little wider than the quality setting, as it has to be built while the player waits. */
	private static final double ZOOM_QUALITY = 0.7;

	private static final RenderPipeline PIPELINE = pipeline("lod").withColorTargetState(ColorTargetState.DEFAULT).build();
	private static final RenderPipeline SOLID_PIPELINE = pipeline("lod_solid").withShaderDefine("SOLID").withColorTargetState(ColorTargetState.DEFAULT).build();
	private static final RenderPipeline PLANT_PIPELINE = pipeline("lod_plants").withShaderDefine("PLANTS").withCull(false).withColorTargetState(ColorTargetState.DEFAULT).build();
	private static final RenderPipeline SOLID_PLANT_PIPELINE = pipeline("lod_solid_plants").withShaderDefine("SOLID").withShaderDefine("PLANTS").withCull(false).withColorTargetState(ColorTargetState.DEFAULT).build();
	private static final RenderPipeline TRANSLUCENT_PIPELINE = pipeline("lod_translucent")
		.withShaderDefine("TRANSLUCENT")
		.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
		.build();
	private static final RenderPipeline SOLID_TRANSLUCENT_PIPELINE = pipeline("lod_solid_translucent")
		.withShaderDefine("SOLID")
		.withShaderDefine("TRANSLUCENT")
		.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
		.build();

	private static RenderPipeline.Builder pipeline(final String name) {
		return RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("varmax_speedgen", "pipeline/" + name))
			.withVertexShader(Identifier.fromNamespaceAndPath("varmax_speedgen", "core/lod"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("varmax_speedgen", "core/lod"))
			.withBindGroupLayout(BindGroupLayouts.FOG)
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
			.withBindGroupLayout(
				BindGroupLayout.builder()
					.withUniform("LodQuads", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT)
					.withUniform("LodMaterials", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT)
					.withUniform("LodMask", UniformType.UNIFORM_BUFFER)
					.build()
			)
			.withPrimitiveTopology(PrimitiveTopology.QUADS)
			.withDepthStencilState(DepthStencilState.DEFAULT);
	}

	private final ThreadPoolExecutor executor;
	/** What this frame should show, and what it draws: also tiles that are still fading out. */
	private final List<Shown> visible = new ArrayList<>();
	private final List<Tile> drawn = new ArrayList<>();
	private long lastFrame;
	private @Nullable World world;
	private @Nullable ClientLevel checkedLevel;
	/** The settings that decide what is inside a tile, as of the last rebuild. */
	private int builtContents;
	private @Nullable MappableRingBuffer mask;
	private @Nullable GpuBuffer materials;
	private int materialCount;
	private long[] covered = new long[MASK_CHUNKS * MASK_CHUNKS / 64];
	/** How far each of those has replaced its LODs, from 0 to 1. */
	private final float[] takeover = new float[MASK_CHUNKS * MASK_CHUNKS];
	private volatile long frame;
	/** Distance to the closest tile that is still being built. */
	private float nearestMissing;
	/** How far finished land has been shown. Never shrinks. */
	private float shown;
	/** How fast that grows, as the change of its logarithm per second. */
	private double growth;
	private float viewEnd;
	private final LodHorizon horizon = new LodHorizon();
	/** How many pixels wide one block looks from one block away. */
	private double blockPixels;
	/** The same through a spyglass or zoom mod, or 0; only land inside {@link #view} gets sharper for it. */
	private double zoomPixels;
	private FrustumIntersection view = new FrustumIntersection();
	/** The first fill of a world, which goes outward at full detail. Afterwards coarser land stands in for whatever is missing. */
	private boolean opening;
	private boolean gap;
	/** Chunks real terrain keeps covering for a while, less two at the rim so their LODs are ready when they stop. */
	private long[] hidden = new long[MASK_CHUNKS * MASK_CHUNKS / 64];

	private static final class World {
		final LodSampler sampler;
		final LodMaterials materials = new LodMaterials();
		final Map<Key, Tile> tiles = new HashMap<>();
		final Queue<Tile> finished = new ConcurrentLinkedQueue<>();
		volatile boolean closed;

		World(final LodSampler sampler) {
			this.sampler = sampler;
		}

		/** From a worker. */
		void finish(final Tile tile) {
			this.finished.add(tile);
			if (this.closed) {
				this.dropFinished();
			}
		}

		/** Nobody will upload these any more. */
		void dropFinished() {
			for (Tile tile = this.finished.poll(); tile != null; tile = this.finished.poll()) {
				if (tile.mesh != null) {
					MemoryUtil.memFree(tile.mesh.quads());
				}
			}
		}
	}

	private record Key(int level, int x, int z) {
		int step() {
			return 1 << this.level;
		}

		int size() {
			return LodSampler.CELLS * this.step();
		}

		Key child(final int index) {
			return new Key(this.level - 1, this.x * 2 + (index & 1), this.z * 2 + (index >> 1));
		}

		Key parent() {
			return new Key(this.level + 1, this.x >> 1, this.z >> 1);
		}

		/** Which quarter of its parent this is. */
		int index() {
			return this.x & 1 | (this.z & 1) << 1;
		}

		int originX() {
			return this.x * this.size();
		}

		int originZ() {
			return this.z * this.size();
		}
	}

	/** A tile to draw, except the quarters whose bits are set: finer tiles cover those. */
	private record Shown(Tile tile, int covered) {
	}

	private static final class Tile {
		final Key key;
		volatile long lastUsed;
		volatile boolean queued;
		boolean ready;
		LodMesher.@Nullable Mesh mesh;
		@Nullable GpuBuffer buffer;
		/** Quarters to show, one bit each, the same a frame earlier, and how far each has faded in. */
		int quarters;
		int previous;
		final float[] fade = new float[4];
		/** Parts to draw this frame, one bit each, and which of them real chunks or a fade take pixels from. */
		int parts;
		int masked;

		/** Quarters that are still fading in. */
		int fadingIn() {
			int result = 0;
			for (int i = 0; i < 4; i++) {
				result |= (this.quarters >> i & 1) != 0 && this.fade[i] < 1.0F ? 1 << i : 0;
			}
			return result;
		}

		/** Whether every quarter is either fully visible or not at all. */
		boolean settled() {
			for (int i = 0; i < 4; i++) {
				if (this.fade[i] != 0.0F && (this.fade[i] != 1.0F || (this.quarters >> i & 1) == 0)) {
					return false;
				}
			}
			return true;
		}

		Tile(final Key key) {
			this.key = key;
		}
	}

	private LodRenderer() {
		int threads = LodOption.THREADS.get();
		this.executor = new ThreadPoolExecutor(threads, threads, 5L, TimeUnit.SECONDS, new PriorityBlockingQueue<>(), runnable -> {
			Thread thread = new Thread(runnable, "SpeedGen LOD");
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			return thread;
		});
		this.executor.allowCoreThreadTimeOut(true);
	}

	public boolean active() {
		return this.world != null && !this.visible.isEmpty();
	}

	/** True once every tile the camera wants has been built and uploaded. */
	public boolean complete() {
		return this.active() && !this.opening && this.world.tiles.values().stream().noneMatch(tile -> tile.queued);
	}

	/** How far land is finished; everything beyond is still in the fog. */
	public float viewEnd() {
		return this.viewEnd;
	}

	/** What is loaded and drawn, for tests. */
	public String stats() {
		long bytes = this.world.tiles.values().stream().filter(tile -> tile.buffer != null).mapToLong(tile -> (long)tile.mesh.count() * LodMesher.QUAD_BYTES).sum();
		return "%d tiles drawn, %d loaded, %d MB".formatted(this.drawn.size(), this.world.tiles.size(), bytes >> 20);
	}

	/** True if some land the camera should see has nothing to show at all. */
	public boolean gap() {
		return this.gap;
	}

	public void reset() {
		this.shown = 0.0F;
		this.growth = 0.0;
		this.viewEnd = 0.0F;
		this.opening = true;
		Arrays.fill(this.hidden, 0L);
		Arrays.fill(this.takeover, 0.0F);
		if (this.world != null) {
			this.world.tiles.values().forEach(LodRenderer::free);
			this.world.closed = true;
			this.world.dropFinished();
		}
		this.executor.getQueue().clear();
		if (this.materials != null) {
			this.materials.close();
			this.materials = null;
		}
		this.world = null;
		this.checkedLevel = null;
		this.visible.clear();
		this.drawn.clear();
	}

	/** Back to the menu, where all of it would only take up memory. */
	public void leave() {
		this.reset();
		LodRemote.forget();
	}

	private static void free(final Tile tile) {
		if (tile.buffer != null) {
			tile.buffer.close();
			tile.buffer = null;
		}
	}

	/** Chooses this frame's tiles and uploads finished ones. Must run before the render pass opens. */
	public void prepare(final CameraRenderState camera) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = LodOption.ENABLED.on() ? minecraft.level : null;
		int contents = Objects.hash(contents(), LodOption.SMOOTH_LIGHTING.get());
		this.resizePool(LodOption.THREADS.get());
		if (level != this.checkedLevel || contents != this.builtContents) {
			this.builtContents = contents;
			this.reset();
			this.checkedLevel = level;
			this.world = level == null ? null : open(minecraft, level);
		}
		this.visible.clear();
		if (this.world == null) {
			return;
		}

		this.frame++;
		this.upload(this.world);
		this.uploadMaterials(this.world.materials);
		this.selectAll(this.world, camera);
		if (this.opening && !this.gap && !this.visible.isEmpty()) {
			this.opening = false;
			this.selectAll(this.world, camera);
		}
		// While a world opens, fog follows the edge of the finished land, so tiles fade in behind it instead of popping up.
		long now = System.nanoTime();
		// A long frame should not swallow a whole fade.
		float seconds = Math.min((now - this.lastFrame) / 1.0E9F, 0.1F);
		this.lastFrame = now;
		this.reveal(seconds);
		this.viewEnd = Math.min(Math.max(this.shown, minecraft.options.getEffectiveRenderDistance() * 16.0F), (float)limit());
		// Nearest first, so the depth test spares the GPU from texturing what hills and trees hide.
		this.fade(this.world, seconds);
		this.drawn.sort(Comparator.comparingDouble(tile -> distance(tile.key, camera)));
		this.world.tiles.values().removeIf(tile -> {
			boolean unused = !tile.queued && this.frame - tile.lastUsed > UNUSED_FRAMES;
			if (unused) {
				free(tile);
			}
			return unused;
		});
		// Workers end after five idle seconds; what they share is only of use while they build.
		if (this.executor.getPoolSize() == 0) {
			this.world.sampler.rest();
		}
		this.updateMask(level, camera, minecraft.options.getEffectiveRenderDistance());
		this.findParts(camera, chunkReach(minecraft));
	}

	/** Real chunks can replace land up to this far away; lod.fsh gives their sections a margin of one block on every side. */
	private static float chunkReach(final Minecraft minecraft) {
		return minecraft.options.getEffectiveRenderDistance() * 16.0F + 2.0F;
	}

	/** Leaves out parts beside the screen, under real chunks and behind hills. */
	private void findParts(final CameraRenderState camera, final float reach) {
		FrustumIntersection frustum = frustum(camera, 1.0F);
		int allParts = LodMesher.PARTS * LodMesher.PARTS;
		// Floating islands do not reach down to where they could hide anything.
		boolean solid = this.world.sampler.hasFloor();
		this.horizon.clear();
		for (int i = 0; i < this.drawn.size(); i++) {
			Tile tile = this.drawn.get(i);
			LodMesher.Mesh mesh = tile.mesh;
			Key key = tile.key;
			float originX = (float)(key.originX() - camera.pos.x);
			float originZ = (float)(key.originZ() - camera.pos.z);
			float eye = (float)camera.pos.y;
			int size = key.size() / LodMesher.PARTS;
			tile.parts = 0;
			tile.masked = tile.settled() ? 0 : -1;
			for (int part = 0; part < allParts; part++) {
				int cellX = part % LodMesher.PARTS;
				int cellZ = part / LodMesher.PARTS;
				float x = originX + cellX * size;
				float z = originZ + cellZ * size;
				if (tile.fade[quarter(part)] == 0.0F
					|| mesh.high()[part] < mesh.low()[part]
					|| !frustum.testAab(x, mesh.low()[part] - eye, z, x + size, mesh.high()[part] - eye, z + size)) {
					continue;
				}
				if (LodHorizon.nearest(x, z, size) < reach) {
					int replaced = this.replaced(key.originX() + cellX * size, key.originZ() + cellZ * size, size, mesh.low()[part], mesh.high()[part], camera, reach);
					if (replaced == GONE) {
						continue;
					}
					tile.masked |= replaced == PARTLY ? 1 << part : 0;
				}
				tile.parts |= 1 << part;
				if (LodHorizon.nearest(x, z, size) > 0.0F) {
					this.horizon.addTarget(i * allParts + part, x, z, size, mesh.high()[part] - eye);
				}
			}
			if (!solid || !tile.settled()) {
				continue;
			}
			int square = key.size() / LodMesher.SQUARES;
			for (int j = 0; j < mesh.solid().length; j++) {
				int part = j % LodMesher.SQUARES * LodMesher.PARTS / LodMesher.SQUARES + j / LodMesher.SQUARES * LodMesher.PARTS / LodMesher.SQUARES * LodMesher.PARTS;
				float x = originX + j % LodMesher.SQUARES * square;
				float z = originZ + j / LodMesher.SQUARES * square;
				// Real chunks may have been dug up, so the LODs they replace hide nothing.
				if ((tile.parts >> part & 1) != 0 && mesh.solid()[j] != LodSampler.NO_GROUND && LodHorizon.nearest(x, z, square) >= reach) {
					this.horizon.addGround(x, z, square, mesh.solid()[j] - eye);
				}
			}
		}
		this.horizon.findHidden(id -> this.drawn.get(id / allParts).parts &= ~(1 << id % allParts));
	}

	/** What lod.fsh would do to the pixels of a square: nothing, discard some, or discard all. */
	private int replaced(final int originX, final int originZ, final int size, final int low, final int high, final CameraRenderState camera, final float reach) {
		// Sections above or below the render distance stay; close to that the shader has to look at each.
		boolean allHeights = camera.pos.y - low < reach - 32.0F && high - camera.pos.y < reach - 32.0F;
		int touched = 0;
		int gone = 0;
		for (int x = originX; x < originX + size; x += 16) {
			for (int z = originZ; z < originZ + size; z += 16) {
				float taken = this.takeover[(x >> 4 & MASK_CHUNKS - 1) * MASK_CHUNKS + (z >> 4 & MASK_CHUNKS - 1)];
				if (taken > 0.0F && LodHorizon.nearest((float)(x - camera.pos.x), (float)(z - camera.pos.z), 16.0F) < reach) {
					touched++;
					// A little less than the shader's distance, so that rounding cannot open a gap.
					gone += taken == 1.0F && allHeights && LodHorizon.nearest((float)(x - 1 - camera.pos.x), (float)(z - 1 - camera.pos.z), 18.0F) < reach - 2.01F ? 1 : 0;
				}
			}
		}
		return touched == 0 ? UNTOUCHED : gone * 256 == size * size ? GONE : PARTLY;
	}

	private static int quarter(final int part) {
		return part % LodMesher.PARTS * 2 / LodMesher.PARTS + part / LodMesher.PARTS * 2 / LodMesher.PARTS * 2;
	}

	/** Finished land arrives ring by ring; the visible edge follows like a damped spring, so it glides instead of jumping. */
	private void reveal(final float seconds) {
		float target = this.opening ? this.nearestMissing : FAR_PLANE;
		if (target <= this.shown) {
			this.growth = 0.0;
			return;
		}
		// Up to there real chunks set the edge.
		this.shown = Math.max(this.shown, Math.min(target, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F));
		double edge = Math.log1p(this.shown);
		this.growth += REVEAL_SPEED * (REVEAL_SPEED * (Math.log1p(target) - edge) - 2.0 * this.growth) * seconds;
		this.shown = Math.min(target, (float)Math.expm1(edge + this.growth * seconds));
	}

	/** Whether another tile showed a quarter of this one a frame earlier. */
	private static boolean wasShown(final World world, final Key key, final int quarter) {
		for (Key at = key; at.level < TOP_LEVEL; at = at.parent()) {
			Tile parent = world.tiles.get(at.parent());
			if (parent != null && (parent.previous >> at.index() & 1) != 0) {
				return true;
			}
		}
		return key.level > 0 && wasShownBelow(world, key.child(quarter));
	}

	private static boolean wasShownBelow(final World world, final Key key) {
		Tile tile = world.tiles.get(key);
		if (tile != null && tile.previous != 0) {
			return true;
		}
		// Coarser tiles are kept for every finer one, so a missing tile has nothing below it, except at first while a world opens.
		for (int i = 0; i < 4 && tile != null && key.level > 0; i++) {
			if (wasShownBelow(world, key.child(i))) {
				return true;
			}
		}
		return false;
	}

	/** A tile fades in while the ones it replaces fade out in step, so together they always cover every pixel once. */
	private void fade(final World world, final float seconds) {
		int tenths = this.zoomPixels > 0.0 ? Math.min(ZOOM_FADE, LodOption.FADE_TENTHS.get()) : LodOption.FADE_TENTHS.get();
		float change = tenths > 0 ? seconds * 10.0F / tenths : 1.0F;
		this.takeOver(seconds);
		for (Tile tile : world.tiles.values()) {
			tile.previous = tile.quarters;
			tile.quarters = 0;
		}
		for (Shown entry : this.visible) {
			entry.tile.quarters = ~entry.covered & 15;
		}
		for (Shown entry : this.visible) {
			Tile tile = entry.tile;
			for (int i = 0; i < 4; i++) {
				// Land with nothing on screen before it appears at once: fading it in would let the sky through.
				if ((tile.quarters & ~tile.previous & 1 << i) != 0 && !wasShown(world, tile.key, i)) {
					tile.fade[i] = 1.0F;
				}
			}
		}
		this.drawn.clear();
		for (Tile tile : world.tiles.values()) {
			boolean seen = false;
			for (int i = 0; i < 4; i++) {
				tile.fade[i] = Math.clamp(tile.fade[i] + ((tile.quarters >> i & 1) != 0 ? change : -change), 0.0F, 1.0F);
				seen |= tile.fade[i] > 0.0F;
			}
			if (seen && tile.buffer != null) {
				tile.lastUsed = this.frame;
				this.drawn.add(tile);
			}
		}
	}

	private void takeOver(final float seconds) {
		float change = seconds / Math.max(0.001F, Minecraft.getInstance().options.chunkSectionFadeInTime().get().floatValue());
		for (int i = 0; i < this.takeover.length; i++) {
			this.takeover[i] = (this.covered[i >> 6] >>> (i & 63) & 1L) == 0L ? 0.0F : Math.min(1.0F, this.takeover[i] + change);
		}
	}

	private void resizePool(final int threads) {
		if (threads > this.executor.getMaximumPoolSize()) {
			this.executor.setMaximumPoolSize(threads);
			this.executor.setCorePoolSize(threads);
		} else if (threads < this.executor.getMaximumPoolSize()) {
			this.executor.setCorePoolSize(threads);
			this.executor.setMaximumPoolSize(threads);
		}
	}

	/** Past this many blocks nothing is built and fog hides the edge; never inside the real chunks. */
	private static double limit() {
		int distance = LodOption.DISTANCE.get();
		int chunks = Math.max(LodOption.chunks(distance), Minecraft.getInstance().options.getEffectiveRenderDistance());
		return distance == LodOption.DISTANCE.max ? FAR_PLANE : chunks * 16.0;
	}

	private static LodTrees.Contents contents() {
		return new LodTrees.Contents(LodOption.TREES.on(), LodOption.WATER_PLANTS.on(), LodOption.LAND_PLANTS.on(), LodOption.STRUCTURES.on());
	}

	private static @Nullable World open(final Minecraft minecraft, final ClientLevel level) {
		LodSampler sampler = level.dimensionType().hasCeiling() ? null : minecraft.getSingleplayerServer() == null ? LodRemote.open(minecraft, level, contents())
			: minecraft.getSingleplayerServer().getLevel(level.dimension()) instanceof ServerLevel serverLevel ? sampler(serverLevel) : null;
		return sampler == null ? null : new World(sampler);
	}

	private static @Nullable LodSampler sampler(final ServerLevel level) {
		ServerChunkCache chunks = level.getChunkSource();
		return chunks.getGenerator() instanceof NoiseBasedChunkGenerator generator
			? new LodSampler(chunks.randomState(), generator, level.getSeed(), level.dimensionType(), LodSource.of(level), contents())
			: null;
	}

	private void upload(final World world) {
		for (int i = 0; i < UPLOADS_PER_FRAME; i++) {
			Tile tile = world.finished.poll();
			if (tile == null) {
				return;
			}
			LodMesher.Mesh mesh = tile.mesh;
			if (mesh != null && mesh.count() > 0) {
				tile.buffer = RenderSystem.getDevice().createBuffer(() -> "SpeedGen LOD tile", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, mesh.quads());
				MemoryUtil.memFree(mesh.quads());
				tile.mesh = new LodMesher.Mesh(null, mesh.starts(), mesh.low(), mesh.high(), mesh.solid());
				RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(mesh.count() * 6);
			}
			tile.ready = true;
			tile.queued = false;
		}
	}

	/** Workers discover block textures as they go; a tile is only drawn after the entries it uses are here. */
	private void uploadMaterials(final LodMaterials materials) {
		int count = materials.count();
		if (this.materials != null && count == this.materialCount) {
			return;
		}
		ByteBuffer data = ByteBuffer.allocateDirect(count * LodMaterials.BYTES).order(ByteOrder.nativeOrder());
		for (int id = 0; id < count; id++) {
			for (int value : materials.entry(id)) {
				data.putInt(value);
			}
		}
		if (this.materials != null) {
			this.materials.close();
		}
		this.materials = RenderSystem.getDevice().createBuffer(() -> "SpeedGen LOD materials", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data.flip());
		this.materialCount = count;
	}

	private Tile request(final World world, final Key key, final CameraRenderState camera) {
		Tile tile = world.tiles.computeIfAbsent(key, Tile::new);
		tile.lastUsed = this.frame;
		if (!tile.ready && !tile.queued) {
			tile.queued = true;
			// Coarse tiles come first once the world is open, so there is always something to sharpen.
			double distance = distance(key, camera);
			// While zoomed in, what the player looks at sharpens first.
			double centered = this.zoomPixels > 0.0 ? 1.0 + 8.0 * offCenter(key, camera) : 1.0;
			this.executor.execute(new Job(world, tile, this.opening ? distance : distance / key.size() * centered));
		}
		return tile;
	}

	private void selectAll(final World world, final CameraRenderState camera) {
		this.visible.clear();
		this.nearestMissing = FAR_PLANE;
		this.gap = false;
		Minecraft minecraft = Minecraft.getInstance();
		double halfHeight = minecraft.getWindow().getHeight() / 2.0;
		this.blockPixels = halfHeight / Math.tan(Math.toRadians(minecraft.options.fov().get()) / 2.0);
		double actual = halfHeight * camera.projectionMatrix.m11();
		this.zoomPixels = actual > this.blockPixels * MIN_ZOOM ? actual * ZOOM_QUALITY : 0.0;
		// A little wider than the screen, so land is already sharp when it comes into view.
		this.view = frustum(camera, 0.9F);
		for (int x = -1; x <= 0; x++) {
			for (int z = -1; z <= 0; z++) {
				this.gap |= this.select(world, new Key(TOP_LEVEL, x, z), camera) != COVERED;
			}
		}
	}

	/**
	 * Draws the tiles a region should have, with coarser ones standing in for those not built yet. Returns the finest level that still leaves a hole, or COVERED.
	 */
	private int select(final World world, final Key key, final CameraRenderState camera) {
		if (outsideWorld(key) || distance(key, camera) > limit() || this.isHidden(key, camera)) {
			return COVERED;
		}
		if (key.level > 0 && (distance(key, camera) < this.splitDistance(key, this.blockPixels) || this.zoomPixels > 0.0 && this.inView(key, camera) && distance(key, camera) < Math.min(ZOOM_REACH, this.splitDistance(key, this.zoomPixels)))) {
			boolean onlyZoomed = distance(key, camera) >= this.splitDistance(key, this.blockPixels);
			int missing = COVERED;
			int covered = 0;
			int[] starts = new int[5];
			for (int i = 0; i < 4; i++) {
				starts[i] = this.visible.size();
				// Splitting only because of the zoom: quarters beside the screen stay with this tile.
				if (onlyZoomed && !this.inView(key.child(i), camera)) {
					missing = Math.min(missing, key.level - 1);
					continue;
				}
				int hole = this.select(world, key.child(i), camera);
				missing = Math.min(missing, hole);
				covered |= hole == COVERED ? 1 << i : 0;
			}
			starts[4] = this.visible.size();
			// While a world opens, stand-ins are only for land that was already on screen, such as when the player walks off.
			boolean allowed = !this.opening || missing != COVERED && this.nearestMissing < this.shown && key.level - missing <= MAX_FALLBACK;
			Tile tile = allowed ? this.request(world, key, camera) : world.tiles.get(key);
			// A second change halfway through a fade would leave holes, so finish this one first.
			int held = tile != null && tile.ready ? tile.fadingIn() : 0;
			covered &= ~held;
			if (covered == 15) {
				return COVERED;
			}
			if (tile == null || !tile.ready || !allowed && held == 0) {
				return missing;
			}
			for (int i = 3; i >= 0; i--) {
				if ((covered & 1 << i) == 0) {
					this.visible.subList(starts[i], starts[i + 1]).clear();
				}
			}
			this.show(tile, covered);
			return COVERED;
		}
		Tile tile = this.request(world, key, camera);
		int start = this.visible.size();
		if ((!tile.ready || this.fadingBelow(world, key, MAX_FALLBACK)) && this.showChildren(world, key, MAX_FALLBACK)) {
			return COVERED;
		}
		if (tile.ready) {
			this.visible.subList(start, this.visible.size()).clear();
			this.show(tile, 0);
			return COVERED;
		}
		this.nearestMissing = Math.min(this.nearestMissing, (float)distance(key, camera));
		return key.level;
	}

	private boolean fadingBelow(final World world, final Key key, final int depth) {
		for (int i = 0; i < 4 && key.level > 0 && depth > 0; i++) {
			Tile child = world.tiles.get(key.child(i));
			if (child != null && child.fadingIn() != 0 || this.fadingBelow(world, key.child(i), depth - 1)) {
				return true;
			}
		}
		return false;
	}

	/** Keeps finer tiles on screen while the coarser one replacing them is built. */
	private boolean showChildren(final World world, final Key key, final int depth) {
		if (key.level == 0 || depth == 0) {
			return false;
		}
		boolean all = true;
		for (int i = 0; i < 4; i++) {
			Tile child = world.tiles.get(key.child(i));
			if (child != null && child.ready) {
				this.show(child, 0);
			} else {
				all &= this.showChildren(world, key.child(i), depth - 1);
			}
		}
		return all;
	}

	private void show(final Tile tile, final int covered) {
		tile.lastUsed = this.frame;
		if (tile.buffer != null) {
			this.visible.add(new Shown(tile, covered));
		}
	}

	/** A tile closer than this has cells that would look wider than the quality setting allows, so it is split. */
	private double splitDistance(final Key key, final double pixels) {
		double distance = key.step() * pixels / LodOption.PIXELS_PER_BLOCK.get();
		if (key.level > 3) {
			// Land thousands of blocks away is seen almost edge-on, so it can do with less.
			return key.level > 6 ? distance / 1.5 : distance;
		}
		// Past the real chunks detail falls off gradually, or their edge would show; lower quality makes that band thinner.
		double chunksEnd = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
		double band = key.level == 1 ? 16.0 : 32.0 * (1 << key.level - 1);
		return Math.max(distance, chunksEnd + band * Math.min(1.0, (double)LodOption.PIXELS_PER_BLOCK.initial / LodOption.PIXELS_PER_BLOCK.get()));
	}

	/** Only the side planes plus "in front of the camera", because the far plane is meaningless here; a scale below 1 widens it. */
	private static FrustumIntersection frustum(final CameraRenderState camera, final float scale) {
		return new FrustumIntersection(
			new Matrix4f().scaling(scale, scale, 1.0F).mul(camera.projectionMatrix).mul(camera.viewRotationMatrix).m02(0.0F).m12(0.0F).m22(0.0F).m32(0.0F)
		);
	}

	private boolean inView(final Key key, final CameraRenderState camera) {
		float x = (float)(key.originX() - camera.pos.x);
		float z = (float)(key.originZ() - camera.pos.z);
		Tile tile = this.world.tiles.get(key);
		// Land that is not built yet is about as high as the coarser tile it belongs to.
		for (Key at = key; (tile == null || tile.buffer == null) && at.level < TOP_LEVEL; tile = this.world.tiles.get(at)) {
			at = at.parent();
		}
		boolean known = tile != null && tile.buffer != null;
		// Finer land can stick out of coarse land by about a cell.
		float low = known ? tile.mesh.minY() - tile.key.step() : -64.0F;
		float high = known ? tile.mesh.maxY() + tile.key.step() : 320.0F;
		return this.view.testAab(x, (float)(low - camera.pos.y), z, x + key.size(), (float)(high - camera.pos.y), z + key.size());
	}

	/** Squared distance of the closest part of a tile from the middle of the screen, where 1 is the edge. */
	private static double offCenter(final Key key, final CameraRenderState camera) {
		Vector3f forward = camera.viewRotationMatrix.invert(new Matrix4f()).transformDirection(new Vector3f(0.0F, 0.0F, -1.0F));
		double middleX = key.originX() + key.size() / 2.0 - camera.pos.x;
		double middleZ = key.originZ() + key.size() / 2.0 - camera.pos.z;
		double along = middleX * forward.x + middleZ * forward.z;
		double beside = Math.max(0.0, Math.abs(middleX * forward.z - middleZ * forward.x) - key.size() / 2.0);
		double tangent = beside / Math.max(1.0, along) * camera.projectionMatrix.m00();
		return Math.min(4.0, tangent * tangent);
	}

	private boolean isHidden(final Key key, final CameraRenderState camera) {
		// The mask wraps around, so it says nothing about tiles further away than it reaches.
		return key.level <= 3 && distance(key, camera) <= MASK_CHUNKS * 4 && this.isHidden(key.originX(), key.originZ(), key.size());
	}

	private boolean isHidden(final int originX, final int originZ, final int size) {
		for (int x = originX >> 4; x < originX + size >> 4; x++) {
			for (int z = originZ >> 4; z < originZ + size >> 4; z++) {
				int bit = (x & MASK_CHUNKS - 1) * MASK_CHUNKS + (z & MASK_CHUNKS - 1);
				if ((this.hidden[bit >> 6] >>> (bit & 63) & 1L) == 0L) {
					return false;
				}
			}
		}
		return true;
	}

	private static double distance(final Key key, final CameraRenderState camera) {
		double half = key.size() / 2.0;
		double dx = Math.max(0.0, Math.abs(camera.pos.x - key.originX() - half) - half);
		double dz = Math.max(0.0, Math.abs(camera.pos.z - key.originZ() - half) - half);
		return Math.max(Math.sqrt(dx * dx + dz * dz), camera.pos.y - 320.0);
	}

	private static boolean outsideWorld(final Key key) {
		return key.originX() >= WORLD_LIMIT || key.originZ() >= WORLD_LIMIT || key.originX() + key.size() <= -WORLD_LIMIT || key.originZ() + key.size() <= -WORLD_LIMIT;
	}

	/** Marks chunks whose real terrain is on screen, so LODs fill in until Sodium has built it. */
	private void updateMask(final ClientLevel level, final CameraRenderState camera, final int renderDistance) {
		if (this.mask == null) {
			this.mask = new MappableRingBuffer(() -> "SpeedGen LOD mask", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, MASK_BYTES);
		} else {
			this.mask.rotate();
		}
		if (this.frame % 10 == 0) {
			Arrays.fill(this.covered, 0L);
			Arrays.fill(this.hidden, 0L);
			double reach = (renderDistance - 2) * 16.0;
			int centerX = SectionPos.blockToSectionCoord(camera.pos.x);
			int centerZ = SectionPos.blockToSectionCoord(camera.pos.z);
			int radius = Math.min(renderDistance, MASK_CHUNKS / 2 - 2);
			for (int x = centerX - radius; x <= centerX + radius; x++) {
				for (int z = centerZ - radius; z <= centerZ + radius; z++) {
					if (isDrawn(level, x, z)) {
						int bit = (x & MASK_CHUNKS - 1) * MASK_CHUNKS + (z & MASK_CHUNKS - 1);
						this.covered[bit >> 6] |= 1L << (bit & 63);
						double dx = Math.max(Math.abs(camera.pos.x - x * 16 - 8) - 8, 0.0);
						double dz = Math.max(Math.abs(camera.pos.z - z * 16 - 8) - 8, 0.0);
						if (this.takeover[bit] == 1.0F && dx * dx + dz * dz < reach * reach && camera.pos.y - level.getHeight(Heightmap.Types.WORLD_SURFACE, x * 16 + 8, z * 16 + 8) < reach) {
							this.hidden[bit >> 6] |= 1L << (bit & 63);
						}
					}
				}
			}
		}
		try (GpuBufferSlice.MappedView view = this.mask.currentBuffer().map(false, true)) {
			for (float chunk : this.takeover) {
				view.data().put((byte)(chunk * 255.0F));
			}
		}
	}

	/** Checks the surface at the corners and centre; one built section is enough, since hidden ones never get built. */
	private static boolean isDrawn(final ClientLevel level, final int chunkX, final int chunkZ) {
		if (!level.getChunkSource().hasChunk(chunkX, chunkZ)) {
			return false;
		}
		boolean empty = true;
		for (int i = 0; i < 5; i++) {
			int x = chunkX * 16 + (i == 4 ? 8 : (i & 1) * 15);
			int z = chunkZ * 16 + (i == 4 ? 8 : (i >> 1) * 15);
			int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
			if (y >= level.getMinY()) {
				empty = false;
				if (Minecraft.getInstance().levelRenderer.isSectionCompiledAndVisible(new BlockPos(x, y, z), 0L)) {
					return true;
				}
			}
		}
		return empty;
	}

	public void draw(final RenderPass renderPass) {
		if (this.drawn.isEmpty()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		CameraRenderState camera = minecraft.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		Matrix4f modelView = RenderSystem.getModelViewMatrixCopy();
		float renderDistance = minecraft.options.getEffectiveRenderDistance() * 16.0F;
		float haze = !LodOption.HAZE.on() ? 1.0E12F : 20_000.0F + 100.0F * (float)Math.max(0.0, camera.pos.y);

		renderPass.pushDebugGroup(() -> "SpeedGen LODs");
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE, renderPass.activeSubpass()));
		RenderSystem.bindDefaultUniforms(renderPass);
		renderPass.setUniform("Sampler2", minecraft.gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
		renderPass.setUniform("LodMask", this.mask.currentBuffer());
		renderPass.setUniform("LodMaterials", this.materials);
		GpuTextureView atlas = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
		renderPass.setUniform("Sampler0", atlas, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true));
		renderPass.setVertexBuffer(0, null);
		renderPass.setIndexBuffer(indices.getBuffer(), indices.type());
		Pass pass = new Pass(renderPass, camera, modelView, haze, renderDistance, chunkReach(minecraft), new Vector2f(1.0F / atlas.getWidth(0), 1.0F / atlas.getHeight(0)));
		// Tiles next to real chunks come first, and hide much of what is behind them.
		this.draw(pass, 0, LodMesher.MODEL, false);
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(SOLID_PIPELINE, renderPass.activeSubpass()));
		this.draw(pass, 0, LodMesher.MODEL, true);
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(PLANT_PIPELINE, renderPass.activeSubpass()));
		this.draw(pass, LodMesher.MODEL, LodMesher.BLENDED, false);
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(SOLID_PLANT_PIPELINE, renderPass.activeSubpass()));
		this.draw(pass, LodMesher.MODEL, LodMesher.BLENDED, true);
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(TRANSLUCENT_PIPELINE, renderPass.activeSubpass()));
		this.draw(pass, LodMesher.BLENDED, LodMesher.BLENDED + 1, false);
		renderPass.setPipeline(RenderSystem.getCompiledPipeline(SOLID_TRANSLUCENT_PIPELINE, renderPass.activeSubpass()));
		this.draw(pass, LodMesher.BLENDED, LodMesher.BLENDED + 1, true);
		renderPass.popDebugGroup();
	}

	private record Pass(RenderPass renderPass, CameraRenderState camera, Matrix4f modelView, float haze, float renderDistance, float reach, Vector2f texel) {
	}

	private void draw(final Pass pass, final int firstGroup, final int endGroup, final boolean solid) {
		for (Tile tile : this.drawn) {
			int parts = tile.parts & (solid ? ~tile.masked : tile.masked);
			if (parts == 0) {
				continue;
			}
			Key key = tile.key;
			LodMesher.Mesh mesh = tile.mesh;
			Vector3f offset = new Vector3f((float)(key.originX() - pass.camera.pos.x), (float)-pass.camera.pos.y, (float)(key.originZ() - pass.camera.pos.z));
			boolean besideChunks = distance(key, pass.camera) < pass.reach;
			int size = key.size() / LodMesher.PARTS;
			boolean bound = false;
			int first = 0;
			int end = 0;
			// Runs of quads that follow each other take one draw; the extra round draws the last one.
			for (int slot = LodMesher.slot(0, firstGroup); slot <= LodMesher.slot(0, endGroup); slot++) {
				int part = slot % (LodMesher.PARTS * LodMesher.PARTS);
				boolean last = slot == LodMesher.slot(0, endGroup);
				if (!last && (mesh.starts()[slot] == mesh.starts()[slot + 1]
					|| (parts >> part & 1) == 0
					|| !faces(slot / (LodMesher.PARTS * LodMesher.PARTS), offset.x + part % LodMesher.PARTS * size, offset.y, offset.z + part / LodMesher.PARTS * size, size, mesh.low()[part], mesh.high()[part]))) {
					continue;
				}
				if (!last && end == mesh.starts()[slot]) {
					end = mesh.starts()[slot + 1];
					continue;
				}
				if (first < end) {
					if (!bound) {
						bound = true;
						Vector4f settings = new Vector4f(key.step(), pass.haze, pass.renderDistance, besideChunks ? 0.0005F : 0.0F);
						pass.renderPass.setUniform("DynamicTransforms", RenderSystem.getDynamicUniforms().writeTransform(pass.modelView, settings, offset, fades(tile, pass.texel)));
						pass.renderPass.setUniform("LodQuads", tile.buffer);
					}
					pass.renderPass.drawIndexed((end - first) * 6, 1, first * 6, 0, 0);
				}
				if (!last) {
					first = mesh.starts()[slot];
					end = mesh.starts()[slot + 1];
				}
			}
		}
	}

	/** The texture matrix is free, so its first column tells the shader how visible each quarter is, negative while fading out, and its second how big a texel is. */
	private static Matrix4f fades(final Tile tile, final Vector2f texel) {
		float[] signed = new float[4];
		for (int i = 0; i < 4; i++) {
			signed[i] = (tile.quarters >> i & 1) != 0 ? tile.fade[i] : -tile.fade[i];
		}
		return new Matrix4f().m00(signed[0]).m01(signed[1]).m02(signed[2]).m03(signed[3]).m10(texel.x).m11(texel.y);
	}

	/** Whether any face of a group can point at the camera, which sits at the origin of these coordinates. */
	private static boolean faces(final int group, final float x, final float y, final float z, final int size, final int low, final int high) {
		return switch (group) {
			case 0 -> y + low < 0.0F;
			case 1 -> z + size > 0.0F;
			case 2 -> z < 0.0F;
			case 3 -> x + size > 0.0F;
			case 4 -> x < 0.0F;
			case 5 -> y + high > 0.0F;
			default -> true;
		};
	}

	/** Lowest priority value first. */
	private final class Job implements Runnable, Comparable<Job> {
		private final World world;
		private final Tile tile;
		private final double priority;

		Job(final World world, final Tile tile, final double priority) {
			this.world = world;
			this.tile = tile;
			this.priority = priority;
		}

		@Override
		public int compareTo(final Job other) {
			return Double.compare(this.priority, other.priority);
		}

		@Override
		public void run() {
			if (LodRenderer.this.frame - this.tile.lastUsed > 60) {
				this.tile.queued = false;
				return;
			}
			Key key = this.tile.key;
			try {
				LodSampler.Tile columns = this.world.sampler.sample(key.originX(), key.originZ(), key.step());
				this.tile.mesh = LodMesher.build(columns, this.world.sampler, this.world.materials, key.originX(), key.originZ(), key.step());
			} catch (RuntimeException e) {
				LOGGER.error("Could not build LOD tile {}", key, e);
			}
			this.world.finish(this.tile);
		}
	}
}
