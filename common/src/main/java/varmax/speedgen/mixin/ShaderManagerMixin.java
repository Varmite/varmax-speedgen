package varmax.speedgen.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Lets Sodium's chunks dissolve: they keep exactly the pixels that lod.fsh gives up. Added to its shader while loading, so nothing changes unless SPEEDGEN_DISSOLVE is set. */
@Mixin(ShaderManager.class)
abstract class ShaderManagerMixin {
	@Unique
	private static final String speedgen$VERTEX = """
		#ifdef SPEEDGEN_DISSOLVE
		layout(std140) uniform LodMask {
		    uvec4 Chunks[1024];
		    ivec4 Camera;
		};
		layout(location = 4) flat out float v_Taken;
		#endif

		""";
	/** Rounds to the chunk, as the camera's block may differ by one from Sodium's. */
	@Unique
	private static final String speedgen$TAKEN = """
		#ifdef SPEEDGEN_DISSOLVE
		    ivec2 lodChunk = ((ivec2(floor(translation.xz - u_CameraOffset.xz)) + Camera.xz + 8) >> 4) & 127;
		    int lodIndex = lodChunk.x * 128 + lodChunk.y;
		    uint lodTaken = (Chunks[lodIndex >> 4][(lodIndex >> 2) & 3] >> uint((lodIndex & 3) * 8)) & 255u;
		    v_Taken = lodTaken == 0u ? 255.0 : float(lodTaken);
		#endif
		""";
	@Unique
	private static final String speedgen$FRAGMENT = """
		#ifdef SPEEDGEN_DISSOLVE
		layout(location = 4) flat in float v_Taken;
		#endif

		void main() {
		#ifdef SPEEDGEN_DISSOLVE
		    if (fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) * 255.0 >= v_Taken) {
		        discard;
		    }
		#endif
		""";

	@ModifyExpressionValue(method = "loadShader", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/resources/Resource;readAllAsString()Ljava/lang/String;"))
	private static String speedgen$dissolve(final String source, @Local(argsOnly = true) final Identifier location) {
		if (!location.getNamespace().equals("sodium") || !location.getPath().startsWith("shaders/blocks/block_layer_opaque.")) {
			return source;
		}
		if (location.getPath().endsWith(".fsh")) {
			return source.replace("void main() {", speedgen$FRAGMENT);
		}
		int end = source.lastIndexOf('}');
		return source.substring(0, end).replace("void main() {", speedgen$VERTEX + "void main() {") + speedgen$TAKEN + source.substring(end);
	}
}
