package varmax.speedgen;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.zip.CRC32;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** How players learn the seed: their game asks once, and a server that has the mod answers. Games without it never see any of this. Also runs on dedicated servers, so nothing here may touch the client. */
public final class LodNetwork {
	/** Raise when either message changes; other versions stay unanswered. */
	static final int VERSION = 1;
	private static final Logger LOGGER = LogUtils.getLogger();
	/** Everything that shapes the land; without the same files the player would see the wrong world. */
	private static final String[] LAND_FILES = {
		"worldgen/noise", "worldgen/density_function", "worldgen/noise_settings", "worldgen/multi_noise_biome_source_parameter_list", "worldgen/carver", "worldgen/material_rule", "worldgen/material_condition"
	};
	private static final String[] STRUCTURE_FILES = {
		"structure", "worldgen/structure", "worldgen/structure_set", "worldgen/template_pool", "worldgen/processor_list", "tags/worldgen/biome/has_structure"
	};

	private static @Nullable Answer answer;

	private record Answer(MinecraftServer server, CompletableFuture<ClientboundCustomPayloadPacket> packet) {
	}

	private LodNetwork() {
	}

	private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(final String name) {
		return new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("varmax_speedgen", name));
	}

	/** From a player whose game wants to draw LODs. */
	public record Hello(int version) implements CustomPacketPayload {
		public static final Type<Hello> TYPE = LodNetwork.type("hello");
		static final StreamCodec<FriendlyByteBuf, Hello> CODEC = CustomPacketPayload.codec((hello, buffer) -> buffer.writeVarInt(hello.version), buffer -> new Hello(buffer.readVarInt()));

		@Override
		public Type<Hello> type() {
			return TYPE;
		}
	}

	/** Enough to build the same land. Generators are listed by dimension. */
	public record World(long seed, boolean structures, Prints prints, CompoundTag generators) implements CustomPacketPayload {
		public static final Type<World> TYPE = LodNetwork.type("world");
		static final StreamCodec<FriendlyByteBuf, World> CODEC = CustomPacketPayload.codec(
			(world, buffer) -> buffer.writeLong(world.seed).writeBoolean(world.structures).writeLong(world.prints.land).writeLong(world.prints.structures).writeNbt(world.generators),
			buffer -> new World(buffer.readLong(), buffer.readBoolean(), new Prints(buffer.readLong(), buffer.readLong()), buffer.readNbt())
		);

		@Override
		public Type<World> type() {
			return TYPE;
		}
	}

	/** Checksums of the world generation files in use, which tell whether two games generate the same world from a seed. */
	record Prints(long land, long structures) {
		static Prints of(final ResourceManager files) {
			return new Prints(checksum(files, LAND_FILES), checksum(files, STRUCTURE_FILES));
		}
	}

	private static long checksum(final ResourceManager files, final String... directories) {
		CRC32 sum = new CRC32();
		for (String directory : directories) {
			for (Map.Entry<Identifier, Resource> file : new TreeMap<>(files.listResources(directory, name -> true)).entrySet()) {
				sum.update(file.getKey().toString().getBytes(StandardCharsets.UTF_8));
				try (InputStream content = file.getValue().open()) {
					sum.update(content.readAllBytes());
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
		}
		return sum.getValue();
	}

	/** Adds a message to the ones a packet knows; the others stay as they are. */
	public static <T> List<T> with(final List<T> known, final T added) {
		List<T> result = new ArrayList<>(known);
		result.add(added);
		return result;
	}

	public static CustomPacketPayload.TypeAndCodec<?, ?> hello() {
		return new CustomPacketPayload.TypeAndCodec<>(Hello.TYPE, Hello.CODEC);
	}

	public static CustomPacketPayload.TypeAndCodec<?, ?> world() {
		return new CustomPacketPayload.TypeAndCodec<>(World.TYPE, World.CODEC);
	}

	/** Any thread. The first question makes the server put the answer together, off its main thread as far as possible. */
	public static void answer(final Hello hello, final MinecraftServer server, final ServerGamePacketListenerImpl player) {
		if (hello.version != VERSION) {
			return;
		}
		CompletableFuture<ClientboundCustomPayloadPacket> packet;
		synchronized (LodNetwork.class) {
			if (answer == null || answer.server != server) {
				answer = new Answer(server, server.submit(() -> describe(server)).thenApplyAsync(
					world -> new ClientboundCustomPayloadPacket(new World(world.seed, world.structures, Prints.of(server.getResourceManager()), world.generators)), Util.backgroundExecutor()
				));
			}
			packet = answer.packet;
		}
		packet.whenComplete((ready, error) -> {
			if (error == null) {
				player.send(ready);
			} else {
				LOGGER.error("Could not tell players about this world, so they see no distant terrain", error);
			}
		});
	}

	private static World describe(final MinecraftServer server) {
		CompoundTag generators = new CompoundTag();
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator) {
				ChunkGenerator.CODEC.encodeStart(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), generator)
					.resultOrPartial(error -> LOGGER.warn("Players see no distant terrain in {}: {}", level.dimension().identifier(), error))
					.ifPresent(tag -> generators.put(level.dimension().identifier().toString(), tag));
			}
		}
		return new World(server.overworld().getSeed(), server.overworld().structureManager().shouldGenerateStructures(), new Prints(0L, 0L), generators);
	}

	/** The world is gone, so its answer should not stay in memory. */
	public static synchronized void forget(final MinecraftServer server) {
		if (answer != null && answer.server == server) {
			answer = null;
		}
	}
}
