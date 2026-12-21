package dev.vanadium.space.simulation;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/** One deterministic, shared-clock simulation. UI playback changes the work budget, never the physical step. */
public final class SolarSimulation {
	public static final int MAX_BODIES = 128;
	private static final double MIN_STEP = 1.0 / 65536;
	private final SystemDefinition initial;
	private final Set<String> initialIds;
	// Membership changes only at impacts or restore. A retained list keeps the same members across those boundaries.
	private List<OrbitalBody> bodies;
	private final ArrayList<ImpactEvent> events = new ArrayList<>();
	private final Map<String, Integer> latestSourceEvent = new HashMap<>();
	private List<ImpactEvent> eventSnapshot;
	private double ticks;
	private long sequence;

	public SolarSimulation(SystemDefinition definition) {
		initial = definition;
		initialIds = definition.bodies().stream().map(BodyDefinition::id).collect(Collectors.toUnmodifiableSet());
		bodies = definition.bodies().stream().map(OrbitalBody::new).sorted(Comparator.comparing(OrbitalBody::id)).toList();
	}

	/** Start a snapshot with just the current physical state; the caller selects the needed receipts. */
	private SolarSimulation(SolarSimulation source) {
		initial = source.initial;
		initialIds = source.initialIds;
		ticks = source.ticks;
		sequence = source.sequence;
		bodies = source.bodies.stream().map(OrbitalBody::copy).toList();
	}

	public SystemDefinition initial() { return initial; }
	public double ticks() { return ticks; }
	public long sequence() { return sequence; }
	public List<OrbitalBody> bodies() { return bodies; }
	public List<ImpactEvent> events() {
		if (eventSnapshot == null) eventSnapshot = List.copyOf(events);
		return eventSnapshot;
	}
	public OrbitalBody body(String id) {
		for (var body : bodies) if (body.id().equals(id)) return body;
		return null;
	}
	public OrbitalBody star() { return bodies.stream().filter(b -> b.definition.kind() == BodyDefinition.Kind.STAR).findFirst().orElseThrow(); }

	private enum MoonRepair { LANDING, STALE_PRESET, LEGACY_FIT }

	/** The landing command can also repair a customized Moon that still lacks clearance. */
	public boolean repairMoonOrbit() {
		return repairMoonOrbit(MoonRepair.LANDING);
	}

	/** On load, require evidence of the old editor bug or its one-time clearance repair. */
	public boolean upgradeMoonOrbit(boolean previouslyRepaired) {
		return repairMoonOrbit(previouslyRepaired ? MoonRepair.LEGACY_FIT : MoonRepair.STALE_PRESET);
	}

	private boolean repairMoonOrbit(MoonRepair reason) {
		var home = body("home");
		var moon = body("moon");
		if (home == null || moon == null || !initialIds.contains("moon")
			|| moon.definition.kind() != BodyDefinition.Kind.MOON || !moon.definition.parent().equals("home")) return false;
		var original = initial.body("moon");
		var parent = initial.body("home");
		if (original.position().distanceTo(parent.position()) >= MoonOrbits.minimum(parent, original) - 1e-6) return false;
		if (reason == MoonRepair.LEGACY_FIT) {
			if (!MoonOrbits.legacyFit(currentMotion(home), currentMotion(moon))) return false;
		} else {
			if (moon.position.distanceTo(home.position) >= MoonOrbits.minimum(home.definition, moon.definition) - 1e-6) return false;
			if (reason == MoonRepair.STALE_PRESET && !MoonOrbits.hasPresetMotion(parent, original)) return false;
		}

		var fit = MoonOrbits.fit(currentMotion(home), currentMotion(moon), bodies.stream().map(SolarSimulation::currentMotion).toList());
		moon.position = fit.position();
		moon.velocity = fit.velocity();
		return true;
	}

