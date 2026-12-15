package tracker.storage;

import static java.time.Duration.ofMinutes;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tracker.core.MutableClock;
import tracker.core.RunningSession;
import tracker.core.Session;
import tracker.core.Session.Mode;

class LocalStoreTest {

    static final ZoneId ZONE = ZoneId.of("Europe/London");
    @TempDir Path dir;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-15T10:00:00Z"), ZONE);

    @Test
    void savedSessionsReloadAfterRestart() throws IOException {
        RunningSession r = RunningSession.start("Mario Kart 8 Deluxe", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(25));
        Session s = r.stop();
        new LocalStore(dir).append(s);
        assertEquals(List.of(s), new LocalStore(dir).sessions());
    }

    @Test
    void pastedTabsAndLineBreaksInNameDontBreakTheFile() throws IOException {
        LocalStore store = new LocalStore(dir);
        Session messy = new Session("id-1", "Mario\tKart\n8\r\nDeluxe", Mode.STOPWATCH,
                clock.instant(), clock.instant().plusSeconds(60), ofMinutes(1));
        store.append(messy);
        store.append(new Session("id-2", "Read", Mode.STOPWATCH, clock.instant(), clock.instant(), ofMinutes(0)));
        List<Session> back = store.sessions();
        assertEquals(2, back.size());
        assertEquals("Mario Kart 8 Deluxe", back.get(0).task());
        assertEquals(2, Files.readAllLines(dir.resolve("sessions.tsv")).size());
    }

    @Test
    void halfWrittenLineFromACrashIsSkippedAndNotGluedOnto() throws IOException {
        LocalStore store = new LocalStore(dir);
        Files.writeString(dir.resolve("sessions.tsv"), "id-0\tHalf a li", StandardCharsets.UTF_8, StandardOpenOption.CREATE);
        Session s = new Session("id-1", "Read", Mode.STOPWATCH, clock.instant(), clock.instant(), ofMinutes(0));
        store.append(s);
        assertEquals(List.of(s), store.sessions());
    }

    @Test
    void crashMidSessionIsRecoveredUpToLastCheckpoint() throws IOException {
        LocalStore store = new LocalStore(dir);
        RunningSession r = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(10));
        r.pause();
        clock.advance(ofMinutes(5));
        r.resume();
        clock.advance(ofMinutes(20));
        store.checkpoint(r, clock.instant());
        clock.advance(ofMinutes(60)); // app dead; this hour must not count

        Session recovered = new LocalStore(dir).recover(ZONE).orElseThrow();
        assertEquals(r.id(), recovered.id());
        assertEquals("Read", recovered.task());
        assertEquals(ofMinutes(30), recovered.active());
        assertEquals(Instant.parse("2026-12-15T10:35:00Z"), recovered.end());
    }

    @Test
    void crashWhilePausedRecoversBankedTime() throws IOException {
        LocalStore store = new LocalStore(dir);
        RunningSession r = RunningSession.start("Run", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(7));
        r.pause();
        clock.advance(ofMinutes(3));
        store.checkpoint(r, clock.instant());
        Session recovered = store.recover(ZONE).orElseThrow();
        assertEquals(ofMinutes(7), recovered.active());
        assertEquals(Mode.TIMER, recovered.mode());
    }

    @Test
    void crashBetweenSavingAndClearingCheckpointDoesNotCreateASecondSession() throws IOException {
        LocalStore store = new LocalStore(dir);
        RunningSession r = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(10));
        store.checkpoint(r, clock.instant());
        store.append(r.stop());
        // crash here: the checkpoint was never cleared

        LocalStore afterRestart = new LocalStore(dir);
        assertEquals(Optional.empty(), afterRestart.recover(ZONE));
        assertFalse(Files.exists(dir.resolve("active.properties")), "stale checkpoint removed");
        assertEquals(1, afterRestart.sessions().size());
    }

    @Test
    void nothingToRecoverAfterCleanStop() throws IOException {
        LocalStore store = new LocalStore(dir);
        RunningSession r = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        store.checkpoint(r, clock.instant());
        store.append(r.stop());
        store.clearCheckpoint();
        assertEquals(Optional.empty(), store.recover(ZONE));
    }

    @Test
    void unreadableCheckpointIsSetAsideInsteadOfFailingEveryLaunch() throws IOException {
        Files.writeString(dir.resolve("active.properties"), "id=x\nlastSeen=garbage\n");
        assertEquals(Optional.empty(), new LocalStore(dir).recover(ZONE));
        assertTrue(Files.exists(dir.resolve("active.properties.bad")));
    }

    @Test
    void syncedSessionsLeaveTheQueueAndClearingSendsThemAgain() throws IOException {
        LocalStore store = new LocalStore(dir);
        Session a = new Session("a", "Read", Mode.STOPWATCH, clock.instant(), clock.instant(), ofMinutes(1));
        Session b = new Session("b", "Read", Mode.STOPWATCH, clock.instant(), clock.instant(), ofMinutes(1));
        store.append(a);
        store.append(b);
        store.markSynced("a");
        assertEquals(List.of(b), new LocalStore(dir).unsynced());
        store.clearSynced();
        assertEquals(List.of(a, b), store.unsynced());
    }

    @Test
    void sheetIdIsRememberedAndCanBeForgotten() throws IOException {
        LocalStore store = new LocalStore(dir);
        assertEquals(Optional.empty(), store.sheetId());
        store.saveSheetId("abc123");
        assertEquals(Optional.of("abc123"), new LocalStore(dir).sheetId());
        store.clearSheetId();
        assertEquals(Optional.empty(), store.sheetId());
    }

    @Test
    void folderIsReadableOnlyByItsOwner() throws IOException {
        Path folder = dir.resolve("tt");
        new LocalStore(folder);
        if (folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)));
        }
    }
}
