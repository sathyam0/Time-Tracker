package tracker.sync;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import tracker.core.Session;

/** In-memory destination that can go offline, lose access, or lose a reply after storing. */
final class FakeSessionLog implements SessionLog {
    final List<Session> rows = new ArrayList<>();
    IOException failWith;     // thrown before anything is stored
    boolean loseNextReply;    // store the row, then fail as if the reply never arrived

    @Override
    public void log(Session s) throws IOException {
        if (failWith != null) throw failWith;
        if (rows.stream().anyMatch(r -> r.id().equals(s.id()))) return;
        rows.add(s);
        if (loseNextReply) {
            loseNextReply = false;
            throw new SocketTimeoutException("reply lost");
        }
    }
}
