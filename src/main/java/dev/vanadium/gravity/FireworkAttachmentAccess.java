package dev.vanadium.gravity;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Carries a live boost's rider through the entity copy used by dimension travel. */
public interface FireworkAttachmentAccess {
	@Nullable UUID vanadium$boostedEntity();
}