	private static BodyDefinition currentMotion(OrbitalBody body) {
		var b = body.definition;
		return b.withMotion(body.position, body.velocity, b.spin(), b.orientation());
	}

	public OrbitalBody latestSource(String id) {
		var index = latestSourceEvent.get(id);
		if (index != null) {
			for (var source : events.get(index).sources()) if (source.id().equals(id)) return source;
		}
		return null;
	}

	public SolarSimulation copy() {
		var copy = new SolarSimulation(this);
		copy.events.addAll(events);
		copy.latestSourceEvent.putAll(latestSourceEvent);
		copy.eventSnapshot = eventSnapshot;
		return copy;
	}

	public void synchronize(SolarSimulation other) {
		if (other != this) restore(other.ticks, other.sequence, other.bodies, other.events);
	}

	/**
	 * Only current states and the receipts that the client still needs go over the wire: the last four events plus,
	 * for each observed body, the newest event that has it as a source. Older bounces of the same body are not
	 * needed for lineage resolution (only its newest source state is used), and retaining them
	 * made every routine snapshot grow with the complete history. The save keeps every event.
	 */
	public SolarSimulation networkSnapshot(java.util.Set<String> observers) {
		var snapshot = new SolarSimulation(this);
		int start = Math.max(0, events.size() - 4);
		var keep = new java.util.TreeSet<Integer>();
		for (int i = start; i < events.size(); i++) keep.add(i);
		for (String id : observers) {
			var index = latestSourceEvent.get(id);
			if (index != null) keep.add(index);
		}
		for (int i : keep) snapshot.appendEvent(events.get(i));
		return snapshot;
	}

	void restore(double ticks, long sequence, List<OrbitalBody> states, List<ImpactEvent> history) {
		if (!Double.isFinite(ticks) || ticks < 0 || sequence < 0 || states.size() > MAX_BODIES || states.isEmpty())
			throw new IllegalArgumentException("Invalid simulation state");
		var ids = new HashSet<String>();
		for (var state : states) if (!ids.add(state.id())) throw new IllegalArgumentException("Duplicate live body");
		if (states.stream().filter(b -> b.definition.kind() == BodyDefinition.Kind.STAR).count() != 1)
			throw new IllegalArgumentException("Missing or duplicate star");
		this.ticks = ticks;
		this.sequence = sequence;
		bodies = states.stream().map(OrbitalBody::copy).sorted(Comparator.comparing(OrbitalBody::id)).toList();
		events.clear();
		latestSourceEvent.clear();
		eventSnapshot = null;
		history.forEach(this::appendEvent);
	}

	private void appendEvent(ImpactEvent event) {
		int index = events.size();
		events.add(event);
		for (var source : event.sources()) latestSourceEvent.put(source.id(), index);
		eventSnapshot = null;
	}

	public int advanceTo(double target, int budget) { return advanceTo(target, budget, () -> false); }

	/** Stops on a deterministic substep boundary. Fractional rendering interpolates the remaining clock fraction. */
	public int advanceTo(double target, int budget, BooleanSupplier cancelled) {
		if (!Double.isFinite(target) || target < ticks - 1e-9 || budget < 0)
			throw new IllegalArgumentException("Rewind requires a checkpoint");
		int steps = 0;
		while (ticks < target && steps < budget && !cancelled.getAsBoolean()) {
			double dt = stepSize();
			if (ticks + dt > target) break;
			step(dt);
			ticks += dt;
			if (Math.floor((ticks - dt) / 64) != Math.floor(ticks / 64)) resolveTides();
			classify(dt);
			steps++;
		}
		return steps;
	}

