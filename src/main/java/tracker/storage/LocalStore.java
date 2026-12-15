package tracker.storage;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import tracker.core.RunningSession;
import tracker.core.Session;
import tracker.core.TaskNames;

/**
 * Everything the app keeps on disk, as plain text files in one folder:
 * <ul>
 *   <li>{@code sessions.tsv}: every finished session, one per line, only ever appended to</li>
 *   <li>{@code active.properties}: a checkpoint of the running session, for crash recovery</li>
 *   <li>{@code synced.txt}: ids of sessions already sent, one per line</li>
 *   <li>{@code sheet-id.txt}: the Google spreadsheet this app created</li>
 * </ul>
 * The folder is readable only by its owner, because it also holds the Google sign-in token.
 */
public final class LocalStore {

    private final Path sessions;
    private final Path active;
    private final Path synced;
    private final Path sheetId;

    public LocalStore(Path dir) throws IOException {
        Files.createDirectories(dir);
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        } // Windows: folders under the user profile are already private to the user
        this.sessions = dir.resolve("sessions.tsv");
        this.active = dir.resolve("active.properties");
        this.synced = dir.resolve("synced.txt");
        this.sheetId = dir.resolve("sheet-id.txt");
    }

    public static Path defaultDir() {
        return Path.of(System.getProperty("user.home"), ".timetracker");
    }

    /** Saves a finished session. Written with SYNC so it is on disk before this returns. */
    public void append(Session s) throws IOException {
        String line = String.join("\t", s.id(), TaskNames.clean(s.task()), s.mode().name(),
                s.start().toString(), s.end().toString(), s.active().toString()) + "\n";
        if (!endsWithNewline()) line = "\n" + line; // a crash mid-write left half a line; don't glue onto it
        Files.writeString(sessions, line, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
    }

    /** All saved sessions, oldest first. Lines that don't parse (half-written by a crash) are skipped. */
    public List<Session> sessions() throws IOException {
        List<Session> out = new ArrayList<>();
        if (!Files.exists(sessions)) return out;
        for (String line : Files.readAllLines(sessions, StandardCharsets.UTF_8)) {
            String[] f = line.split("\t", -1);
            if (f.length != 6) continue;
            try {
                out.add(new Session(f[0], f[1], Session.Mode.valueOf(f[2]),
                        Instant.parse(f[3]), Instant.parse(f[4]), Duration.parse(f[5])));
            } catch (RuntimeException badLine) {
                // half-written line: skip it
            }
        }
        return out;
    }

    public void markSynced(String id) throws IOException {
        Files.writeString(synced, id + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.SYNC);
    }

    /** Sessions not yet sent, oldest first. */
    public List<Session> unsynced() throws IOException {
        Set<String> done = Files.exists(synced)
                ? new HashSet<>(Files.readAllLines(synced, StandardCharsets.UTF_8))
                : Set.of();
        return sessions().stream().filter(s -> !done.contains(s.id())).toList();
    }

    /** Forget what was sent, so every session goes to a new destination. */
    public void clearSynced() throws IOException {
        Files.deleteIfExists(synced);
    }

    public Optional<String> sheetId() throws IOException {
        return Files.exists(sheetId) ? Optional.of(Files.readString(sheetId).strip()).filter(s -> !s.isEmpty()) : Optional.empty();
    }

    public void saveSheetId(String id) throws IOException {
        Files.writeString(sheetId, id, StandardCharsets.UTF_8);
    }

    public void clearSheetId() throws IOException {
        Files.deleteIfExists(sheetId);
    }

    /** Records the running session's state, so it can be recovered if the app dies. */
    public void checkpoint(RunningSession r, Instant now) throws IOException {
        Properties p = new Properties();
        p.setProperty("id", r.id());
        p.setProperty("task", r.task());
        p.setProperty("mode", r.mode().name());
        if (r.target() != null) p.setProperty("target", r.target().toString());
        p.setProperty("start", r.start().toString());
        p.setProperty("banked", r.banked().toString());
        if (r.resumedAt() != null) p.setProperty("resumedAt", r.resumedAt().toString());
        p.setProperty("lastSeen", now.toString());
        Path tmp = active.resolveSibling("active.properties.tmp");
        try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            p.store(w, "Running session checkpoint");
        }
        // Atomic replace: a crash leaves either the old checkpoint or the new one, never half of one.
        Files.move(tmp, active, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public void clearCheckpoint() throws IOException {
        Files.deleteIfExists(active);
    }

    /**
     * After a crash: the session that was running, ended at its last checkpoint. If that session
     * was already saved (the crash came between saving and clearing the checkpoint), the stale
     * checkpoint is removed and nothing is returned, so it is never logged twice.
     */
    public Optional<Session> recover(ZoneId zone) throws IOException {
        if (!Files.exists(active)) return Optional.empty();
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(active, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        String id = p.getProperty("id");
        if (id == null || sessions().stream().anyMatch(s -> s.id().equals(id))) {
            clearCheckpoint();
            return Optional.empty();
        }
        try {
            Clock atLastSeen = Clock.fixed(Instant.parse(p.getProperty("lastSeen")), zone);
            String target = p.getProperty("target");
            String resumedAt = p.getProperty("resumedAt");
            RunningSession restored = RunningSession.restore(id, p.getProperty("task"),
                    Session.Mode.valueOf(p.getProperty("mode")),
                    target == null ? null : Duration.parse(target), atLastSeen,
                    Instant.parse(p.getProperty("start")), Duration.parse(p.getProperty("banked")),
                    resumedAt == null ? null : Instant.parse(resumedAt));
            return Optional.of(restored.stop());
        } catch (RuntimeException unreadable) {
            // Keep the file for a human to look at, but don't fail every launch on it.
            Files.move(active, active.resolveSibling("active.properties.bad"), StandardCopyOption.REPLACE_EXISTING);
            return Optional.empty();
        }
    }

    private boolean endsWithNewline() throws IOException {
        if (!Files.exists(sessions) || Files.size(sessions) == 0) return true;
        try (SeekableByteChannel ch = Files.newByteChannel(sessions)) {
            ByteBuffer last = ByteBuffer.allocate(1);
            ch.position(ch.size() - 1).read(last);
            return last.get(0) == '\n';
        }
    }
}
