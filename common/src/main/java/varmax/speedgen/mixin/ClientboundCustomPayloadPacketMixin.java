package varmax.speedgen.mixin;

import java.util.List;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import varmax.speedgen.LodNetwork;

@Mixin(ClientboundCustomPayloadPacket.class)
abstract class ClientboundCustomPayloadPacketMixin {
	/** The first codec is the one for play, the second for joining. */
	@ModifyArg(
		method = "<clinit>",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;codec(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;", ordinal = 0)
	)
	private static List<CustomPacketPayload.TypeAndCodec<?, ?>> speedgen$addWorld(final List<CustomPacketPayload.TypeAndCodec<?, ?>> known) {
		return LodNetwork.with(known, LodNetwork.world());
	}
}
