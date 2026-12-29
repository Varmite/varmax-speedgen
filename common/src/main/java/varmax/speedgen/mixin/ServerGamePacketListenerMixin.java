package varmax.speedgen.mixin;

import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import varmax.speedgen.LodNetwork;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerMixin {
	@Shadow
	public ServerPlayer player;
	/** One answer per connection, so nobody can keep the server busy with questions. */
	@Unique
	private boolean speedgen$answered;

	/** Still on the network thread. */
	@Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
	private void speedgen$answer(final ServerboundCustomPayloadPacket packet, final CallbackInfo ci) {
		if (packet.payload() instanceof LodNetwork.Hello hello) {
			ci.cancel();
			if (!this.speedgen$answered) {
				this.speedgen$answered = true;
				LodNetwork.answer(hello, this.player.level().getServer(), (ServerGamePacketListenerImpl)(Object)this);
			}
		}
	}
}
