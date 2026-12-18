package dev.vanadium.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.CelestialSystem.Body;
import dev.vanadium.weather.WeatherGrid;
import dev.vanadium.worldgen.PlanetSurface;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Bounded native/Sodium cloud shells. Coverage is the same as shader packs, with simpler lighting and detail. */
public final class RegionalClouds {
	private static final RenderPipeline PIPELINE = RenderPipelines.register(
		RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("vanadium_worlds", "pipeline/regional_clouds"))
			.withVertexShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/regional_clouds"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/regional_clouds"))
			.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("vanadium_weatherTex", UniformType.COMBINED_IMAGE_SAMPLER).build())
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build());
	private static final int CELLS = 32, VERTICES = 6 * CELLS * CELLS * 6;
	private static GpuBuffer mesh;
	private static CelestialSystem builtFor;
	private static Body builtBody;
	private RegionalClouds() {}

	public static boolean active() {
		if (!WeatherView.active()) return false;
		if (!dev.vanadium.client.SeamClient.IRIS || !dev.vanadium.client.compat.iris.CubeShaderPatch.packInUse()) return true;
		// Complementary suppresses observer-centered clouds on the moon. The distant planet still has weather;
		// Photon already raymarches that remote body, while other packs use these planetary shells.
		return CelestialView.airless() && !dev.vanadium.client.compat.iris.PhotonShaderPatch.active();
	}
	public static void clear() {
		if (mesh != null && !mesh.isClosed()) mesh.close();
		mesh = null; builtFor = null;
	}
	public static void draw(RenderPass pass) {
		draw(pass, CelestialView.airless() ? 1 : CubeSky.orbit());
	}
	public static void afterAir(RenderPass pass) {
		if (!CelestialView.airless()) draw(pass, 1 - CubeSky.orbit());
	}
	private static void draw(RenderPass pass, float opacity) {
		// The ground sky is opaque. Blend the shells from in front of that sky to behind the finite
		// orbital atmosphere; remote bodies retain the distance-sorted draw order in CelestialView.
		if (opacity <= 0) return;
		// Vanilla's derived status also disables clouds below four chunks of terrain range. These bounded
		// planetary shells are independent of chunk range, including the distant planet seen from the moon.
		if (!active() || !CelestialView.active() || Minecraft.getInstance().options.cloudStatus().get() == CloudStatus.OFF) return;
		CelestialSystem system = CelestialView.system();
		Body body = CelestialView.atmosphereBody();
		if (!system.active(body) || !system.atmosphere(body)) return;
		if (mesh == null || builtFor != system || !body.equals(builtBody)) build(system, body);
		WeatherView.prepare();
		var texture = Minecraft.getInstance().getTextureManager().getTexture(WeatherView.TEXTURE);
		Matrix4f frame = CelestialView.bodyFromScene(body);
		frame.m03((float) WeatherView.seconds()).m13((float) ((system.seed & 65535) * Math.PI * 2 / 65536));
		frame.m23(opacity);
		Vec3 sun = system.sunDirection(body, Vec3.ZERO, CelestialView.ticks());
		float sunlight = (float) system.sunlight(body, Vec3.ZERO, CelestialView.ticks());
		var transform = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy(),
			new Vector4f(system.radius(body), WeatherView.blend(), sunlight, system.rounding(body)),
			new Vector3f((float) sun.x, (float) sun.y, (float) sun.z), frame);
		pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("DynamicTransforms", transform);
		pass.setUniform("vanadium_weatherTex", texture.getTextureView(), texture.getSampler());
		pass.setVertexBuffer(0, mesh.slice());
		// High, then low from the ground; the opposite order from above the layers.
		Vector3f camera = frame.getTranslation(new Vector3f());
		boolean above = WeatherGrid.altitude(new Vec3(camera), system.radius(body), system.rounding(body))
			> dev.vanadium.space.PlanetAtmosphere.weatherHeight(system.radius(body)) * 0.6;
		for (int i = 0; i < 3; i++) pass.draw(VERTICES, 1, (above ? i : 2 - i) * VERTICES, 0);
	}
	private static void build(CelestialSystem system, Body body) {
		clear();
		try (ByteBufferBuilder bytes = new ByteBufferBuilder(3 * VERTICES * DefaultVertexFormat.POSITION_COLOR.getVertexSize())) {
			BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
			for (int layer = 0; layer < 3; layer++) for (int face = 0; face < 6; face++) {
				Vec3[][] nodes = new Vec3[CELLS + 1][CELLS + 1];
				for (int z = 0; z <= CELLS; z++) for (int x = 0; x <= CELLS; x++)
					nodes[z][x] = WeatherGrid.surface(PlanetSurface.direction(face, 2.0 * x / CELLS - 1, 2.0 * z / CELLS - 1),
						system.radius(body), system.rounding(body));
				for (int z = 0; z < CELLS; z++) for (int x = 0; x < CELLS; x++)
					for (Vec3 p : new Vec3[] {nodes[z][x], nodes[z + 1][x], nodes[z][x + 1], nodes[z][x + 1], nodes[z + 1][x], nodes[z + 1][x + 1]})
						builder.addVertex((float) p.x, (float) p.y, (float) p.z).setColor(0xff000000 | (layer * 127) << 16);
			}
			try (MeshData data = builder.buildOrThrow()) {
				mesh = RenderSystem.getDevice().createBuffer(() -> "Regional cloud shells", 32, data.vertexBuffer());
			}
		}
		builtFor = system;
		builtBody = body;
	}
}
