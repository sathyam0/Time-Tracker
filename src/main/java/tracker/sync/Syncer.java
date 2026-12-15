package tracker.sync;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import tracker.core.Session;
import tracker.storage.LocalStore;

/**
 * Sends saved sessions to the current {@link SessionLog} on one background thread, so the
 * window never waits on the network. Sessions stay queued in {@link LocalStore} until sent.
 */
public final class Syncer {

    public enum Status { NOT_CONNECTED, CONNECTING, SYNCED, PENDING, FAILED, RECONNECT, SHEET_MISSING }

    /** What the UI shows: the status and how many sessions are still waiting to be sent. */
    public record State(Status status, int waiting) {}

    private final LocalStore store;
    private final Consumer<State> onState;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "syncer");
        t.setDaemon(true);
        return t;
    });

    private volatile Callable<SessionLog> opener;         // how to (re)open the destination; null when disconnected
    private volatile SessionLog log;                      // null until opened
    private volatile Status idle = Status.NOT_CONNECTED;  // what to show while there is no log

    /** {@code onState} is called on the background thread; the UI must hop to its own thread. */
    public Syncer(LocalStore store, Consumer<State> onState) {
        this.store = store;
        this.onState = onState;
    }

    public void start() {
        worker.scheduleWithFixedDelay(this::syncNow, 0, 60, TimeUnit.SECONDS);
    }

    public void syncSoon() {
        worker.execute(this::syncNow);
    }

    /** Opens a destination in the background (this may include a browser sign-in), then syncs. */
    public void connect(Callable<SessionLog> opener) {
        worker.execute(() -> connectNow(opener));
    }

    public void disconnect(Runnable signOut) {
        worker.execute(() -> {
            opener = null;
            log = null;
            idle = Status.NOT_CONNECTED;
            signOut.run();
            syncNow();
        });
    }

    public void shutdown() {
        worker.shutdownNow();
    }

    void connectNow(Callable<SessionLog> newOpener) {
        opener = newOpener;
        log = null;
        report(Status.CONNECTING);
        open();
        send();
    }

    private void open() {
        try {
            log = opener.call();
        } catch (CancellationException cancelled) {
            opener = null;
            idle = Status.NOT_CONNECTED;
        } catch (Exception e) {
            idle = statusFor(e);
            System.err.println("Connect failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    void syncNow() {
        if (log == null && opener != null && (idle == Status.PENDING || idle == Status.FAILED)) {
            open(); // couldn't reach the destination when connecting (offline at launch): try again
        }
        send();
    }

    private void send() {
        SessionLog current = log;
        if (current == null) {
            report(idle);
            return;
        }
        try {
            for (Session s : store.unsynced()) {
                current.log(s);
                store.markSynced(s.id());
            }
            report(Status.SYNCED);
        } catch (IOException e) {
            Status status = statusFor(e);
            if (status == Status.RECONNECT || status == Status.SHEET_MISSING) {
                log = null;
                idle = status;
            }
            System.err.println("Sync failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            report(status);
        }
    }

    private static Status statusFor(Exception e) {
        if (e instanceof SessionLog.AccessLost) return Status.RECONNECT;
        if (e instanceof SessionLog.DestinationGone) return Status.SHEET_MISSING;
        // Offline is normal for a laptop: the sessions are simply pending until the next retry.
        boolean offline = e instanceof UnknownHostException || e instanceof ConnectException
                || e instanceof NoRouteToHostException || e instanceof SocketTimeoutException;
        return offline ? Status.PENDING : Status.FAILED;
    }

    private void report(Status status) {
        int waiting;
        try {
            List<Session> unsynced = store.unsynced();
            waiting = unsynced.size();
        } catch (IOException e) {
            waiting = 0;
        }
        if (status == Status.SYNCED && waiting > 0) status = Status.PENDING; // a session saved mid-sync
        onState.accept(new State(status, waiting));
    }
}
