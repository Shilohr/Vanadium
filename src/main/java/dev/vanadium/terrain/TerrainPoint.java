package dev.vanadium.terrain;

import dev.vanadium.cube.SeamLayout;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Physical body, storage-axis orientation and body-local position for environmental queries.
 * A page is upright in its own face; its storage X must never select a legacy strip. */
public record TerrainPoint(SeamLayout layout, int region, Vec3 local) {
	public static @Nullable SeamLayout layout(Level level) {
		if (level instanceof ServerLevel server) return SeamLayout.of(TerrainStorage.terrainLevel(server));
		var bindings = TerrainView.bindings(level);
		if (level.isClientSide() && bindings != null && bindings.legacy() != null)
			return SeamLayout.clientLayout(bindings.legacy().container().dimension());
		return SeamLayout.of(level);
	}

	public static @Nullable TerrainPoint at(Level level, Vec3 storage) {
		var layout = SeamLayout.of(level);
		int x = Mth.floor(storage.x), z = Mth.floor(storage.z);
		if (layout != null) {
			int region = layout.regionAt(x, z);
			return region < 0 ? null : new TerrainPoint(layout, region, layout.cubeOffset(region, storage.x, storage.y, storage.z));
		}
		var bindings = TerrainView.bindings(level);
		var page = bindings == null ? null : bindings.pageFrameAt(level.dimension(), x, z);
		if (page == null) return null;
		layout = layout(level);
		var frame = page.coordinates();
		return layout == null ? null : new TerrainPoint(layout, frame.face().ordinal(), frame.localPoint(storage));
	}
}
