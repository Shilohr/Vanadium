package dev.vanadium.network;

import dev.vanadium.VanadiumMod;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Registry and play-packet identities changed together; both peers must run the same release. */
public final class VersionHandshake {
	public static final Identifier CHANNEL = Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "version");
	public static final String VERSION = FabricLoader.getInstance().getModContainer(VanadiumMod.MOD_ID)
		.orElseThrow().getMetadata().getVersion().getFriendlyString();

	private VersionHandshake() {}

	public static FriendlyByteBuf version() {
		return new FriendlyByteBuf(Unpooled.buffer()).writeUtf(VERSION, 128);
	}

	public static void registerServer() {
		ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) ->
			sender.sendPacket(CHANNEL, version()));
		ServerLoginNetworking.registerGlobalReceiver(CHANNEL, (server, handler, understood, response, synchronizer, sender) -> {
			boolean matching = false;
			if (understood) {
				try { matching = VERSION.equals(response.readUtf(128)) && !response.isReadable(); }
				catch (RuntimeException invalid) { /* Reject malformed or incompatible responses below. */ }
			}
			if (!matching) handler.disconnect(Component.literal(
				"This server requires Vanadium " + VERSION + " on both client and server. Replace Cubism with the matching Vanadium release."));
		});
	}
}
