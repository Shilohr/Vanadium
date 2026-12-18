package dev.vanadium.client.compat.iris;

import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.LunarTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** The same seeded relief as the distant lunar mesh, for passes that cannot read that mesh from terrain depth. */
final class PhotonMoonDepth {
	static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("vanadium_worlds", "moon_depth");
	private static DynamicTexture texture;
	private static CelestialSystem lastSystem;
	private static String lastBody;
	private static final int WIDTH = 256, HEIGHT = 128;

	private PhotonMoonDepth() {}

	static void prepare(CelestialSystem system) {
		var body = dev.vanadium.client.render.CelestialView.shaderMoon();
		if (system == null || system == lastSystem && body.id().equals(lastBody)) return;
		if (texture == null) {
			texture = new DynamicTexture(() -> "Lunar relief for Photon", WIDTH, HEIGHT, false);
			Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
		}
		for (int y = 0; y < HEIGHT; y++) {
			double lat = Math.PI * ((y + 0.5) / HEIGHT - 0.5);
			for (int x = 0; x < WIDTH; x++) {
				double lon = 2 * Math.PI * ((x + 0.5) / WIDTH - 0.5);
				Vec3 direction = new Vec3(Math.cos(lat) * Math.cos(lon), Math.sin(lat), Math.cos(lat) * Math.sin(lon));
				double height = system instanceof dev.vanadium.space.DynamicCelestialSystem dynamic
					? dev.vanadium.space.BodyChunkGenerator.height(dynamic.state(body).definition, direction.scale(system.radius(body)))
					: LunarTerrain.height(system, direction);
				int h = Math.clamp((int) Math.round(height * 256) + 32768, 0, 65535);
				texture.getPixels().setPixel(x, y, 0xFF000000 | (h & 255) << 16 | (h >> 8) << 8);
			}
		}
		texture.upload();
		lastSystem = system;
		lastBody = body.id();
	}
}
