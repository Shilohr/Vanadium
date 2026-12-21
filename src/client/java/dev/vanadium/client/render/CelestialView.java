package dev.vanadium.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.vanadium.client.CubeFlight;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.CelestialSystem.Body;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.space.LunarTerrain;
import dev.vanadium.space.SolarShape;
import dev.vanadium.time.CubeTime;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Body-relative rendering avoids float precision loss at heliocentric distances. */
public final class CelestialView {
	private static final RenderPipeline SUN = RenderPipelines.register(
		RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("vanadium_worlds", "pipeline/sun"))
			.withVertexShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/sun"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/sun"))
			.withVertexBinding(0, DefaultVertexFormat.POSITION)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build());
	private static CelestialSystem system, meshSystem;
	private static SeamLayout observerLayout;
	private static Body observer;
	private static Body atmosphere = Body.PLANET, reflector = Body.MOON;
	private static boolean inSpace;
	private static double ticks;
	private static Vec3 camera = Vec3.ZERO;
	private static Matrix3f face = new Matrix3f(), stars = new Matrix3f(), solar = new Matrix3f();
	private static GpuBuffer moonMesh, sunQuad;
	private record BodyMesh(dev.vanadium.space.simulation.BodyDefinition definition, GpuBuffer buffer) {}
	private static final java.util.Map<String, BodyMesh> bodyMeshes = new java.util.HashMap<>();
	private static final int CELLS = 64;
	private static final int FACE_VERTICES = CELLS * CELLS * 6;
	private static float planetRain, planetThunder;

	private CelestialView() {}
	public static void init() {}
	public static boolean active() { return system != null && CubeSky.celestial() != null; }
	public static Matrix3f stars() { return new Matrix3f(stars); }
	public static boolean airless() { return active() && !system.atmosphere(observer); }
	public static Body observer() { return observer == null ? Body.PLANET : observer; }
	/** Strongest angular reflector for vanilla/pack interfaces that expose only one secondary light. */
	public static Body reflector() { return system == null ? Body.MOON : reflector; }
	public static Body atmosphereBody() { return system == null ? Body.PLANET : atmosphere; }
	public static Body shaderMoon() {
		return system instanceof dev.vanadium.space.DynamicCelestialSystem ? airless() ? observer : reflector() : Body.MOON;
	}
	public static float sunlight() { return active() ? (float) system.sunlight(observer, camera, ticks) : 1; }
	public static float sunAngularRadius() {
		return active() ? (float) system.sunAngularRadius(observer, camera, ticks) : (float) CelestialSystem.SUN_ANGULAR_RADIUS;
	}
	public static Vector3f sunOrigin() {
		return active() ? vector(system.sunOrigin(observer, camera, ticks)) : new Vector3f(0, 0, 20);
	}
	public static Matrix3f sunFromScene() {
		return active() ? new Matrix3f().rotation(new Quaternionf(SolarShape.fromSpace().mul(system.rotation(observer, ticks)))).mul(face)
			: new Matrix3f();
	}
	public static float phase() { return active() ? (float) system.illuminatedFraction(observer, camera, ticks) : 1; }
	/** HDR radiance for the distant lunar surface; Photon supplies the soft bloom after atmospheric/cloud occlusion. */
	public static float moonGlow() {
		if (!active() || airless() || !photon() || system instanceof dev.vanadium.space.DynamicCelestialSystem) return 0;
		float elevation = CubeSky.celestial().getColumn(1, new Vector3f()).dot(CubeSky.surfaceUp());
		float day = Math.clamp((elevation + 0.12F) / 0.20F, 0, 1);
		double distance = system.relativePosition(Body.PLANET, Body.MOON, Vec3.ZERO, ticks).distanceTo(camera);
		double boundary = system.moonTransferRadius();
		float far = (float) Math.clamp((distance - boundary * 1.1 - 32) / (boundary * 0.9 + 32), 0, 1);
		return 4 * (1 - day * day * (3 - 2 * day)) * far * far * (3 - 2 * far);
	}
	private static boolean photon() {
		return dev.vanadium.client.SeamClient.IRIS && dev.vanadium.client.compat.iris.PhotonShaderPatch.active()
			&& dev.vanadium.client.compat.iris.CubeShaderPatch.packInUse();
	}
	public static CelestialSystem system() { return system; }
	public static double ticks() { return ticks; }
	public static float planetRain() { return planetRain; }
	public static float planetThunder() { return planetThunder; }
	public static void setPlanetWeather(float rain, float thunder) {
		planetRain = Math.clamp(rain, 0, 1);
		planetThunder = Math.clamp(thunder, 0, 1);
	}

	/** Camera-relative scene coordinates to a body, subtracting heliocentric positions in double precision first. */
	public static Matrix4f bodyFromScene(Body body) {
		if (!active()) return new Matrix4f();
		Vec3 localCamera = body.equals(observer) ? camera : system.relativePosition(body, observer, camera, ticks);
		var turn = system.rotation(body, ticks).conjugate().mul(system.rotation(observer, ticks));
		return new Matrix4f().rotation(new Quaternionf(turn)).mul(new Matrix4f().set(face)).setTranslation(vector(localCamera));
	}

	public static void clear() {
		RegionalClouds.clear();
		system = meshSystem = null;
		planetRain = planetThunder = 0;
		if (moonMesh != null && !moonMesh.isClosed()) moonMesh.close();
		moonMesh = null;
		for (var mesh : bodyMeshes.values()) if (!mesh.buffer().isClosed()) mesh.buffer().close();
		bodyMeshes.clear();
	}

	public static void extract(ClientLevel level, Vec3 storage, double time, float partialTicks) {
		system = CelestialWorld.of(level);
		observerLayout = SeamLayout.of(level);
		if (system == null || observerLayout == null || observerLayout.nether) {
			system = null;
			return;
		}
		observer = CelestialWorld.body(observerLayout);
		ticks = time;
		camera = CelestialWorld.local(observerLayout, storage);
		selectBodies();
		int region = observerLayout.regionOfX((int) Math.floor(storage.x));
		inSpace = region == SeamLayout.SPACE;
		int[] m = observerLayout.rotation(region);
		face.set(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]);
		var rotation = CubeFlight.skyRotation(level, partialTicks);
		stars = rotation == null ? CubeTime.stars(level, storage, time)
			: stars.set(face).transpose().rotate(new Quaternionf(rotation.conjugate()));
		solar = CubeTime.celestial(level, storage, time);
	}

	/** All draws, weather and shader uniforms use the same camera snapshot for this frame. */
	private static void selectBodies() {
		boolean dynamic = system instanceof dev.vanadium.space.DynamicCelestialSystem;
		atmosphere = dynamic ? observer : Body.PLANET;
		reflector = observer;
		double nearest = Double.POSITIVE_INFINITY, strongest = -1;
		for (Body body : system.bodies()) {
			double distance = system.relativePosition(observer, body, Vec3.ZERO, ticks).distanceToSqr(camera);
			if (dynamic && system.atmosphere(body) && distance < nearest) {
				nearest = distance;
				atmosphere = body;
			}
			if (body.equals(observer)) continue;
			double strength = Math.pow(system.radius(body), 2) / Math.max(1, distance);
			if (strength > strongest) {
				strongest = strength;
				reflector = body;
			}
		}
	}

	public static Vector3f moonDirection() {
		if (!active()) return new Vector3f(0, -1, 0);
		Body target = reflector();
		Vec3 delta = system.relativePosition(observer, target, Vec3.ZERO, ticks).subtract(camera).normalize();
		return new Matrix3f(face).transpose().transform(vector(delta));
	}

	public static Vector3f axis() {
		return vector(active() ? system.axis(observer, ticks) : CelestialSystem.AXIS);
	}

	public static void renderSun(RenderPass pass, float rainBrightness) {
		// Photon composes the same HDR cube into the visible and reflected skies, before air/clouds and bloom.
		if (!active() || photon()) return;
		if (sunQuad == null || sunQuad.isClosed()) {
			try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(6 * DefaultVertexFormat.POSITION.getVertexSize())) {
				BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION);
				for (int corner : new int[] {0, 1, 2, 0, 2, 3}) {
					builder.addVertex(corner == 1 || corner == 2 ? 1 : -1, corner >= 2 ? 1 : -1, 0);
				}
				try (MeshData data = builder.buildOrThrow()) {
					sunQuad = RenderSystem.getDevice().createBuffer(() -> "Cubic sun bounds", 32, data.vertexBuffer());
				}
			}
		}
		float radius = (float) Math.tan(sunAngularRadius());
		Matrix3f sunFrame = sunFromScene();
		var transforms = RenderSystem.getDynamicUniforms().writeTransform(
			RenderSystem.getModelViewMatrixCopy().mul(new Matrix4f().set(new Matrix3f(sunFrame).transpose())),
			new Vector4f(radius, 1, 1, airless() ? 1 : rainBrightness), sunOrigin(),
			new Matrix4f().set(sunFrame.mul(solar)));
		pass.setPipeline(RenderSystem.getCompiledPipeline(SUN));
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("DynamicTransforms", transforms);
		pass.setVertexBuffer(0, sunQuad.slice());
		pass.draw(6, 1, 0, 0);
	}

	public static void renderBodies(RenderPass pass) {
		if (!active()) return;
		if (system instanceof dev.vanadium.space.DynamicCelestialSystem) {
			var bodies = new java.util.ArrayList<>(system.bodies());
			bodies.sort(java.util.Comparator.comparingDouble((Body b) ->
				system.relativePosition(observer, b, Vec3.ZERO, ticks).distanceToSqr(camera)).reversed());
			for (var body : bodies) drawBody(pass, body);
			bodyMeshes.entrySet().removeIf(entry -> {
				if (system.active(Body.of(entry.getKey()))) return false;
				entry.getValue().buffer().close();
				return true;
			});
			return;
		}
		Body other = observer == Body.PLANET ? Body.MOON : Body.PLANET;
		double otherDistance = system.relativePosition(observer, other, Vec3.ZERO, ticks).distanceToSqr(camera);
		if (otherDistance > camera.lengthSqr()) {
			drawBody(pass, other);
			drawBody(pass, observer);
		} else {
			drawBody(pass, observer);
			drawBody(pass, other);
		}
	}

	private static void drawBody(RenderPass pass, Body body) {
		boolean planet = body.equals(Body.PLANET);
		boolean dynamic = system instanceof dev.vanadium.space.DynamicCelestialSystem;
		// Keep the proxy opaque until loaded blocks can take over, even at a short terrain range.
		// Fading it with the sky's much higher orbital transition exposed stars/moon through the ground.
		boolean clouds = body.equals(atmosphereBody());
		float alpha = body.equals(observer) && system.atmosphere(body) ? net.minecraft.util.Mth.smoothstep((float) Math.clamp(
			(dev.vanadium.weather.WeatherGrid.altitude(camera, system.radius(body), system.rounding(body)) - 8) / 24, 0, 1)) : 1;
		if (alpha <= 0) {
			if (clouds) RegionalClouds.draw(pass);
			return;
		}
		GpuBuffer mesh = PlanetView.mesh(body);
		boolean adaptive = mesh != null;
		if (!adaptive) mesh = dynamic ? bodyMesh(body) : planet ? null : moonMesh();
		if (mesh == null) {
			if (clouds) RegionalClouds.draw(pass);
			return;
		}
		Vec3 localCamera = body.equals(observer) ? camera : system.relativePosition(body, observer, camera, ticks);
		var turn = system.rotation(body, ticks).conjugate().mul(system.rotation(observer, ticks));
		Matrix4f frame = new Matrix4f().rotation(new Quaternionf(turn)).mul(new Matrix4f().set(face))
			.setTranslation(vector(localCamera));
		// The heightfield joins the tops of plants and roofs with solid triangles. Inside the
		// chunk range only blocks should draw. Leave a chunk of overlap at the far boundary.
		// The sign retains the vertex shader's existing inset for non-home bodies.
		int near = body.equals(observer) && !inSpace
			? Math.max(1, net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() - 1) * 16 : 0;
		frame.m33(planet ? near : -near);
		float sunlight = (float) system.sunlight(body, Vec3.ZERO, ticks);
		// The affine matrix's unused bottom row carries lunar emission independently of its pose.
		if (!planet) frame.m03(moonGlow() * sunlight);
		if (photon()) frame.m13(dev.vanadium.client.compat.iris.PhotonFrame.renderScale());
		Vec3 sun = system.sunDirection(body, Vec3.ZERO, ticks);
		int radius = system.radius(body);
		int rounding = system.rounding(body);
		var transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy(),
			new Vector4f(radius, system.atmosphere(body) ? 1 : 0, alpha, rounding), vector(sun).mul(Math.max(0.001F, sunlight)), frame);
		pass.pushDebugGroup(() -> planet ? "Physical planet" : "Physical moon");
		pass.setPipeline(RenderSystem.getCompiledPipeline(PlanetView.PIPELINE));
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("DynamicTransforms", transforms);
		pass.setVertexBuffer(0, mesh.slice());
		int faceRadius = planet ? SeamLayout.clientPlanet().radius : radius;
		Integer[] order = {0, 1, 2, 3, 4, 5};
		java.util.Arrays.sort(order, (a, b) -> Double.compare(faceDistance(faceRadius, b, localCamera), faceDistance(faceRadius, a, localCamera)));
		for (int f : order) {
			pass.draw(adaptive ? PlanetView.faceCount(body, f) : FACE_VERTICES, 1, adaptive ? PlanetView.faceStart(body, f) : f * FACE_VERTICES, 0);
		}
		if (clouds) RegionalClouds.draw(pass);
		pass.popDebugGroup();
	}

	private static GpuBuffer bodyMesh(Body body) {
		var definition = ((dev.vanadium.space.DynamicCelestialSystem) system).state(body).definition;
		var retained = bodyMeshes.get(body.id());
		if (retained != null && retained.definition().equals(definition) && !retained.buffer().isClosed()) return retained.buffer();
		if (retained != null) retained.buffer().close();
		SeamLayout shape = SeamLayout.body(definition);
		try (ByteBufferBuilder bytes = new ByteBufferBuilder(1 << 20)) {
			BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			for (int f = 0; f < 6; f++) {
				Vec3[][] points = new Vec3[CELLS + 1][CELLS + 1];
				int[] m = shape.rotation(f);
				for (int x = 0; x <= CELLS; x++) for (int z = 0; z <= CELLS; z++) {
					double u = definition.radius() * (2.0 * x / CELLS - 1), v = definition.radius() * (2.0 * z / CELLS - 1);
					Vec3 p = new Vec3(m[0] * u + m[1] * definition.radius() + m[2] * v,
						m[3] * u + m[4] * definition.radius() + m[5] * v, m[6] * u + m[7] * definition.radius() + m[8] * v);
					double[] surface = new double[3];
					dev.vanadium.cube.CubePlanetMath.roundedCubeSurfacePoint(p.x, p.y, p.z, definition.radius(), definition.rounding(), surface);
					Vec3 base = new Vec3(surface[0], surface[1], surface[2]);
					points[x][z] = base.add(base.normalize().scale(dev.vanadium.space.BodyChunkGenerator.height(definition, base)));
				}
				for (int x = 0; x < CELLS; x++) for (int z = 0; z < CELLS; z++) {
					for (Vec3 p : new Vec3[] {points[x][z], points[x][z + 1], points[x + 1][z],
						points[x + 1][z], points[x][z + 1], points[x + 1][z + 1]})
						builder.addVertex((float) p.x, (float) p.y, (float) p.z).setColor(0xff000000 | definition.material().color);
				}
			}
			try (MeshData data = builder.buildOrThrow()) {
				GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "Body " + body.id(), 32, data.vertexBuffer());
				bodyMeshes.put(body.id(), new BodyMesh(definition, buffer));
				return buffer;
			}
		}
	}

	private static double faceDistance(int radius, int face, Vec3 camera) {
		var normal = SeamLayout.FACES[face];
		return camera.distanceToSqr(normal.getStepX() * radius, normal.getStepY() * radius, normal.getStepZ() * radius);
	}

	private static GpuBuffer moonMesh() {
		if (meshSystem == system && moonMesh != null && !moonMesh.isClosed()) return moonMesh;
		if (moonMesh != null && !moonMesh.isClosed()) moonMesh.close();
		SeamLayout layout = SeamLayout.moon(system.moonRadius, system.moonRounding);
		try (ByteBufferBuilder bytes = new ByteBufferBuilder(1 << 20)) {
			BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			for (int f = 0; f < 6; f++) {
				Vec3[][] points = new Vec3[CELLS + 1][CELLS + 1];
				int[] m = layout.rotation(f);
				for (int x = 0; x <= CELLS; x++) {
					for (int z = 0; z <= CELLS; z++) {
						double u = system.moonRadius * (2.0 * x / CELLS - 1);
						double v = system.moonRadius * (2.0 * z / CELLS - 1);
						Vec3 p = new Vec3(m[0] * u + m[1] * layout.radius + m[2] * v,
							m[3] * u + m[4] * layout.radius + m[5] * v, m[6] * u + m[7] * layout.radius + m[8] * v);
						points[x][z] = LunarTerrain.surface(system, p);
					}
				}
				for (int x = 0; x < CELLS; x++) {
					for (int z = 0; z < CELLS; z++) {
						emit(builder, points[x][z], points[x][z + 1], points[x + 1][z]);
						emit(builder, points[x + 1][z], points[x][z + 1], points[x + 1][z + 1]);
					}
				}
			}
			try (MeshData data = builder.buildOrThrow()) {
				moonMesh = RenderSystem.getDevice().createBuffer(() -> "Lunar terrain", 32, data.vertexBuffer());
			}
		}
		meshSystem = system;
		return moonMesh;
	}

	private static void emit(BufferBuilder builder, Vec3 a, Vec3 b, Vec3 c) {
		for (Vec3 p : new Vec3[] {a, b, c}) {
			int shade = (int) Math.clamp(155 + LunarTerrain.height(system, p) * 4, 100, 190);
			builder.addVertex((float) p.x, (float) p.y, (float) p.z).setColor(0xFF000000 | shade << 16 | shade << 8 | shade);
		}
	}

	private static Vector3f vector(Vec3 v) { return new Vector3f((float) v.x, (float) v.y, (float) v.z); }
}
