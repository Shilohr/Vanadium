package dev.vanadium.space;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.seam.TrackedEntities;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** One authoritative ephemeris and clock for all body dimensions. Face storage remains local to each body. */
public final class CelestialWorld {
	public static final ResourceKey<Level> MOON = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("vanadium_worlds", "moon"));
	private static final Map<MinecraftServer, CelestialSystem> SYSTEMS = new WeakHashMap<>();
	private static volatile @Nullable CelestialSystem client;
	private static final ClientPredictionClock clientPrediction = new ClientPredictionClock();
	private static long clientFrameRevision;

	private CelestialWorld() {}

	public static void initialize(ServerLevel level) {
		ServerLevel overworld = level.getServer().overworld();
		if (overworld == null || SeamLayout.of(overworld) == null) return;
		CelestialSystem system = SYSTEMS.computeIfAbsent(level.getServer(), s -> SolarWorld.draft(overworld) == null
			? CelestialSettings.of(overworld).system : new DynamicCelestialSystem(SolarWorld.draft(overworld)));
		if (level.getChunkSource().getGenerator() instanceof LunarChunkGenerator lunar) {
			lunar.configure(system);
		}
	}

	public static @Nullable CelestialSystem of(Level level) {
		return level instanceof ServerLevel server ? SYSTEMS.get(server.getServer()) : client;
	}

	public static void setClient(@Nullable CelestialSystem system) {
		if (client != system) clientFrameRevision++;
		client = system;
		SeamLayout.setClientMoon(system == null ? null : SeamLayout.moon(system.moonRadius, system.moonRounding));
		if (system instanceof DynamicCelestialSystem dynamic) {
			var home = SeamLayout.clientPlanet();
			if (home != null) home.configureBody(dynamic.simulation().initial().body("home"));
			for (var b : dynamic.simulation().bodies()) if (b.definition.landable() && !b.id().equals("home"))
				SeamLayout.ensureClientBody(SolarWorld.dimension(b.id()), b.definition);
			for (var event : dynamic.simulation().events()) for (var b : event.sources())
				if (b.definition.landable() && !b.id().equals("home")) SeamLayout.ensureClientBody(SolarWorld.dimension(b.id()), b.definition);
		}
	}

	public static void clear(MinecraftServer server) { SYSTEMS.remove(server); }
	public static void install(MinecraftServer server, CelestialSystem system) { SYSTEMS.put(server, system); }

	public static void receiveLayers(CubeNetworking.PlanetLayersPayload layers) {
		if (!(client instanceof DynamicCelestialSystem dynamic)) return;
		var body = dynamic.simulation().initial().body(layers.id());
		var settings = dev.vanadium.worldgen.CubeSettings.DEFAULT.withDiameterChunks((int) (body.radius() / 8))
			.withEdgeRounding((int) body.rounding()).withLayerDepths(layers.deepslate(), layers.core());
		SeamLayout.setClientBody(SolarWorld.dimension(body.id()), SeamLayout.planet(settings, body));
	}

	public static void receiveSimulation(String json, double clock) {
		var simulation = dev.vanadium.space.simulation.SimulationJson.simulation(json);
		if (client instanceof DynamicCelestialSystem dynamic) {
			dynamic.simulation().synchronize(simulation);
			setClient(dynamic);
		} else setClient(new DynamicCelestialSystem(simulation));
		clientPrediction.synchronize(clock, simulation.ticks());
		clientFrameRevision++;
	}
	public static long clientFrameRevision() { return clientFrameRevision; }

	public static void clientTick(Level level) {
		if (client instanceof DynamicCelestialSystem dynamic) {
			double target = clientPrediction.advance(clockTicks(level));
			long deadline = System.nanoTime() + 4_000_000;
			if (target >= dynamic.simulation().ticks()) dynamic.simulation().advanceTo(target, 8192, () -> System.nanoTime() >= deadline);
		}
	}

	public static void registerCommands() {
		net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) ->
			dispatcher.register(net.minecraft.commands.Commands.literal("celestial")
				.requires(net.minecraft.commands.Commands.hasPermission(net.minecraft.commands.CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.executes(command -> {
					var system = of(command.getSource().getLevel());
					if (system == null) return 0;
					if (system instanceof DynamicCelestialSystem dynamic) {
						command.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
							"Simulation: " + String.format(java.util.Locale.ROOT, "%.1f", dynamic.simulation().ticks())
							+ " ticks; " + dynamic.simulation().bodies().size() + " bodies; "
							+ dynamic.simulation().sequence() + " impacts. /celestial body <id> to land."), false);
						for (var b : dynamic.simulation().bodies()) command.getSource().sendSuccess(() ->
							net.minecraft.network.chat.Component.literal(b.id() + ": " + b.definition.name() + ", radius " +
								String.format(java.util.Locale.ROOT, "%.1f", b.radius())), false);
						return 1;
					}
					double solarDay = 1 / (1 / system.spinPeriod - 1 / system.year);
					command.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(String.format(java.util.Locale.ROOT,
						"Solar day: %,.0f ticks. Year: %.1f shared days. Moon: %d blocks wide, %d-block rounding, 1/6 gravity, orbit radius %.0f blocks.",
						solarDay, system.yearDays, system.moonRadius * 2, system.moonRounding, system.lunarRadius)), false);
					return 1;
				})
				.then(net.minecraft.commands.Commands.literal("moon").executes(command -> MoonLanding.teleport(command.getSource())))
				.then(net.minecraft.commands.Commands.literal("body").then(net.minecraft.commands.Commands.argument("id",
					net.minecraft.commands.arguments.StringArgument.word()).suggests(net.minecraft.commands.suggestions.SuggestionProviders.serverOnly((server, input, builder) -> {
						var world = SolarWorld.of(server);
						if (world != null) for (var b : world.simulation().bodies()) if (b.definition.landable()) builder.suggest(b.id());
						return builder.buildFuture();
					})).executes(command -> MoonLanding.teleport(command.getSource(),
						net.minecraft.commands.arguments.StringArgument.getString(command, "id")))))
				.then(net.minecraft.commands.Commands.literal("year").then(net.minecraft.commands.Commands.argument("days",
					net.minecraft.commands.arguments.DoubleArgument.doubleArg(32, 1000000)).executes(command -> {
						MinecraftServer server = command.getSource().getServer();
						if (of(server.overworld()) == null) return 0;
						if (of(server.overworld()) instanceof DynamicCelestialSystem) {
							command.getSource().sendFailure(net.minecraft.network.chat.Component.literal("This system's orbital periods emerge from gravity. Use /time to control its shared clock."));
							return 0;
						}
						CelestialSettings settings = CelestialSettings.of(server.overworld());
						settings.setYearDays(net.minecraft.commands.arguments.DoubleArgument.getDouble(command, "days"));
						SYSTEMS.put(server, settings.system);
						for (var player : server.getPlayerList().getPlayers()) {
							net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, payload(settings.system));
						}
						command.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
							"Year set to " + settings.system.yearDays + " Minecraft days; celestial frames resynchronized."), true);
						return 1;
					})))));
	}

	public static dev.vanadium.network.CubeNetworking.CelestialPayload payload(CelestialSystem system) {
		return new dev.vanadium.network.CubeNetworking.CelestialPayload(system.planetRadius, system.planetRounding, system.seed,
			system.yearDays, system.phaseDays, system.moonOrbit(), system.rotationPeriodScale);
	}

	public static CelestialSystem.Body body(SeamLayout layout) {
		return layout.body;
	}

	public static @Nullable ClockInstance clock(Level level) {
		return level.dimensionType().defaultClock().map(c -> level.clockManager().getInstance(c)).orElse(null);
	}

	public static double ticks(Level level) {
		CelestialSystem system = of(level);
		if (system instanceof DynamicCelestialSystem dynamic) return dynamic.simulation().ticks();
		return clockTicks(level);
	}

	public static double clockTicks(Level level) {
		ClockInstance clock = clock(level);
		return clock == null ? 0 : clock.totalTicks() + clock.partialTick();
	}

	public static double rate(Level level) {
		if (level instanceof ServerLevel server && !server.getServer().getGlobalGameRules().get(net.minecraft.world.level.gamerules.GameRules.ADVANCE_TIME)) return 0;
		ClockInstance clock = clock(level);
		return clock == null || clock.isPaused() ? 0 : clock.rate();
	}

	public static Vec3 local(SeamLayout layout, Vec3 storage) {
		int face = layout.regionOfX(Mth.floor(storage.x));
		return layout.cubeOffset(face, storage.x, storage.y, storage.z);
	}

	/** All remote bodies can be rendered without loading their terrain. Ownership changes well above the build limit. */
	public static void tick(ServerLevel level) {
		SeamLayout layout = SeamLayout.of(level);
		CelestialSystem system = of(level);
		if (layout == null || layout.nether || system == null) return;
		var body = body(layout);
		if (system instanceof DynamicCelestialSystem dynamic) {
			tickDynamic(level, layout, dynamic);
			return;
		}
		var other = layout.moon ? CelestialSystem.Body.PLANET : CelestialSystem.Body.MOON;
		ServerLevel destination = level.getServer().getLevel(layout.moon ? Level.OVERWORLD : MOON);
		SeamLayout target = destination == null ? null : SeamLayout.of(destination);
		if (target == null) return;
		double ticks = ticks(level);
		double boundary = system.moonTransferRadius();
		for (Entity entity : TrackedEntities.snapshot(level)) {
			if (!canTransfer(entity, layout)) continue;
			Vec3 local = local(layout, entity.getBoundingBox().getCenter());
			Vec3 next = system.relativePosition(other, body, local, ticks);
			if (layout.moon ? local.length() < boundary * LunarOrbit.EXIT_HYSTERESIS : next.length() > boundary) continue;
			transfer(entity, destination, layout, target, system, ticks);
		}
	}

	private static boolean canTransfer(Entity entity, SeamLayout layout) {
		return !entity.isRemoved() && !entity.isPassenger()
			&& !(entity instanceof dev.vanadium.gravity.FireworkAttachmentAccess boost && boost.vanadium$boostedEntity() != null)
			&& layout.regionAt(Mth.floor(entity.getX()), Mth.floor(entity.getZ())) == SeamLayout.SPACE;
	}

	public static void transfer(Entity entity, ServerLevel destination, SeamLayout layout, SeamLayout target,
			CelestialSystem system, double ticks) {
		transfer(entity, destination, member -> transition(member, destination, layout, target, system, ticks));
	}

	/** Capture the whole graph in its source frame before vanilla copies the root and recursively remounts riders. */
	public static void transfer(Entity entity, ServerLevel destination, java.util.function.Function<Entity, TeleportTransition> pose) {
		var passengers = new ArrayList<Entity>();
		entity.getIndirectPassengers().forEach(passengers::add);
		var transitions = new ArrayList<TeleportTransition>();
		for (Entity passenger : passengers) transitions.add(pose.apply(passenger).transitionAsPassenger());
		// Attached rockets are not passengers. Carry them with their rider rather than testing their
		// hand-offset position against a different boundary or leaving them in the old body frame.
		var riders = new java.util.HashSet<java.util.UUID>();
		riders.add(entity.getUUID());
		for (Entity passenger : passengers) riders.add(passenger.getUUID());
		var boosts = new ArrayList<Entity>();
		var boostTransitions = new ArrayList<TeleportTransition>();
		((ServerLevel) entity.level()).getAllEntities().forEach(candidate -> {
			if (!candidate.isRemoved() && candidate instanceof dev.vanadium.gravity.FireworkAttachmentAccess boost
				&& riders.contains(boost.vanadium$boostedEntity())) {
				boosts.add(candidate);
				boostTransitions.add(pose.apply(candidate));
			}
		});
		if (entity.teleport(pose.apply(entity)) == null) return;
		for (int i = 0; i < passengers.size(); i++) {
			Entity arrived = destination.getEntity(passengers.get(i).getUUID());
			if (arrived != null) arrived.teleport(transitions.get(i));
		}
		for (int i = 0; i < boosts.size(); i++) boosts.get(i).teleport(boostTransitions.get(i));
	}

	private static TeleportTransition transition(Entity entity, ServerLevel destination, SeamLayout layout, SeamLayout target,
			CelestialSystem system, double ticks) {
		var from = body(layout);
		var to = body(target);
		Vec3 local = local(layout, entity.getBoundingBox().getCenter());
		Vec3 next = system.relativePosition(to, from, local, ticks);
		double halfHeight = entity.getBbHeight() / 2.0;
		Vec3 position = next.add(SeamLayout.SPACE_X + 0.5, target.centerY + 0.5 - halfHeight, 0.5);
		Vec3 velocity = system.transferVelocity(from, to, local, entity.getDeltaMovement(), ticks, rate(entity.level()));
		Quaterniond turn = system.rotation(to, ticks).conjugate().mul(system.rotation(from, ticks));
		Vec3 look = CelestialSystem.rotate(turn, entity.getLookAngle());
		float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
		float pitch = (float) Math.toDegrees(-Math.asin(Math.clamp(look.y, -1, 1)));
		if (entity instanceof net.minecraft.server.level.ServerPlayer player) {
			net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
				new dev.vanadium.network.CubeNetworking.BodyTransferPayload(target.body.id(), ticks, position, velocity));
		}
		return new TeleportTransition(destination, position, velocity, yaw, pitch, arrived -> {
			((GravityEntityAccess) arrived).vanadium$setSpaceFace(-1);
			arrived.resetFallDistance();
		});
	}

	private static void tickDynamic(ServerLevel level, SeamLayout layout, DynamicCelestialSystem system) {
		var world = SolarWorld.of(level.getServer());
		if (world == null || !system.active(layout.body)) return;
		double ticks = ticks(level);
		for (var entity : TrackedEntities.snapshot(level)) {
			if (!canTransfer(entity, layout)) continue;
			Vec3 local = local(layout, entity.getBoundingBox().getCenter());
			var best = system.transferDestination(layout.body, local, ticks);
			if (!best.equals(layout.body)) {
				ServerLevel destination = world.ensureLevel(best.id());
				transfer(entity, destination, layout, SeamLayout.of(destination), system, ticks);
			}
		}
	}

	/** Fictitious forces act in orbit; the supported surface retains Minecraft's original gravity. */
	public static Vec3 acceleration(Entity entity, SeamLayout layout) {
		int region = layout.regionOfX(Mth.floor(entity.getX()));
		return acceleration(entity, layout, region, local(layout, entity.getBoundingBox().getCenter()));
	}

	public static Vec3 acceleration(Entity entity, SeamLayout layout, int region, Vec3 p) {
		CelestialSystem system = of(entity.level());
		if (system == null || layout.nether || entity.onGround()) return Vec3.ZERO;
		double blend = layout.gravity.spaceWeight(p.x, p.y, p.z);
		if (blend == 0) return Vec3.ZERO;
		Vec3 v = entity.getDeltaMovement();
		var physics = ((GravityEntityAccess) entity).vanadium$physicsFrame();
		if (physics != null) {
			var rotated = physics.transform(new org.joml.Vector3f((float) v.x, (float) v.y, (float) v.z));
			v = new Vec3(rotated.x, rotated.y, rotated.z);
		}
		v = SeamInteraction.rotate(layout.rotation(region), v);
		Vec3 force = system.frameAcceleration(body(layout), p, v, ticks(entity.level()), rate(entity.level())).scale(blend);
		int[] m = layout.rotation(region);
		return new Vec3(m[0] * force.x + m[3] * force.y + m[6] * force.z,
			m[1] * force.x + m[4] * force.y + m[7] * force.z,
			m[2] * force.x + m[5] * force.y + m[8] * force.z);
	}
}
