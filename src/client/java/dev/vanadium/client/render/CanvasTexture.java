package dev.vanadium.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** CPU pixels and the reusable GPU image they update. External providers borrow the image across resource reloads. */
public final class CanvasTexture implements AutoCloseable {
	private final String label;
	private final NativeImage pixels;
	private final @Nullable Identifier id;
	private @Nullable TextureResources resources;

	public CanvasTexture(String label, int width, int height, @Nullable Identifier id) {
		this.label = label;
		this.id = id;
		this.pixels = new NativeImage(width, height, false);
	}

	public NativeImage getPixels() { return pixels; }

	public GpuTextureView textureView() {
		if (resources == null) throw new IllegalStateException("Texture has not been uploaded: " + label);
		return resources.textureView();
	}

	public void upload() {
		if (resources == null) {
			resources = TextureResources.from2dImage(() -> label, pixels);
			if (id != null) Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(resources));
		} else {
			pixels.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), resources.texture());
		}
	}

	@Override
	public void close() {
		if (resources != null) {
			if (id != null) Minecraft.getInstance().getTextureManager().release(id);
			resources.close();
			resources = null;
		}
		pixels.close();
	}
}
