package dev.vanadium.migration;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Journaled, same-filesystem migrations. Originals and receipts are retained in the save/config
 * directory. Only a durable, validated journal permits an atomic replacement or directory move.
 */
public final class MigrationFiles implements AutoCloseable {
	private static final Gson JSON = new Gson();
	private final Path root;
	private final Path journal;
	private final FileChannel channel;
	private final FileLock lock;
	private final Checkpoint checkpoint;

	@FunctionalInterface
	interface Checkpoint { void reached(String step) throws IOException; }
	private record Operation(String kind, String source, String target, String before, String after) {}

	public MigrationFiles(Path root) throws IOException {
		this(root, ignored -> {});
	}

	MigrationFiles(Path root, Checkpoint checkpoint) throws IOException {
		this.root = root.toRealPath();
		this.journal = this.root.resolve(".vanadium-migration/v1");
		this.checkpoint = checkpoint;
		Files.createDirectories(this.journal);
		this.forceAncestors(this.journal);
		this.channel = FileChannel.open(this.journal.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
		FileLock acquired = null;
		try {
			acquired = this.channel.tryLock();
			if (acquired == null) throw new IOException("Vanadium migration is already in progress: " + root);
			this.lock = acquired;
			this.recover();
		} catch (Throwable error) {
			if (acquired != null) acquired.close();
			this.channel.close();
			throw error;
		}
	}

	private void recover() throws IOException {
		try (var attempts = Files.list(this.journal)) {
			for (Path attempt : attempts.filter(Files::isDirectory).sorted().toList()) {
				Path receipt = attempt.resolve("operation.json");
				if (Files.exists(receipt) && !Files.exists(attempt.resolve("complete"))) {
					Operation op;
					try { op = JSON.fromJson(Files.readString(receipt), Operation.class); }
					catch (RuntimeException e) { throw new IOException("Unreadable migration receipt " + receipt, e); }
					this.apply(attempt, op);
				}
			}
		}
	}

	/** Destination conflicts are never merged or overwritten. */
	public void move(String from, String to) throws IOException {
		Path source = this.path(from);
		Path target = this.path(to);
		if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return;
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Both legacy and Vanadium data exist: " + source + " and " + target);
		String hash = digest(source);
		Path attempt = this.begin(source);
		this.prepare(attempt, new Operation("move", from, to, hash, hash));
	}

	public void replace(String name, byte[] content) throws IOException {
		Path source = this.path(name);
		if (java.util.Arrays.equals(Files.readAllBytes(source), content)) return;
		String before = digest(source);
		Path attempt = this.begin(source);
		Path replacement = attempt.resolve("replacement");
		Files.write(replacement, content, StandardOpenOption.CREATE_NEW);
		forceFile(replacement);
		this.prepare(attempt, new Operation("replace", name, name, before, digest(replacement)));
	}

	private Path begin(Path source) throws IOException {
		checkInterrupted();
		Path attempt = this.journal.resolve(UUID.randomUUID().toString());
		Files.createDirectory(attempt);
		copy(source, attempt.resolve("original"));
		if (!digest(source).equals(digest(attempt.resolve("original")))) throw new IOException("Migration source changed while backing up " + source);
		this.checkpoint.reached("backed-up");
		return attempt;
	}

	private void prepare(Path attempt, Operation op) throws IOException {
		if (!digest(attempt.resolve("original")).equals(op.before)) throw new IOException("Invalid migration backup " + attempt);
		Path pending = attempt.resolve("operation.pending");
		Files.writeString(pending, JSON.toJson(op), StandardOpenOption.CREATE_NEW);
		forceFile(pending);
		Files.move(pending, attempt.resolve("operation.json"), StandardCopyOption.ATOMIC_MOVE);
		forceDirectory(attempt);
		forceDirectory(this.journal);
		this.checkpoint.reached("prepared");
		this.apply(attempt, op);
	}

	private void apply(Path attempt, Operation op) throws IOException {
		checkInterrupted();
		if (op == null || (!"move".equals(op.kind) && !"replace".equals(op.kind))) throw new IOException("Invalid migration operation " + attempt);
		Path source = this.path(op.source), target = this.path(op.target);
		if (!digest(attempt.resolve("original")).equals(op.before)) throw new IOException("Migration backup checksum mismatch " + attempt);
		boolean installed = Files.exists(target, LinkOption.NOFOLLOW_LINKS) && digest(target).equals(op.after);
		if (op.kind.equals("move")) {
			if (installed && Files.exists(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Ambiguous migration state: " + source);
			if (!installed) {
				if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || !digest(source).equals(op.before)) throw new IOException("Migration path changed: " + source);
				Files.createDirectories(target.getParent());
				Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
			}
		} else if (!installed) {
			Path replacement = attempt.resolve("replacement");
			if (!source.equals(target) || !digest(source).equals(op.before) || !digest(replacement).equals(op.after)) {
				throw new IOException("Migration file changed: " + source);
			}
			Path pending = attempt.resolve("install.pending");
			Files.copy(replacement, pending, StandardCopyOption.REPLACE_EXISTING);
			forceFile(pending);
			Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		}
		this.checkpoint.reached("installed");
		this.forceAncestors(source.getParent());
		this.forceAncestors(target.getParent());
		Files.writeString(attempt.resolve("complete"), "v1\n", StandardOpenOption.CREATE_NEW);
		forceFile(attempt.resolve("complete"));
		forceDirectory(attempt);
	}

	private Path path(String relative) throws IOException {
		if (relative == null) throw new IOException("Missing migration path");
		Path path = this.root.resolve(relative).normalize();
		if (!path.startsWith(this.root) || path.equals(this.root) || path.startsWith(this.root.resolve(".vanadium-migration"))) {
			throw new IOException("Invalid migration path: " + relative);
		}
		for (Path at = path; !at.equals(this.root); at = at.getParent()) {
			if (Files.isSymbolicLink(at)) throw new IOException("Migration requires a regular file/directory: " + at);
		}
		return path;
	}

	private static void copy(Path source, Path target) throws IOException {
		checkInterrupted();
		if (Files.isSymbolicLink(source)) throw new IOException("Symbolic link in migration data: " + source);
		if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
			Files.createDirectory(target);
			try (var entries = Files.list(source)) {
				for (Path path : entries.sorted().toList()) copy(path, target.resolve(path.getFileName()));
			}
			forceDirectory(target);
		} else {
			if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing or non-regular migration data: " + source);
			Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
			forceFile(target);
		}
	}

	private static String digest(Path path) throws IOException {
		checkInterrupted();
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in migration data: " + path);
			if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
				try (var paths = Files.list(path)) {
					for (Path child : paths.sorted().toList()) {
						digest.update(child.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
						digest.update((byte) 0);
						digest.update(digest(child).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
					}
				}
			} else {
				if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing migration data: " + path);
				try (var input = Files.newInputStream(path)) {
					byte[] buffer = new byte[65536];
					for (int count; (count = input.read(buffer)) != -1;) {
						checkInterrupted();
						digest.update(buffer, 0, count);
					}
				}
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}

	private static void checkInterrupted() throws InterruptedIOException {
		if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Vanadium migration interrupted");
	}

	private static void forceFile(Path path) throws IOException {
		try (var file = FileChannel.open(path, StandardOpenOption.WRITE)) { file.force(true); }
	}

	private static void forceDirectory(Path path) throws IOException {
		// The Windows Java filesystem provider does not expose directory handles.
		if (System.getProperty("os.name").startsWith("Windows")) return;
		try (var directory = FileChannel.open(path, StandardOpenOption.READ)) { directory.force(true); }
	}

	private void forceAncestors(Path path) throws IOException {
		for (Path at = path; at.startsWith(this.root); at = at.getParent()) forceDirectory(at);
	}

	@Override
	public void close() throws IOException {
		try { this.lock.close(); }
		finally { this.channel.close(); }
	}
}
