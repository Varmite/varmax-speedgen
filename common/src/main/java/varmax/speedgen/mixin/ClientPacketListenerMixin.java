package varmax.speedgen.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodNetwork;
import varmax.speedgen.LodRemote;

@Mixin(ClientCommonPacketListenerImpl.class)
abstract class ClientPacketListenerMixin {
	/** Still on the network thread. */
	@Inject(method = "handleCustomPayload(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V", at = @At("HEAD"), cancellable = true)
	private void speedgen$receive(final ClientboundCustomPayloadPacket packet, final CallbackInfo ci) {
		if (packet.payload() instanceof LodNetwork.World world && (Object)this instanceof ClientPacketListener listener) {
			ci.cancel();
			Minecraft.getInstance().execute(() -> LodRemote.receive(world, listener));
		}
	}
}
