package varmax.speedgen;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import varmax.speedgen.mixin.SpriteContentsAccessor;

/** The textures of block faces, taken from their models so resource packs and modded blocks work. Shared by all workers. */
final class LodMaterials {
	static final int BYTES = 16;
	/** Shade of the gaps between leaves, relative to the leaves. Must match lod.fsh. */
	private static final float HOLE_SHADE = 0.6F;
	private static final int BASE_TINTED = 2;
	private static final int OVERLAY = 4;
	private static final int FLUID = 8;
	/** The four entries after this one hold the corners of a model quad. */
	private static final int MODEL = 16;
	/** Lava. Models are never fluids, so both flags together are free for it. */
	private static final int GLOWING = FLUID | MODEL;

	private final BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
	private final BlockColors blockColors = Minecraft.getInstance().getBlockColors();
	private final Map<BlockState, Material[]> materials = new ConcurrentHashMap<>();
	private final Map<BlockState, List<ModelQuad>> modelQuads = new ConcurrentHashMap<>();
	/** Models of related blocks, such as all shapes of a stair, share most of their faces. */
	private final Map<List<Integer>, Integer> modelIds = new HashMap<>();
	/** Four ints per material as lod.vsh reads them; entry 0 is untextured. */
	private final List<int[]> entries = new ArrayList<>(List.of(new int[4]));

	/** Average colours are linear RGB; overlay is the share of the face its second, tinted layer covers. */
	record Material(int id, float[] base, float[] over, float overlay, boolean baseTinted, @Nullable BlockTintSource tint) {
		int tint(final BlockState state, final BlockAndTintGetter level, final BlockPos pos) {
			return this.tint == null ? 0xFFFFFF : this.tint.colorInWorld(state, level, pos) & 0xFFFFFF;
		}

		/** The colour the texture blurs to from far away. */
		int average(final int tint, final float brightness) {
			int result = 0;
			for (int i = 0; i < 3; i++) {
				float tintChannel = (tint >> 16 - 8 * i & 0xFF) / 255.0F;
				float base = toSrgb(this.base[i]) * (this.baseTinted ? tintChannel : 1.0F);
				float mixed = base + (toSrgb(this.over[i]) * tintChannel - base) * this.overlay;
				result = result << 8 | Math.clamp(Math.round(mixed * brightness * 255.0F), 0, 255);
			}
			return result;
		}
	}

	/** One face of a model. Spare if it is one of a plant's crossed planes and an earlier one points along the same axis, so it can be left out from afar; hidden by an opaque block on its {@code side}, if any. */
	record ModelQuad(int id, @Nullable Direction side, boolean spare, boolean stacks, int upper, float shade, @Nullable BlockTintSource tint) {
		/** Corner brightness from the values at the bottom and the top; bits of {@code upper} mark the corners at the top. */
		int shades(final int bottom, final int top) {
			int result = 0;
			for (int i = 0; i < 4; i++) {
				result |= ((this.upper >> i & 1) != 0 ? top : bottom) << 8 * i;
			}
			return result;
		}
	}

	/** Every face of a block that is not a cube. */
	List<ModelQuad> modelQuads(final BlockState state) {
		return this.modelQuads.computeIfAbsent(state, this::computeModelQuads);
	}

