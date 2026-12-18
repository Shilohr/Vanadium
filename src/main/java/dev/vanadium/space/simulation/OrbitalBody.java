package dev.vanadium.space.simulation;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/** Mutable state belongs to exactly one simulation. Snapshot constructors deeply copy rotation. */
public final class OrbitalBody {
	public BodyDefinition definition;
	public Vec3 position, velocity, angularMomentum;
	public Quaterniond orientation;
	public double heat;
	public double boundTicks;
	public final java.util.EnumMap<BodyDefinition.Material, Double> composition = new java.util.EnumMap<>(BodyDefinition.Material.class);
	public int terrainSlot = -1;

	public OrbitalBody(BodyDefinition definition) {
		this.definition = definition;
		position = definition.position();
		velocity = definition.velocity();
		orientation = definition.orientation();
		composition.put(definition.material(), definition.mass());
		// Initial spin is body-local; angular momentum is stored in the inertial frame.
		var w = orientation.transform(new Vector3d(definition.spin().x, definition.spin().y, definition.spin().z));
		angularMomentum = new Vec3(w.x, w.y, w.z).scale(definition.inertia());
	}

	public OrbitalBody copy() {
		var copy = new OrbitalBody(definition);
		copy.position = position;
		copy.velocity = velocity;
		copy.angularMomentum = angularMomentum;
		copy.orientation = new Quaterniond(orientation);
		copy.heat = heat;
		copy.boundTicks = boundTicks;
		copy.composition.clear();
		copy.composition.putAll(composition);
		copy.terrainSlot = terrainSlot;
		return copy;
	}

	public String id() { return definition.id(); }
	public double mass() { return definition.mass(); }
	public double radius() { return definition.radius(); }
	public double strength() {
		return composition.entrySet().stream().mapToDouble(e -> e.getKey().strength * e.getValue()).sum() / mass();
	}
	public Vec3 spin() { return angularMomentum.scale(1 / definition.inertia()); }
	public Vec3 localSpin() {
		var w = spin();
		var local = new Quaterniond(orientation).conjugate().transform(new Vector3d(w.x, w.y, w.z));
		return new Vec3(local.x, local.y, local.z);
	}

	public Vec3 local(Vec3 space) {
		var p = space.subtract(position);
		var v = new Quaterniond(orientation).conjugate().transform(new Vector3d(p.x, p.y, p.z));
		return new Vec3(v.x, v.y, v.z);
	}

	public Vec3 space(Vec3 local) {
		var v = orientation.transform(new Vector3d(local.x, local.y, local.z));
		return position.add(v.x, v.y, v.z);
	}
}