	private double stepSize() {
		double limit = 1;
		for (var b : bodies) limit = Math.min(limit, 0.1 / Math.max(1e-12, b.spin().length()));
		for (int i = 0; i < bodies.size(); i++) for (int j = i + 1; j < bodies.size(); j++) {
			var a = bodies.get(i); var b = bodies.get(j);
			double distance = a.position.distanceTo(b.position);
			double minimum = Math.min(a.radius(), b.radius());
			double speed = a.velocity.subtract(b.velocity).length();
			double forceDistance = Math.max(a.radius() + b.radius(), distance);
			double acceleration = (a.mass() + b.mass()) / (forceDistance * forceDistance);
			double near = Math.max(minimum * 0.05, distance - a.definition.outerRadius() - b.definition.outerRadius());
			limit = Math.min(limit, 0.2 * near / Math.max(1e-12, speed + Math.sqrt(acceleration * near)));
		}
		double dt = 1;
		while (dt > Math.max(MIN_STEP, limit)) dt *= 0.5;
		// Absolute power-of-two grid makes pause/rate changes independent of call batching.
		while (dt > MIN_STEP && Math.abs(ticks / dt - Math.rint(ticks / dt)) > 1e-7) dt *= 0.5;
		return dt;
	}

	private void step(double dt) {
		kick(dt * 0.5);
		double elapsed = 0;
		var resolved = new HashMap<String, Set<String>>();
		while (elapsed < dt) {
			OrbitalBody first = null, second = null;
			double earliest = dt - elapsed;
			for (int i = 0; i < bodies.size(); i++) {
				var a = bodies.get(i);
				var partners = resolved.get(a.id());
				for (int j = i + 1; j < bodies.size(); j++) {
					var b = bodies.get(j);
					double time = BodyContact.firstTime(a, b, earliest, partners != null && partners.contains(b.id()));
					if (!Double.isNaN(time) && time <= earliest) { first = a; second = b; earliest = time; }
				}
			}
			drift(earliest);
			elapsed += earliest;
			if (first == null) break;
			resolved.computeIfAbsent(first.id(), ignored -> new HashSet<>()).add(second.id());
			resolveContact(first, second, ticks + elapsed);
		}
		kick(dt * 0.5);
	}

	private void drift(double dt) {
		for (var b : bodies) {
			b.position = b.position.add(b.velocity.scale(dt));
			BodyContact.rotate(b, dt);
		}
	}

	/** Finish a display-only copy inside its next leapfrog step. Use that full step's half-kick
	 * and its forecast receipts: shortening the solver step would change the contact time. */
	void sampleDrift(double target, List<ImpactEvent> forecast, long through) {
		int next = Math.toIntExact(sequence); // Predictions have the complete history starting at sequence 1.
		if (target == ticks && (next == forecast.size() || forecast.get(next).ticks() > target
			|| forecast.get(next).sequence() > through)) return;
		kick(stepSize() * 0.5);
		for (; next < forecast.size(); next++) {
			var event = forecast.get(next);
			if (event.ticks() > target || event.sequence() > through) break;
			drift(event.ticks() - ticks);
			ticks = event.ticks();
			sequence = event.sequence();
			apply(event);
		}
		drift(target - ticks);
		ticks = target;
	}

