package dev.vanadium.client;

/** A particle that can move into the face region of the camera. */
public interface SeamParticle {
	double vanadium$x();

	double vanadium$z();

	/** Applies a seam motion to the position, the last position and the velocity. */
	void vanadium$move(int[] motion);
}
