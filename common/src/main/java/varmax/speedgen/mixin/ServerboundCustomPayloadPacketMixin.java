package varmax.speedgen.mixin;

import java.util.List;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import varmax.speedgen.LodNetwork;

@Mixin(ServerboundCustomPayloadPacket.class)
abstract class ServerboundCustomPayloadPacketMixin {
	@ModifyArg(
		method = "<clinit>",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;codec(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;")
	)
	private static List<CustomPacketPayload.TypeAndCodec<?, ?>> speedgen$addHello(final List<CustomPacketPayload.TypeAndCodec<?, ?>> known) {
		return LodNetwork.with(known, LodNetwork.hello());
	}
}
