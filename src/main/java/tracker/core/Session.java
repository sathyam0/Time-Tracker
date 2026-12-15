package tracker.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** One finished session. Immutable, so it can be saved, queued and retried safely. */
public record Session(String id, String task, Mode mode, Instant start, Instant end, Duration active) {

    public enum Mode { STOPWATCH, TIMER }

    /** A session that crosses midnight belongs to the day it started. */
    public LocalDate date(ZoneId zone) {
        return start.atZone(zone).toLocalDate();
    }
}
