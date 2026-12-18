package dev.vanadium.terrain;

import dev.vanadium.VanadiumMod;
import dev.vanadium.gravity.FireworkAttachmentAccess;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** A revision belongs to one play connection, across dimension changes. Only canonical columns acquire read tickets. */
public final class TerrainView {
	public interface Connection { TerrainView vanadium$terrainView(); }
	public interface Tracker { void vanadium$updateRemoteObservers(); }
	public interface ClientLevelView {
		@Nullable TerrainResolver vanadium$bindings();
		void vanadium$setBindings(@Nullable TerrainResolver bindings);
		Iterable<Entity> vanadium$loadedEntities();
		void vanadium$recenterIfRiding(Entity root);
		void vanadium$retainColumns(Set<Long> retained);
		boolean vanadium$receiveColumn(ChunkPos pos, Optional<ClientboundLevelChunkPacketData> data, List<TerrainLightView> light);
	}

	private static final StreamCodec<io.netty.buffer.ByteBuf, List<Long>> COLUMNS =
		ByteBufCodecs.LONG.apply(ByteBufCodecs.list(TerrainProjection.MAX_COLUMNS));

	/** The following vanilla dimension change is an ordinary step on the same terrain lattice. */
	public record Handoff(ResourceKey<Level> dimension) implements CustomPacketPayload {
		public static final Type<Handoff> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "terrain_handoff_v1"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Handoff> CODEC =
			ResourceKey.streamCodec(Registries.DIMENSION).map(Handoff::new, Handoff::dimension).cast();
		@Override public Type<Handoff> type() { return TYPE; }
	}

