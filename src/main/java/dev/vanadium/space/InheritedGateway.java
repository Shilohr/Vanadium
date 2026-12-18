package dev.vanadium.space;

import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;

public interface InheritedGateway {
	/** An exit in another fragment, including vanilla's non-exact landing search in that fragment. */
	GlobalPos vanadium$remoteLanding(ServerLevel level);
}
