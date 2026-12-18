package dev.vanadium.space.simulation;

import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Shared physics with cancellable prediction and bounded, exact rewind checkpoints. Never edits the draft. */
public final class SimulationPreview implements AutoCloseable {
	public record Prediction(double horizon, NavigableMap<Double, SolarSimulation> checkpoints, List<ImpactEvent> events) {
		/** Index immediately before or after a group of simultaneous events. */
		public int eventCount(double ticks, boolean inclusive) {
			int low = 0, high = events.size();
			while (low < high) {
				int mid = low + (high - low) / 2;
				double time = events.get(mid).ticks();
				if (time < ticks || inclusive && time == ticks) low = mid + 1;
				else high = mid;
			}
			return low;
		}

		public SolarSimulation at(double ticks) {
			return at(ticks, () -> Thread.currentThread().isInterrupted());
		}
		/** Blocking replay for non-UI callers. A work budget is not a successful seek. */
		public SolarSimulation at(double ticks, BooleanSupplier cancelled) {
			if (!Double.isFinite(ticks)) throw new IllegalArgumentException("Invalid replay time");
			double target = Math.clamp(ticks, 0, horizon);
			var state = start(target, Long.MAX_VALUE);
			while (!advance(state, target, Long.MAX_VALUE, cancelled)) {
				if (cancelled.getAsBoolean()) throw new CancellationException();
			}
			if (cancelled.getAsBoolean()) throw new CancellationException();
			return state;
		}

		private SolarSimulation start(double target, long through) {
			var entry = checkpoints.floorEntry(target);
			if (entry.getValue().sequence() > through) entry = checkpoints.lowerEntry(entry.getKey());
			return entry.getValue().copy();
		}

		private boolean advance(SolarSimulation state, double target, long through, BooleanSupplier cancelled) {
			// At a selected boundary, don't step past another event bearing the same timestamp.
			double end = through == Long.MAX_VALUE || target == 0 ? target : Math.nextDown(target);
			if (state.ticks() < end && state.advanceTo(end, 4096, cancelled) == 4096) return false;
			if (cancelled.getAsBoolean()) return false;
			if (target != 0 || through != Long.MAX_VALUE) state.sampleDrift(target, events, through);
			return true;
		}
	}
	private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Vanadium solar preview");
		thread.setDaemon(true);
		return thread;
	});
	private final ExecutorService replayWorker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Vanadium solar replay");
		thread.setDaemon(true);
		return thread;
	});
	public record Replay(double requested, SolarSimulation state, boolean complete) {}
	private static final class ReplayJob {
		final Job owner;
		final double target;
		final long through;
		volatile Replay result;
		ReplayJob(Job owner, double target, long through, SolarSimulation state, boolean complete) {
			this.owner = owner; this.target = target; this.through = through;
			result = new Replay(target, state, complete);
		}
	}
	/** A cancelled worker can finish writing only its own job, never the currently selected forecast. */
	private static final class Job {
		final double horizon;
		volatile Prediction prediction;
		volatile String failure;
		volatile boolean working = true;
		Job(double horizon, Prediction prediction) { this.horizon = horizon; this.prediction = prediction; }
	}
	private volatile Job current;
	private volatile ReplayJob replay;
	private volatile boolean closed;

	public synchronized void predict(SystemDefinition definition, double horizon) {
		if (closed) throw new IllegalStateException("Preview is closed");
		if (!Double.isFinite(horizon) || horizon < 0) throw new IllegalArgumentException("Invalid prediction horizon");
		var initial = new SolarSimulation(definition);
		var first = new TreeMap<Double, SolarSimulation>();
		first.put(0.0, initial.copy());
		var job = new Job(horizon, new Prediction(0, java.util.Collections.unmodifiableNavigableMap(first), List.of()));
		current = job;
		replay = new ReplayJob(job, 0, Long.MAX_VALUE, initial.copy(), true);
		worker.execute(() -> {
			try {
				var checkpoints = new TreeMap<Double, SolarSimulation>();
				checkpoints.put(0.0, initial.copy());
				double interval = Math.max(1, Math.ceil(horizon / 256));
				for (double target = interval; ; target += interval) {
					double end = Math.min(horizon, target);
					while (initial.ticks() < Math.ceil(end)) {
						if (closed || current != job) return;
						int steps = initial.advanceTo(Math.ceil(end), 4096, () -> closed || current != job);
						if (steps == 0) break;
					}
					var events = initial.events();
					if (initial.ticks() > end) events = events.stream().filter(e -> e.ticks() <= end).toList();
					var forecast = new Prediction(end, checkpoints, events);
					checkpoints.put(end, initial.ticks() == end ? initial.copy() : forecast.at(end, () -> closed || current != job));
					if (closed || current != job) return;
					job.prediction = new Prediction(end, java.util.Collections.unmodifiableNavigableMap(new TreeMap<>(checkpoints)), events);
					if (end == horizon) break;
				}
			} catch (RuntimeException error) {
				job.failure = error.toString();
			} finally {
				job.working = false;
			}
		});
	}

	/** Latest request wins. Published snapshots belong to one definition and never mutate on the UI thread. */
	public void seek(double ticks) { seek(ticks, Long.MAX_VALUE); }
	public void seek(ImpactEvent event) { seek(event.ticks(), event.sequence()); }

	private synchronized void seek(double ticks, long through) {
		if (closed) throw new IllegalStateException("Preview is closed");
		if (!Double.isFinite(ticks)) throw new IllegalArgumentException("Invalid replay time");
		var owner = current;
		if (owner == null) throw new IllegalStateException("No prediction");
		var forecast = owner.prediction;
		double target = Math.clamp(ticks, 0, forecast.horizon());
		// A later forecast checkpoint may discover a contact at the old horizon itself.
		long expected = through == Long.MAX_VALUE ? (target == 0 ? 0 : forecast.eventCount(target, true)) : through;
		if (replay != null && replay.owner == owner && replay.target == target && replay.through == through
			&& (!replay.result.complete() || replay.result.state().sequence() == expected)) return;
		var state = forecast.start(target, through);
		boolean complete = state.ticks() == target && state.sequence() == expected;
		var job = new ReplayJob(owner, target, through, state.copy(), complete);
		replay = job;
		if (job.result.complete()) return;
		replayWorker.execute(() -> {
			BooleanSupplier cancelled = () -> closed || current != owner || replay != job;
			try {
				while (!cancelled.getAsBoolean()) {
					boolean arrived = forecast.advance(state, target, through, cancelled);
					if (cancelled.getAsBoolean()) return;
					job.result = new Replay(target, state.copy(), arrived);
					if (arrived) return;
				}
			} catch (RuntimeException error) {
				if (!cancelled.getAsBoolean()) owner.failure = error.toString();
			}
		});
	}

	public Replay replay() { var job = replay; return job == null ? null : job.result; }
	public boolean seeking() { var result = replay(); return !closed && result != null && !result.complete(); }
	public Prediction prediction() { var job = current; return job == null ? null : job.prediction; }
	public boolean working() { var job = current; return !closed && job != null && job.working; }
	public String failure() { var job = current; return job == null ? null : job.failure; }
	public double horizon() { var job = current; return job == null ? 0 : job.horizon; }
	@Override public synchronized void close() { closed = true; worker.shutdownNow(); replayWorker.shutdownNow(); }
}
