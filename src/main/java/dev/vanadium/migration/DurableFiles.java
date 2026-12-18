package dev.vanadium.migration;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Durable same-directory publication: a complete staging file is forced, atomically renamed over the target and the
 * containing directory is forced. Journaled migrations use the same rule; impact and entity receipts need it too,
 * because after a power loss the rename alone does not guarantee that the new directory entry survives.
 */
public final class DurableFiles {
	private DurableFiles() {}

	@FunctionalInterface
	public interface Writer { void write(Path staging) throws IOException; }

	/** The file and directory synchronization operations used by atomic publication. */
	interface Sync {
		void forceFile(Path file) throws IOException;
		void forceDirectory(Path directory) throws IOException;
	}

	private static final Sync SYSTEM = new Sync() {
		@Override public void forceFile(Path file) throws IOException { DurableFiles.forceFile(file); }
		@Override public void forceDirectory(Path directory) throws IOException { DurableFiles.forceDirectory(directory); }
	};

	/** Publishes {@code data} to {@code target}. The previous target stays intact until the rename. */
	public static void publish(Path root, Path target, byte[] data) throws IOException {
		publish(root, target, staging -> Files.write(staging, data), SYSTEM);
	}

	/** Publishes a file that {@code writer} creates at the given staging path. */
	public static void publish(Path root, Path target, Writer writer) throws IOException {
		publish(root, target, writer, SYSTEM);
	}

	static void publish(Path root, Path target, Writer writer, Sync sync) throws IOException {
		root = root.toAbsolutePath().normalize();
		target = target.toAbsolutePath().normalize();
		Path directory = target.getParent();
		if (directory == null || !directory.startsWith(root)) throw new IOException("Receipt outside save: " + target);
		Files.createDirectories(directory);
		Path staging = target.resolveSibling(target.getFileName() + ".next-" + java.util.UUID.randomUUID());
		writer.write(staging);
		sync.forceFile(staging);
		Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		// The rename is only durable once its directory entry is forced. Callers must not
		// acknowledge work when this step fails, even though the new name may already be visible.
		forceAncestors(root, directory, sync);
	}

	/** Include the known durable save root. An existing directory may be left by an interrupted first publication. */
	public static void forceAncestors(Path root, Path directory) throws IOException {
		forceAncestors(root.toAbsolutePath().normalize(), directory.toAbsolutePath().normalize(), SYSTEM);
	}

	private static void forceAncestors(Path root, Path directory, Sync sync) throws IOException {
		if (!directory.startsWith(root)) throw new IOException("Directory outside save: " + directory);
		for (Path at = directory; ; at = at.getParent()) {
			sync.forceDirectory(at);
			if (at.equals(root)) return;
		}
	}

	/** Forces a regular file so its contents are durable before the rename that references it. */
	public static void forceFile(Path path) throws IOException {
		try (var file = FileChannel.open(path, StandardOpenOption.WRITE)) { file.force(true); }
	}

	/** Forces the directory entry of a published name. Windows has no directory handle in the Java filesystem API. */
	public static void forceDirectory(Path path) throws IOException {
		if (System.getProperty("os.name").startsWith("Windows")) return;
		try (var directory = FileChannel.open(path, StandardOpenOption.READ)) { directory.force(true); }
	}
}
