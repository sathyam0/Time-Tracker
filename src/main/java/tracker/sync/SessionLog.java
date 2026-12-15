package tracker.sync;

import java.io.IOException;
import tracker.core.Session;

/**
 * Somewhere finished sessions are sent: Google Sheets today, maybe Notion tomorrow.
 * The timer and the UI never know which.
 */
public interface SessionLog {

    /** Adds the session, unless one with the same id is already there, so a retry never logs it twice. */
    void log(Session session) throws IOException;

    /** Sign-in expired, was revoked, or lacks permission: the user has to reconnect. */
    final class AccessLost extends IOException {
        public AccessLost(String message, Throwable cause) { super(message, cause); }
    }

    /** The place sessions go no longer exists, or this account can't see it. */
    final class DestinationGone extends IOException {
        public DestinationGone(String message, Throwable cause) { super(message, cause); }
    }
}