	private List<ModelQuad> computeModelQuads(final BlockState state) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		this.models.get(state).collectParts(RandomSource.create(0L), parts);
		List<ModelQuad> result = new ArrayList<>();
		Set<Set<Vector3fc>> seen = new HashSet<>();
		Set<Direction.Axis> axes = new HashSet<>();
		boolean plant = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
		for (BlockStateModelPart part : parts) {
			for (int side = -1; side < 6; side++) {
				for (BakedQuad quad : part.getQuads(side < 0 ? null : Direction.values()[side])) {
					// Triangles of modded models have a corner twice. Flat leaves come with a copy facing the other way; plants are drawn from both sides instead.
					if (!seen.add(new HashSet<>(List.of(quad.position(0), quad.position(1), quad.position(2), quad.position(3))))) {
						continue;
					}
					BakedQuad.MaterialInfo info = quad.materialInfo();
					// The third number only tells shader packs how to light it.
					int[][] entries = new int[5][];
					entries[0] = new int[]{origin(info.sprite()), info.sprite().contents().width() | info.sprite().contents().height() << 16, plant ? 1 : 0, 1 | MODEL | (info.isTinted() ? BASE_TINTED : 0)};
					for (int i = 0; i < 4; i++) {
						Vector3fc position = quad.position(i);
						entries[i + 1] = new int[]{
							Float.floatToRawIntBits(position.x()), Float.floatToRawIntBits(position.y()), Float.floatToRawIntBits(position.z()),
							spritePosition(info.sprite(), quad.packedUV(i))
						};
					}
					// Whether copies stacked on each other join into one face.
					boolean stacks = true;
					int upper = 0;
					for (int i = 0; i < 4; i++) {
						float y = quad.position(i).y();
						upper |= y > 0.5F ? 1 << i : 0;
						stacks &= y == 0.0F && entries[i + 1][3] >>> 16 == 0xFFFF || y == 1.0F && entries[i + 1][3] >>> 16 == 0;
					}
					Direction shaded = info.shadeDirectionOverride() == null ? quad.direction() : info.shadeDirectionOverride();
					result.add(new ModelQuad(
						this.addModel(entries), side < 0 ? null : Direction.values()[side], !axes.add(quad.direction().getAxis()) && plant, stacks, upper, CardinalLighting.DEFAULT.byFace(shaded), info.isTinted() ? this.blockColors.getTintSource(state, info.tintIndex()) : null
					));
				}
			}
		}
		return result;
	}

	private synchronized int addModel(final int[][] added) {
		List<Integer> key = Arrays.stream(added).flatMapToInt(Arrays::stream).boxed().toList();
		Integer known = this.modelIds.get(key);
		if (known == null) {
			known = this.add(added);
			this.modelIds.put(key, known);
		}
		return known;
	}

	/** shortcut: ids are 16 bits, so past 65535 entries the rest go untextured; no known pack comes close. */
	private synchronized int add(final int[]... added) {
		int id = this.entries.size();
		if (id + added.length > 0x10000) {
			return 0;
		}
		this.entries.addAll(List.of(added));
		return id;
	}

	Material get(final BlockState state, final Direction face) {
		return this.materials.computeIfAbsent(state, this::compute)[face == Direction.UP ? 0 : face == Direction.DOWN ? 1 : 2];
	}

	synchronized int count() {
		return this.entries.size();
	}

	synchronized int[] entry(final int id) {
		return this.entries.get(id);
	}

	private Material[] compute(final BlockState state) {
		BlockStateModel model = this.models.get(state);
		boolean fluid = !state.getFluidState().isEmpty();
		List<BlockStateModelPart> parts = new ArrayList<>();
		if (!fluid) {
			model.collectParts(RandomSource.create(0L), parts);
		}
		Material[] result = new Material[3];
		Direction[] faces = {Direction.UP, Direction.DOWN, Direction.NORTH};
		for (int i = 0; i < faces.length; i++) {
			TextureAtlasSprite base = model.particleMaterial().sprite();
			TextureAtlasSprite overlay = null;
			int baseTint = fluid ? 0 : -1;
			int overlayTint = -1;
			int found = 0;
			for (BlockStateModelPart part : parts) {
				for (BakedQuad quad : part.getQuads(faces[i])) {
					if (found == 0) {
						base = quad.materialInfo().sprite();
						baseTint = quad.materialInfo().tintIndex();
					} else if (found == 1) {
						overlay = quad.materialInfo().sprite();
						overlayTint = quad.materialInfo().tintIndex();
					}
					found++;
				}
			}
			// Paths, farmland and slabs are lower than a block, so their tops are not at its edge.
			for (int part = 0; part < parts.size() && found == 0; part++) {
				for (BakedQuad quad : parts.get(part).getQuads(null)) {
					if (found == 0 && quad.direction() == faces[i]) {
						base = quad.materialInfo().sprite();
						baseTint = quad.materialInfo().tintIndex();
						found++;
					}
				}
			}
			result[i] = this.register(state, base, baseTint, overlay, overlayTint, fluid);
		}
		return result;
	}

	private Material register(
		final BlockState state, final TextureAtlasSprite base, final int baseTint, final @Nullable TextureAtlasSprite overlay, final int overlayTint, final boolean fluid
	) {
		float[] baseColor = new float[3];
		float coverage = average(base, baseColor);
		if (!fluid) {
			for (int i = 0; i < 3; i++) {
				baseColor[i] *= (float)Math.pow(HOLE_SHADE + (1.0F - HOLE_SHADE) * coverage, 2.2);
			}
		}
		float[] overlayColor = new float[3];
		float overlayCoverage = overlay == null ? 0.0F : average(overlay, overlayColor);
		int flags = 1 | (baseTint >= 0 ? BASE_TINTED : 0) | (overlay != null ? OVERLAY : 0) | (!fluid ? 0 : state.getLightEmission() > 0 ? GLOWING : FLUID);
		int[] entry = {origin(base), base.contents().width() | base.contents().height() << 16, overlay == null ? 0 : origin(overlay), flags};
		int id = this.add(entry);
		int layer = Math.max(baseTint, overlayTint);
		return new Material(id, baseColor, overlayColor, overlayCoverage, baseTint >= 0, layer < 0 ? null : this.blockColors.getTintSource(state, layer));
	}

	/** Position in the atlas as two 16-bit fractions, exact because atlas sizes are powers of two. */
	private static int origin(final TextureAtlasSprite sprite) {
		return Math.round(sprite.getU0() * 65536.0F) | Math.round(sprite.getV0() * 65536.0F) << 16;
	}

	/** Texture position within the sprite as two 16-bit fractions, where 65535 is the far edge. */
	private static int spritePosition(final TextureAtlasSprite sprite, final long packedUv) {
		float u = (UVPair.unpackU(packedUv) - sprite.getU0()) / (sprite.getU1() - sprite.getU0());
		float v = (UVPair.unpackV(packedUv) - sprite.getV0()) / (sprite.getV1() - sprite.getV0());
		return snap(u) | snap(v) << 16;
	}

	/** Atlas coordinates are inexact, so round to 256ths of the sprite first. */
	private static int snap(final float position) {
		return Math.clamp(Math.round(Math.round(position * 256.0F) / 256.0F * 65535.0F), 0, 0xFFFF);
	}

	/** Averages the opaque pixels in linear light, like the game's mipmaps, and returns how much of the sprite is opaque. */
	private static float average(final TextureAtlasSprite sprite, final float[] linear) {
		NativeImage image = ((SpriteContentsAccessor)sprite.contents()).getOriginalImage();
		int[] pixels = image.getPixels();
		int count = 0;
		for (int pixel : pixels) {
			if (pixel >>> 24 != 0) {
				for (int i = 0; i < 3; i++) {
					linear[i] += toLinear((pixel >> 16 - 8 * i & 0xFF) / 255.0F);
				}
				count++;
			}
		}
		for (int i = 0; i < 3 && count > 0; i++) {
			linear[i] /= count;
		}
		return count / (float)pixels.length;
	}

	private static float toLinear(final float srgb) {
		return (float)Math.pow(srgb, 2.2);
	}

	private static float toSrgb(final float linear) {
		return (float)Math.pow(linear, 1.0 / 2.2);
	}
}
