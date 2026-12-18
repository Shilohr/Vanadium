package dev.vanadium.seam;

import dev.vanadium.cube.SeamLayout;
import dev.vanadium.network.CubeNetworking;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.function.Supplier;

/** Item rays use the same eye as the crosshair, including camera-only crouch and obstruction easing. */
public final class ItemAim {
	private ItemAim() {}

	/** Implemented by the local player without loading client classes on the server. */
	public interface Source {
		Vec3 vanadium$itemEye();
	}

	/** One pending eye per connection, matched to the vanilla item-use sequence. */
	public interface Receiver {
		void vanadium$receiveItemEye(CubeNetworking.ItemEyePayload payload);
	}

	private record Eye(Player player, Vec3 position) {}

	private static final ThreadLocal<Eye> ACTIVE = new ThreadLocal<>();

	public static Vec3 eye(Player player, Vec3 vanillaEye) {
		Eye active = ACTIVE.get();
		if (active != null && active.player() == player) {
			return active.position();
		}
		return player instanceof Source source ? source.vanadium$itemEye() : SeamCrossing.shownEye(player, vanillaEye);
	}

	/** Match the camera's precise tick-end direction rather than vanilla's quantized trigonometry. */
	public static Vec3 look(Player player) {
		if (SeamLayout.of(player.level()) == null) {
			return player.getViewVector(1.0F);
		}
		double yaw = Math.toRadians(player.getYRot());
		double pitch = Math.toRadians(player.getXRot());
		double horizontal = Math.cos(pitch);
		return new Vec3(-Math.sin(yaw) * horizontal, -Math.sin(pitch), Math.cos(yaw) * horizontal);
	}

	/**
	 * The server retains its position, reach and collision checks. Only a bounded eye offset is supplied by the
	 * client, for this item use; neither a target block nor a client-selected reach is accepted.
	 */
	public static <T> T use(Player player, Vec3 offset, Supplier<T> action) {
		Vec3 vanillaEye = player.getEyePosition();
		if (SeamLayout.of(player.level()) == null || !validOffset(offset, vanillaEye.subtract(player.position()), player.getScale())) {
			return action.get();
		}
		Vec3 eye = SeamCrossing.clearEye(player, vanillaEye, player.position().add(offset));
		Eye previous = ACTIVE.get();
		ACTIVE.set(new Eye(player, eye));
		try {
			return action.get();
		} finally {
			if (previous == null) {
				ACTIVE.remove();
			} else {
				ACTIVE.set(previous);
			}
		}
	}

	/** Allows full body tilt and pose interpolation, but never an arbitrary remote ray origin. */
	static boolean validOffset(Vec3 offset, Vec3 vanillaOffset, double scale) {
		return Double.isFinite(offset.x) && Double.isFinite(offset.y) && Double.isFinite(offset.z)
			&& offset.distanceToSqr(vanillaOffset) <= 4.0 * scale * scale;
	}
}
