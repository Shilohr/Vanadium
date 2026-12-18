package dev.vanadium.space;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.terrain.LegacyTerrainLayout;
import dev.vanadium.terrain.TerrainAddress.Cell;
import dev.vanadium.terrain.TerrainBlockAccess;
import dev.vanadium.terrain.TerrainFace;
import dev.vanadium.terrain.TerrainPortalSearch;
import dev.vanadium.terrain.TerrainResolver;
import dev.vanadium.terrain.TerrainStorage;
import dev.vanadium.terrain.TerrainTravel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import java.util.Optional;

/** The Nether keeps its original lattice when an impact moves the Overworld end of a portal. */
public final class NetherPortals {
	private NetherPortals() {}

	public static @Nullable GlobalPos exit(ServerLevel bank, ServerLevel target, BlockPos entrance, Vec3 traveler, BlockPos scaled) {
		var source = TerrainStorage.terrainLevel(bank);
		var from = SeamLayout.of(source);
		var to = SeamLayout.of(target);
		var sourceBindings = TerrainBlockAccess.bindings(bank);
		var page = sourceBindings == null ? null : sourceBindings.pageFrameAt(bank.dimension(), entrance);
		var destination = TerrainBlockAccess.bindings(target);
		if (from == null || to == null || from.nether == to.nether) {
			if (page == null && (destination == null || !destination.hasPages())) return GlobalPos.of(target.dimension(), scaled);
			double scale = DimensionType.getTeleportationScale(source.dimensionType(), target.dimensionType());
			var cell = TerrainTravel.scaledCell(page == null ? null : page.coordinates(), traveler, scale);
			if (destination != null && destination.hasPages() && destination.legacy() == null)
				return pageExit(target, destination, TerrainFace.UP, cell);
			var point = target.getWorldBorder().clampToBounds(cell.x(), cell.y(), cell.z());
			return locate(target, point);
		}
		if (page != null) {
			var legacy = sourceBindings.legacy();
			var chart = legacy == null ? LegacyTerrainLayout.capture("portal", from) : legacy.layout();
			var face = chart.frame(page.coordinates().face().ordinal());
			entrance = face.storage(page.coordinates().local(entrance));
			traveler = page.coordinates().pointTo(face, traveler);
		}
		var world = SolarWorld.of(source.getServer());
		var home = source.getServer().overworld();
		if (world != null && SolarWorld.retired(home)) {
			if (target == home) {
				BlockPos search = home.getWorldBorder().clampToBounds(to.portalExit(from, traveler.x, traveler.y, traveler.z));
				// The nearest original frame need not be at the scaled coordinate (or on its
				// fragment). Only search the old world; vanilla may create portals only in the live one.
				var binding = TerrainBlockAccess.bindings(home);
				var frame = binding == null ? null : binding.frameAt(GlobalPos.of(home.dimension(), search));
				var partner = frame != null && binding.hasPages()
					? TerrainPortalSearch.existing(source.getServer(), binding, frame.coordinates().face(), frame.coordinates().local(search), 128)
					: home.getPortalForcer().findClosestPortalPosition(search, false, home.getWorldBorder()).map(p -> GlobalPos.of(home.dimension(), p));
				var resolved = world.terrain().resolve(partner.orElse(GlobalPos.of(home.dimension(), search)));
				if (TerrainStorage.terrainLevel(source.getServer().getLevel(resolved.dimension())) != home) {
					// A cold inherited frame has no POI until its chunk is materialized.
					// Vanilla's search only requests EMPTY status in its search radius.
					if (partner.isPresent()) source.getServer().getLevel(resolved.dimension()).getChunk(resolved.pos());
					return resolved;
				}
				// The partner was lost with unlandable debris. Preserve the normal surviving-spawn fallback.
				return world.resolveSpawn(home.getRespawnData()).globalPos();
			}
			if (to.nether) {
				var original = inHomeFrame(world.terrain(), from, entrance, traveler, SeamLayout.of(home));
				if (original != null) {
					from = SeamLayout.of(home);
					traveler = original;
				}
			}
		}
		return locate(target, to.portalExit(from, traveler.x, traveler.y, traveler.z));
	}

	private static @Nullable GlobalPos locate(ServerLevel target, BlockPos goal) {
		var stored = GlobalPos.of(target.dimension(), goal);
		var destination = TerrainBlockAccess.bindings(target);
		if (destination == null || !destination.hasPages()) return stored;
		var frame = destination.frameAt(stored);
		if (frame != null) return pageExit(target, destination, frame.coordinates().face(), frame.coordinates().local(goal));
		var layout = SeamLayout.of(target);
		if (layout == null) return stored;
		var chart = LegacyTerrainLayout.capture("portal", layout);
		int region = chart.regionAt(goal);
		if (region < 0) return null;
		var coordinates = chart.frame(region);
		return pageExit(target, destination, coordinates.face(), coordinates.local(goal));
	}

	private static @Nullable GlobalPos pageExit(ServerLevel target, TerrainResolver terrain, TerrainFace up, Cell goal) {
		int radius = target.dimension() == Level.NETHER ? 16 : 128;
		var existing = TerrainPortalSearch.existing(target.getServer(), terrain, up, goal, radius);
		if (existing.isPresent()) return existing.get();
		var owner = terrain.owner(goal);
		return owner == null ? null : owner.storage(goal);
	}

	private static @Nullable Vec3 inHomeFrame(TerrainLineage terrain, SeamLayout from, BlockPos entrance, Vec3 traveler, SeamLayout home) {
		int face = from.regionAt(entrance.getX(), entrance.getZ());
		if (face < 0) return null;
		var center = Vec3.atCenterOf(entrance);
		var original = terrain.origin(from.body.id(), from.cubeOffset(face, center.x, center.y, center.z));
		if (!original.body().equals(home.body.id())) return null;
		var relative = SeamInteraction.rotate(from.rotation(face), traveler.subtract(center));
		return TerrainLineage.storagePosition(home, original.local().add(relative));
	}
}
