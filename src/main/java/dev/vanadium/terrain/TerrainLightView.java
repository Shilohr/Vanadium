package dev.vanadium.terrain;

import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;

import java.util.Arrays;

/** A light section in the observer's axes. Uniform sections take one byte per layer. */
public record TerrainLightView(int sectionY, byte[] sky, byte[] block) {
	public static final StreamCodec<ByteBuf, TerrainLightView> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, TerrainLightView::sectionY, ByteBufCodecs.byteArray(2048), TerrainLightView::sky,
		ByteBufCodecs.byteArray(2048), TerrainLightView::block, TerrainLightView::new);

	public TerrainLightView {
		validate(sky);
		validate(block);
	}

	private static void validate(byte[] bytes) {
		if (bytes.length != 2048 && (bytes.length != 1 || Byte.toUnsignedInt(bytes[0]) > 15))
			throw new IllegalArgumentException("Invalid terrain light section");
	}

	public static DataLayer unpack(byte[] bytes) { return bytes.length == 1 ? new DataLayer(bytes[0]) : new DataLayer(bytes); }

	record Layers(DataLayer sky, DataLayer block) {
		TerrainLightView packet(int y) { return new TerrainLightView(y, pack(sky), pack(block)); }
		static Layers read(ServerLevel level, SectionPos section) {
			var engine = level.getLightEngine();
			var sky = engine.getLayerListener(LightLayer.SKY);
			var skyData = sky.getDataLayerData(section);
			var block = engine.getLayerListener(LightLayer.BLOCK).getDataLayerData(section);
			return new Layers(skyData == null ? implicitSky(sky, section) : skyData, block == null ? new DataLayer() : block);
		}
	}

	private static byte[] pack(DataLayer layer) {
		var data = layer.copy().getData();
		int first = data[0] & 255;
		if ((first >> 4) == (first & 15) && Arrays.mismatch(data, 1, data.length, data, 0, data.length - 1) < 0)
			return new byte[] {(byte) (first & 15)};
		return data;
	}

	/** Vanilla repeats the nearest higher data layer's bottom row through a missing sky section. */
	private static DataLayer implicitSky(LayerLightEventListener sky, SectionPos section) {
		var at = new BlockPos.MutableBlockPos();
		int first = sky.getLightValue(section.origin());
		var data = new DataLayer(first);
		for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
			int value = sky.getLightValue(at.set(section.minBlockX() + x, section.minBlockY(), section.minBlockZ() + z));
			if (value != first) for (int y = 0; y < 16; y++) data.set(x, y, z, value);
		}
		return data;
	}
}