	private void kick(double dt) {
		Vec3[] acceleration = new Vec3[bodies.size()];
		Vec3[] torque = new Vec3[bodies.size()];
		java.util.Arrays.fill(acceleration, Vec3.ZERO);
		java.util.Arrays.fill(torque, Vec3.ZERO);
		for (int i = 0; i < bodies.size(); i++) for (int j = i + 1; j < bodies.size(); j++) {
			var a = bodies.get(i); var b = bodies.get(j);
			Vec3 delta = b.position.subtract(a.position);
			double d2 = Math.max(1e-12, delta.lengthSqr());
			double d = Math.sqrt(d2);
			Vec3 force = d < a.radius() + b.radius() ? Vec3.ZERO : delta.scale(a.mass() / d2 * b.mass() / d);
			acceleration[i] = acceleration[i].add(force.scale(1 / a.mass()));
			acceleration[j] = acceleration[j].subtract(force.scale(1 / b.mass()));
			// Equilibrium-tide, constant-lag approximation. Equal opposite orbital torque preserves angular momentum.
			if (d > a.definition.outerRadius() + b.definition.outerRadius()) {
				Vec3 orbital = delta.cross(b.velocity.subtract(a.velocity)).scale(1 / d2);
				Vec3 radial = delta.scale(1 / d);
				for (int k = 0; k < 2; k++) {
					int index = k == 0 ? i : j;
					var own = k == 0 ? a : b; var other = k == 0 ? b : a;
					if (own.definition.kind() == BodyDefinition.Kind.STAR) continue;
					double coefficient = 0.003 * other.mass() * other.mass() * Math.pow(own.radius() / d, 5) / d;
					Vec3 difference = own.spin().subtract(orbital);
					difference = difference.subtract(radial.scale(difference.dot(radial)));
					// Bound dissipation in extremely unequal systems without creating an explicit-Euler spin instability.
					coefficient = Math.min(coefficient, own.definition.inertia() * 0.05 / Math.max(dt, 1e-12));
					Vec3 t = difference.scale(-coefficient);
					torque[index] = torque[index].add(t);
					Vec3 reaction = delta.cross(t).scale(-1 / d2);
					acceleration[i] = acceleration[i].add(reaction.scale(1 / a.mass()));
					acceleration[j] = acceleration[j].subtract(reaction.scale(1 / b.mass()));
					own.heat += coefficient * difference.lengthSqr() * dt;
				}
			}
		}
		for (int i = 0; i < bodies.size(); i++) {
			var b = bodies.get(i);
			b.velocity = b.velocity.add(acceleration[i].scale(dt));
			b.angularMomentum = b.angularMomentum.add(torque[i].scale(dt));
		}
	}

	private void resolveContact(OrbitalBody a, OrbitalBody b, double eventTicks) {
		var event = CollisionModel.collide(a, b, sequence + 1, eventTicks, MAX_BODIES - bodies.size() + 2, initialIds);
		if (!event.keepsTerrain()) event = CollisionModel.account(event, bodies);
		if (event == null) event = CollisionModel.bounce(a, b, sequence + 1, eventTicks);
		if (event.keepsTerrain() && event.dissipatedEnergy() == 0) return;
		sequence++;
		apply(event);
	}

	private void resolveTides() {
		if (bodies.size() > MAX_BODIES - 3) return;
		for (var b : bodies) {
			if (b.definition.kind() == BodyDefinition.Kind.STAR || b.radius() < 3) continue;
			double binding = b.mass() / (b.radius() * b.radius()) + b.strength() / b.radius();
			if (b.spin().lengthSqr() * b.radius() > binding * 1.25) {
				var event = CollisionModel.account(CollisionModel.disrupt(b, sequence + 1, ticks, MAX_BODIES - bodies.size() + 1, initialIds), bodies);
				if (event != null) {
					sequence++;
					apply(new ImpactEvent(event.sequence(), event.ticks(), ImpactEvent.Outcome.SPIN_DISRUPTION,
						event.sources(), event.remnants(), event.dissipatedEnergy()));
					return;
				}
			}
			for (var other : bodies) {
				if (other == b || other.mass() < b.mass() * 8) continue;
				double distance = other.position.distanceTo(b.position);
				if (distance <= other.definition.outerRadius() + b.definition.outerRadius()) continue;
				double tidal = 2 * other.mass() * b.radius() / Math.pow(distance, 3);
				if (tidal > binding * 1.25) {
					var event = CollisionModel.account(CollisionModel.disrupt(b, sequence + 1, ticks, MAX_BODIES - bodies.size() + 1, initialIds), bodies);
					if (event != null) { sequence++; apply(event); return; }
				}
			}
		}
	}