	public record Update(ResourceKey<Level> dimension, long revision, Optional<CompoundTag> layout,
			List<Long> columns, List<Long> retained) implements CustomPacketPayload {
		public static final Type<Update> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "terrain_view_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Update> CODEC = StreamCodec.composite(
			ResourceKey.streamCodec(Registries.DIMENSION), Update::dimension, ByteBufCodecs.VAR_LONG, Update::revision,
			ByteBufCodecs.OPTIONAL_COMPOUND_TAG, Update::layout, COLUMNS, Update::columns, COLUMNS, Update::retained, Update::new);
		@Override public Type<Update> type() { return TYPE; }
	}

	public record Column(ResourceKey<Level> dimension, long revision, long sequence, long position,
			Optional<ClientboundLevelChunkPacketData> data, List<TerrainLightView> light) implements CustomPacketPayload {
		public static final Type<Column> TYPE = new Type<>(Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "terrain_column_v2"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Column> CODEC = StreamCodec.composite(
			ResourceKey.streamCodec(Registries.DIMENSION), Column::dimension, ByteBufCodecs.VAR_LONG, Column::revision,
			ByteBufCodecs.VAR_LONG, Column::sequence, ByteBufCodecs.LONG, Column::position,
			ClientboundLevelChunkPacketData.STREAM_CODEC.apply(ByteBufCodecs::optional), Column::data,
			TerrainLightView.CODEC.apply(ByteBufCodecs.list(254)), Column::light, Column::new);
		@Override public Type<Column> type() { return TYPE; }
	}

	private long revision;
	private long sequence;
	private @Nullable ServerLevel level;
	private @Nullable TerrainResolver published;
	private @Nullable SectionPos lastSection;
	private TerrainResolver.@Nullable Frame lastFrame;
	private int lastRadius;
	private @Nullable TerrainManifest window;
	private @Nullable TerrainProjection projection;
	private boolean closed;
	private final Set<ChunkPos> dirty = new LinkedHashSet<>();
	private final Set<ChunkPos> lightDirty = new LinkedHashSet<>();
	private @Nullable Level receivedLevel;
	private @Nullable Handoff handoff;
	private Set<Long> subscribed = Set.of();
	private final Map<Long, Long> receivedSequence = new HashMap<>();
	private final Map<Integer, TerrainObserver> entityFrames = new HashMap<>();
	private final Set<ChunkMap.TrackedEntity> remotePairs = new HashSet<>();
	private @Nullable ServerPlayer observer;

	public void update(ServerPlayer player) {
		if (closed) return;
		if (refreshSubscriptions(player)) player.level().getChunkSource().chunkMap.move(player);
		if (projection == null) return;
		int remaining = send(player, published, dirty, 16, true);
		send(player, published, lightDirty, remaining, false);
	}

	/** ChunkMap can evaluate a pair after a teleport and before processing the player's chunk move. */
	public void beforeTrackingMove(ServerPlayer player) {
		if (projection == null || player.level() != level) return;
		var pos = player.blockPosition();
		if (lastSection.x() != SectionPos.blockToSectionCoord(pos.getX()) || lastSection.z() != SectionPos.blockToSectionCoord(pos.getZ())
			|| lastSection.y() != SectionPos.posToSectionCoord(player.getBoundingBox().getCenter().y)
			|| published.frameAt(GlobalPos.of(level.dimension(), pos)) != lastFrame) refreshSubscriptions(player);
	}

	private boolean refreshSubscriptions(ServerPlayer player) {
		observer = player;
		var current = player.level();
		var bindings = TerrainBlockAccess.bindings(current);
		boolean changedLevel = current != level;
		if (!changedLevel && bindings == published && bindings == null) return false;
		var pos = BlockPos.containing(player.getBoundingBox().getCenter());
		var frame = bindings == null || !bindings.hasPages() ? null : bindings.frameAt(GlobalPos.of(current.dimension(), pos));
		var section = SectionPos.of(pos);
		int radius = Math.clamp(Math.min(player.requestedViewDistance(), current.getServer().getPlayerList().getViewDistance()), 1, 4);
		if (changedLevel || bindings != published || frame != lastFrame || !section.equals(lastSection) || radius != lastRadius) {
			var next = frame == null ? null : bindings.nearby(frame.coordinates().local(pos));
			if (next != null || window != null) {
				var plan = next == null ? null : new TerrainProjection(next, next.resolver(), current.dimension(), frame.coordinates(), pos, radius);
				replace(player, next, plan, changedLevel || !Objects.equals(next, window));
			}
			level = current;
			if (changedLevel) entityFrames.clear();
			published = bindings;
			lastFrame = frame;
			lastSection = section;
			lastRadius = radius;
			boolean trackingChanged = window != null || next != null;
			window = next;
			return trackingChanged;
		}
		return false;
	}

	private int send(ServerPlayer player, TerrainResolver bindings, Set<ChunkPos> queue, int remaining, boolean blocks) {
		var current = player.level();
		for (var it = queue.iterator(); it.hasNext() && remaining > 0;) {
			var key = it.next();
			var column = projection.columns.get(key);
			if (!column.ready(current.getServer())) continue;
			var data = blocks ? Optional.of(column.snapshot(current, bindings)) : Optional.<ClientboundLevelChunkPacketData>empty();
			net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
				new Column(current.dimension(), revision, ++sequence, key.pack(), data, column.light(current, bindings)));
			it.remove();
			if (blocks) lightDirty.remove(key);
			remaining--;
		}
		return remaining;
	}

	private void replace(ServerPlayer player, @Nullable TerrainManifest layout, @Nullable TerrainProjection next, boolean reset) {
		var server = player.level().getServer();
		var store = TerrainStorage.of(server);
		if (next != null) for (var read : next.readers.keySet())
			if (projection == null || !projection.readers.containsKey(read)) store.watch(server, read, this);
		if (projection != null) for (var read : projection.readers.keySet())
			if (next == null || !next.readers.containsKey(read)) store.unwatch(server, read, this);
		var keep = new ArrayList<Long>();
		var columns = new ArrayList<Long>();
		dirty.retainAll(next == null ? Set.of() : next.columns.keySet());
		lightDirty.retainAll(next == null ? Set.of() : next.columns.keySet());
		if (next != null) next.columns.forEach((pos, column) -> {
			columns.add(pos.pack());
			if (!reset && projection != null && column.sameArea(projection.columns.get(pos))) keep.add(pos.pack());
			else dirty.add(pos);
		});
		projection = next;
		net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
			new Update(player.level().dimension(), ++revision, Optional.ofNullable(layout).map(TerrainManifest::save), columns, keep));
	}

	void changed(TerrainProjection.Read read, boolean light) {
		if (projection != null) (light ? lightDirty : dirty).addAll(projection.readers.get(read));
	}

	/** An existing pair can return to its native frame before vanilla finishes sending that chunk. */
	public @Nullable TerrainMovement observed(Entity entity, ServerPlayer player, boolean retainNative) {
		if (projection == null || level != player.level() || lastFrame == null) return null;
		var root = entity.getRootVehicle();
		var dimension = root.level().dimension();
		if (!projection.readers.containsKey(new TerrainProjection.Read(dimension, root.chunkPosition()))) return null;
		// The native seam renderer already handles entities when both endpoints occupy legacy strips.
		if (dimension == level.dimension() && published.legacy() != null && dimension == published.legacy().container().dimension())
			return null;
		var source = published.frameAt(GlobalPos.of(dimension, root.blockPosition()));
		if (source == null || source == lastFrame && !retainNative
			|| published.frameAt(GlobalPos.of(level.dimension(), player.blockPosition())) != lastFrame) return null;
		var motion = new TerrainMovement(source.coordinates(), lastFrame.coordinates());
		var center = root.getBoundingBox().getCenter();
		var at = BlockPos.containing(source == lastFrame ? center : motion.from().pointTo(motion.to(), center));
		var column = projection.columns.get(ChunkPos.containing(at));
		return column != null && column.visible(lastFrame.coordinates(), at) ? motion : null;
	}

	public void syncEntity(Entity entity, ServerPlayer player) {
		if (projection == null && entityFrames.isEmpty()) return;
		beforeTrackingMove(player);
		var previous = entityFrames.get(entity.getId());
		var next = observed(entity, player, false);
		// A rider and its own boost change canonical storage with the predicting client.
		if (next != null && (entity.getRootVehicle() == player.getRootVehicle() || entity instanceof FireworkAttachmentAccess boost
			&& player.getUUID().equals(boost.vanadium$boostedEntity()))) next = null;
		if (Objects.equals(next, previous == null ? null : previous.motion())) return;
		if (next == null) {
			var source = TerrainMovement.source(entity.getRootVehicle());
			var nativeFrame = source == null ? previous.motion().from() : source.coordinates();
			next = new TerrainMovement(nativeFrame, nativeFrame);
		}
		var update = new TerrainObserver(player.level().dimension(), entity.getId(), entity.getUUID(), next);
		remember(update);
		ServerPlayNetworking.send(player, update);
	}

	public void forgetEntity(int id) { entityFrames.remove(id); }

	public void prepare(@Nullable Handoff handoff) { this.handoff = handoff; }
	public boolean steppingInto(Level level) { return handoff != null && handoff.dimension() == level.dimension(); }

	void updateRemote(ChunkMap.TrackedEntity tracker, Level source) {
		if (observer != null && observer.level() != source && level == observer.level()) tracker.updatePlayer(observer);
	}

	public void pairedAcrossLevels(ChunkMap.TrackedEntity tracker) { remotePairs.add(tracker); }
	public void unpaired(ChunkMap.TrackedEntity tracker, int id) {
		remotePairs.remove(tracker);
		forgetEntity(id);
	}

	/** A respawn replaces the client entity map, even for pairs still visible from the new level. */
	public void removeRemotePairs(ServerPlayer player) {
		for (var tracker : List.copyOf(remotePairs)) tracker.removePlayer(player);
	}

	public @Nullable TerrainMovement entityFrame(int id, java.util.UUID uuid) {
		var frame = entityFrames.get(id);
		return frame != null && frame.uuid().equals(uuid) ? frame.motion() : null;
	}

	private void remember(TerrainObserver update) {
		if (update.motion().from().equals(update.motion().to())) forgetEntity(update.id());
		else entityFrames.put(update.id(), update);
	}

	public void receive(Level current, TerrainObserver update) {
		if (current != receivedLevel || current.dimension() != update.dimension()) return;
		var previous = entityFrame(update.id(), update.uuid());
		var entity = current.getEntity(update.id());
		remember(update);
		if (entity == null || !entity.getUUID().equals(update.uuid())) return; // Pairing data follows.
		var displayed = previous == null ? TerrainMovement.source(entity) : null;
		var from = previous != null ? previous.to() : displayed != null ? displayed.coordinates() : update.motion().from();
		if (!from.equals(update.motion().to())) new TerrainMovement(from, update.motion().to()).turnEntity(entity);
	}

	public void release() {
		closed = true;
		if (observer != null) removeRemotePairs(observer);
		observer = null;
		if (projection != null) {
			var server = level.getServer();
			for (var read : projection.readers.keySet()) TerrainStorage.of(server).unwatch(server, read, this);
		}
		dirty.clear();
		lightDirty.clear();
		entityFrames.clear();
		projection = null;
		lastFrame = null;
		lastSection = null;
		published = null;
		level = null;
		window = null;
	}

	/** Vanilla can replace or clear its ClientLevel without a subsequent terrain packet. Keep the revision watermark. */
	public void clientLevelChanged(@Nullable Level next) {
		if (receivedLevel == null || receivedLevel == next) return;
		var previous = (ClientLevelView) receivedLevel;
		previous.vanadium$setBindings(null);
		previous.vanadium$retainColumns(Set.of());
		entityFrames.clear();
		receivedSequence.clear();
		subscribed = Set.of();
		receivedLevel = null;
	}

	/** The watermark belongs to the listener; the resolver belongs to the particular ClientLevel. */
	public void receive(Level current, Update update) {
		if (update.revision() <= revision || current.dimension() != update.dimension()) return;
		var bindings = update.layout().map(tag -> {
			if (tag.getListOrEmpty("pages").size() > 48) throw new IllegalArgumentException("Oversized terrain view");
			return TerrainManifest.load(tag).resolver();
		});
		var client = (ClientLevelView) current;
		clientLevelChanged(current);
		subscribed = Set.copyOf(update.columns());
		var keep = new HashSet<>(update.retained());
		keep.retainAll(subscribed);
		client.vanadium$retainColumns(receivedLevel == current ? keep : Set.of());
		client.vanadium$setBindings(bindings.orElse(null));
		receivedLevel = current;
		receivedSequence.clear();
		revision = update.revision();
	}

	public void receive(Level current, Column column) {
		if (current != receivedLevel || current.dimension() != column.dimension() || column.revision() != revision
			|| !subscribed.contains(column.position()) || column.sequence() <= receivedSequence.getOrDefault(column.position(), 0L)) return;
		if (((ClientLevelView) current).vanadium$receiveColumn(ChunkPos.unpack(column.position()), column.data(), column.light()))
			receivedSequence.put(column.position(), column.sequence());
	}

	public static @Nullable TerrainResolver bindings(Level level) {
		return level instanceof ClientLevelView client ? client.vanadium$bindings() : TerrainBlockAccess.bindings(level);
	}
}
