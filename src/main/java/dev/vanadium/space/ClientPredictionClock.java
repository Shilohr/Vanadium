package dev.vanadium.space;

/** Extrapolation expires in network ticks, rather than accelerated simulation ticks. */
public final class ClientPredictionClock {
	private double clock, target;
	private int age;
	public void synchronize(double clock, double simulationTicks) {
		this.clock = clock; target = simulationTicks; age = 0;
	}
	public double advance(double now) {
		if (age++ < 40) target += Math.max(0, now - clock);
		clock = now;
		return target;
	}
}
