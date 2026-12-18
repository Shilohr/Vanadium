package dev.vanadium.client.mixin.sky;

import net.minecraft.client.renderer.CloudRenderer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(CloudRenderer.class)
public interface CloudRendererAccessor {
	@Accessor("texture")
	CloudRenderer.@Nullable TextureData vanadium$texture();

	@Invoker("packCellData")
	static long vanadium$packCell(int color, boolean north, boolean east, boolean south, boolean west) {
		throw new AssertionError();
	}

	@Accessor("texture")
	void vanadium$setTexture(CloudRenderer.@Nullable TextureData texture);
}
