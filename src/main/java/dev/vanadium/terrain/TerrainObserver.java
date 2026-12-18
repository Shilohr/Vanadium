package dev.vanadium.terrain;

import dev.vanadium.VanadiumMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.UUID;

/** Sent before pairing or motion when an observer's frame changes. Vanilla's wire positions stay canonical. */
public record TerrainObserver(ResourceKey<Level> dimension, int id, UUID uuid, TerrainMovement motion) implements CustomPacketPayload {
	private static final StreamCodec<RegistryFriendlyByteBuf, TerrainFrame> FRAME = StreamCodec.composite(
		ByteBufCodecs.stringUtf8(5).map(TerrainFace::valueOf, TerrainFace::name), TerrainFrame::face,
		StreamCodec.composite(ByteBufCodecs.LONG, TerrainAddress.Cell::x, ByteBufCodecs.LONG, TerrainAddress.Cell::y,
			ByteBufCodecs.LONG, TerrainAddress.Cell::z, TerrainAddress.Cell::new), TerrainFrame::anchor,
		BlockPos.STREAM_CODEC, TerrainFrame::origin, TerrainFrame::new);
	public static final Type<TerrainObserver> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "terrain_entity_frame_v1"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TerrainObserver> CODEC = StreamCodec.composite(
		ResourceKey.streamCodec(Registries.DIMENSION), TerrainObserver::dimension, ByteBufCodecs.VAR_INT, TerrainObserver::id,
		UUIDUtil.STREAM_CODEC, TerrainObserver::uuid,
		StreamCodec.composite(FRAME, TerrainMovement::from, FRAME, TerrainMovement::to, TerrainMovement::new),
		TerrainObserver::motion, TerrainObserver::new);
	@Override public Type<TerrainObserver> type() { return TYPE; }
}
