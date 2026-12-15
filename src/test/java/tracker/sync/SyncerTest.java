package tracker.sync;

import static java.time.Duration.ofMinutes;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tracker.core.Session;
import tracker.core.Session.Mode;
import tracker.storage.LocalStore;
import tracker.sync.Syncer.State;
import tracker.sync.Syncer.Status;

/** Runs the sync steps on the test thread (connectNow/syncNow), so nothing waits. */
class SyncerTest {

    @TempDir Path dir;
    LocalStore store;
    final List<State> states = new ArrayList<>();
    Syncer syncer;
    final FakeSessionLog sheet = new FakeSessionLog();

    @BeforeEach
    void setUp() throws IOException {
        store = new LocalStore(dir);
        syncer = new Syncer(store, states::add);
    }

    Session save(String id) throws IOException {
        Instant t = Instant.parse("2026-12-15T10:00:00Z");
        Session s = new Session(id, "Read", Mode.STOPWATCH, t, t.plus(ofMinutes(5)), ofMinutes(5));
        store.append(s);
        return s;
    }

    State last() {
        return states.get(states.size() - 1);
    }

    @Test
    void sessionsQueueWhileNotConnectedAndSyncAfterConnect() throws IOException {
        save("a");
        save("b");
        syncer.syncNow();
        assertEquals(new State(Status.NOT_CONNECTED, 2), last());

        syncer.connectNow(() -> sheet);
        assertEquals(2, sheet.rows.size());
        assertEquals(new State(Status.SYNCED, 0), last());
    }

    @Test
    void offlineSessionsArePendingAndSentOnRetry() throws IOException {
        syncer.connectNow(() -> sheet);
        save("a");
        sheet.failWith = new ConnectException("offline");
        syncer.syncNow();
        assertEquals(new State(Status.PENDING, 1), last());

        sheet.failWith = null;
        syncer.syncNow();
        assertEquals(new State(Status.SYNCED, 0), last());
        assertEquals(1, sheet.rows.size());
    }

    @Test
    void retryAfterLostReplyDoesNotLogTwice() throws IOException {
        syncer.connectNow(() -> sheet);
        save("a");
        sheet.loseNextReply = true;
        syncer.syncNow();
        assertEquals(Status.PENDING, last().status());
        assertEquals(1, store.unsynced().size(), "not marked synced: we never heard back");

        syncer.syncNow();
        assertEquals(1, sheet.rows.size());
        assertEquals(new State(Status.SYNCED, 0), last());
    }

    @Test
    void lostAccessAsksToReconnectAndKeepsEverything() throws IOException {
        syncer.connectNow(() -> sheet);
        save("a");
        sheet.failWith = new SessionLog.AccessLost("revoked", null);
        syncer.syncNow();
        assertEquals(new State(Status.RECONNECT, 1), last());

        sheet.failWith = null;
        syncer.syncNow(); // no silent retry: the user has to reconnect
        assertEquals(new State(Status.RECONNECT, 1), last());
        assertTrue(sheet.rows.isEmpty());

        syncer.connectNow(() -> sheet);
        assertEquals(new State(Status.SYNCED, 0), last());
    }

    @Test
    void missingSheetWaitsForTheUserThenNewSheetGetsEverySessionOnce() throws IOException {
        syncer.connectNow(() -> sheet);
        save("a");
        save("b");
        syncer.syncNow();
        sheet.failWith = new SessionLog.DestinationGone("deleted", null);
        save("c");
        syncer.syncNow();
        assertEquals(new State(Status.SHEET_MISSING, 1), last());

        FakeSessionLog newSheet = new FakeSessionLog();
        syncer.connectNow(() -> {
            store.clearSynced(); // what App does when it creates a new sheet
            return newSheet;
        });
        syncer.syncNow();
        assertEquals(List.of("a", "b", "c"), newSheet.rows.stream().map(Session::id).toList());
        assertEquals(new State(Status.SYNCED, 0), last());
    }

    @Test
    void offlineWhenConnectingKeepsTryingToOpen() throws IOException {
        save("a");
        int[] calls = {0};
        syncer.connectNow(() -> {
            if (calls[0]++ == 0) throw new ConnectException("offline at launch");
            return sheet;
        });
        assertEquals(new State(Status.PENDING, 1), last());
        syncer.syncNow();
        assertEquals(new State(Status.SYNCED, 0), last());
        assertEquals(1, sheet.rows.size());
    }

    @Test
    void cancelledSignInGoesBackToNotConnectedWithoutRetrying() throws IOException {
        save("a");
        int[] calls = {0};
        syncer.connectNow(() -> {
            calls[0]++;
            throw new CancellationException("cancelled");
        });
        syncer.syncNow();
        assertEquals(new State(Status.NOT_CONNECTED, 1), last());
        assertEquals(1, calls[0]);
    }
}