	private void apply(ImpactEvent event) {
		var ids = event.sources().stream().map(OrbitalBody::id).toList();
		var next = new ArrayList<>(bodies);
		next.removeIf(b -> ids.contains(b.id()));
		event.remnants().forEach(b -> next.add(b.copy()));
		next.sort(Comparator.comparing(OrbitalBody::id));
		bodies = List.copyOf(next);
		appendEvent(event);
	}

	private void classify(double dt) {
		Map<String, Double> hills = null;
		for (var body : bodies) {
			if (body.definition.kind() != BodyDefinition.Kind.FRAGMENT) continue;
			if (hills == null) {
				hills = new HashMap<>();
				for (var parent : bodies) hills.put(parent.id(), hill(parent));
			}
			var parent = boundParent(body, hills);
			if (parent == null || parent.definition.kind() == BodyDefinition.Kind.STAR) { body.boundTicks = 0; continue; }
			double distance = body.position.distanceTo(parent.position);
			double tide = 2 * parent.mass() * body.radius() / Math.pow(distance, 3);
			if (tide > body.definition.surfaceGravity() || body.spin().lengthSqr() * body.radius() > body.definition.surfaceGravity()) {
				body.boundTicks = 0;
				continue;
			}
			body.boundTicks += dt;
			if (body.boundTicks >= 512) {
				var b = body.definition;
				body.definition = new BodyDefinition(b.id(), "Moon " + b.id(), BodyDefinition.Kind.MOON, parent.id(),
					b.radius(), b.rounding(), b.mass(), b.seed(), b.material(), b.position(), b.velocity(), b.spin(), b.orientation());
			}
		}
	}

	/** Parent classification is observational, never a constraint on the trajectory. */
	public OrbitalBody boundParent(OrbitalBody body) {
		return boundParent(body, null);
	}

	private double hill(OrbitalBody parent) {
		double radius = Double.POSITIVE_INFINITY;
		for (var host : bodies) if (host != parent && host.mass() > parent.mass() * 3)
			radius = Math.min(radius, parent.position.distanceTo(host.position) * Math.cbrt(parent.mass() / (3 * host.mass())));
		return radius;
	}

	private OrbitalBody boundParent(OrbitalBody body, java.util.Map<String, Double> hills) {
		OrbitalBody best = null;
		double smallest = Double.POSITIVE_INFINITY;
		for (var parent : bodies) {
			if (parent == body || parent.mass() <= body.mass()) continue;
			double distance = parent.position.distanceTo(body.position);
			double energy = 0.5 * parent.velocity.subtract(body.velocity).lengthSqr() - (parent.mass() + body.mass()) / distance;
			double hill = hills == null ? hill(parent) : hills.get(parent.id());
			if (energy < 0 && distance < hill * 0.5 && parent.mass() < smallest) { smallest = parent.mass(); best = parent; }
		}
		return best;
	}

	public double mass() { return bodies.stream().mapToDouble(OrbitalBody::mass).sum(); }
	public Vec3 momentum() {
		Vec3 p = Vec3.ZERO;
		for (var b : bodies) p = p.add(b.velocity.scale(b.mass()));
		return p;
	}
	public Vec3 angularMomentum() {
		Vec3 p = Vec3.ZERO;
		for (var b : bodies) p = p.add(b.angularMomentum).add(b.position.cross(b.velocity.scale(b.mass())));
		return p;
	}
	public double mechanicalEnergy() {
		double e = 0;
		for (int i = 0; i < bodies.size(); i++) {
			var a = bodies.get(i);
			e += 0.5 * a.mass() * a.velocity.lengthSqr() + a.angularMomentum.lengthSqr() / (2 * a.definition.inertia());
			for (int j = i + 1; j < bodies.size(); j++) {
				var b = bodies.get(j);
				e += CollisionModel.potential(a, b);
			}
		}
		return e;
	}

	public double totalEnergy() {
		return mechanicalEnergy() + bodies.stream().mapToDouble(b -> b.heat + CollisionModel.bindingEnergy(b)).sum();
	}
}
