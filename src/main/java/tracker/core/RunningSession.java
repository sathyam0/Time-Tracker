package tracker.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A session in progress. Active time is worked out from Clock timestamps, never by counting
 * ticks, so a slow or missed tick can't make it drift.
 */
public final class RunningSession {

    /** Two ticks further apart than this mean the machine was asleep (or frozen). */
    public static final Duration SLEEP_GAP = Duration.ofSeconds(60);

    private final String id;
    private final String task;
    private final Session.Mode mode;
    private final Duration target; // null for a stopwatch
    private final Clock clock;
    private final Instant start;
    private Duration banked;   // active time from intervals that have ended
    private Instant resumedAt; // start of the current interval; null while paused
    private Instant lastTick;

    private RunningSession(String id, String task, Session.Mode mode, Duration target, Clock clock,
                           Instant start, Duration banked, Instant resumedAt) {
        if (mode == Session.Mode.TIMER && (target == null || target.isNegative() || target.isZero())) {
            throw new IllegalArgumentException("A timer needs a positive duration");
        }
        this.id = id;
        this.task = task;
        this.mode = mode;
        this.target = mode == Session.Mode.TIMER ? target : null;
        this.clock = clock;
        this.start = start;
        this.banked = banked;
        this.resumedAt = resumedAt;
        this.lastTick = clock.instant();
    }

    /** Starts a new session. The id is made now, so a crash and a retry both see the same id. */
    public static RunningSession start(String task, Session.Mode mode, Duration target, Clock clock) {
        Instant now = clock.instant();
        return new RunningSession(UUID.randomUUID().toString(), task, mode, target, clock, now, Duration.ZERO, now);
    }

    /** Rebuilds a session from a saved checkpoint. {@code resumedAt} is null if it was paused. */
    public static RunningSession restore(String id, String task, Session.Mode mode, Duration target, Clock clock,
                                         Instant start, Duration banked, Instant resumedAt) {
        return new RunningSession(id, task, mode, target, clock, start, banked, resumedAt);
    }

    public Duration active() {
        Duration raw = resumedAt == null ? banked : banked.plus(Duration.between(resumedAt, clock.instant()));
        return target != null && raw.compareTo(target) > 0 ? target : raw;
    }

    /** Time left on a timer; zero for a stopwatch. */
    public Duration remaining() {
        return target == null ? Duration.ZERO : target.minus(active());
    }

    public boolean isFinished() {
        return target != null && remaining().isZero();
    }

    public boolean isPaused() {
        return resumedAt == null;
    }

    public void pause() {
        if (resumedAt == null) return;
        banked = banked.plus(Duration.between(resumedAt, clock.instant()));
        resumedAt = null;
    }

    public void resume() {
        if (resumedAt != null) return;
        resumedAt = clock.instant();
        lastTick = resumedAt;
    }

    /**
     * Call on every UI tick. Returns how long the machine seems to have been asleep since the last
     * tick, or zero. The caller asks the user, then calls {@link #dropSleep} if it shouldn't count.
     */
    public Duration tick() {
        Instant now = clock.instant();
        Duration gap = Duration.between(lastTick, now);
        lastTick = now;
        return resumedAt != null && gap.compareTo(SLEEP_GAP) > 0 ? gap : Duration.ZERO;
    }

    /** Don't count a sleep gap: it is treated as if the session had been paused. */
    public void dropSleep(Duration gap) {
        banked = banked.minus(gap);
    }

    /**
     * Ends the session. A timer that ran out ends at the moment it hit zero, not when a tick
     * (or the user, after a sleep) noticed it.
     */
    public Session stop() {
        Instant end = clock.instant();
        if (isFinished() && resumedAt != null) {
            end = resumedAt.plus(target.minus(banked));
        }
        pause();
        return new Session(id, task, mode, start, end, active());
    }

    public String id() { return id; }
    public String task() { return task; }
    public Session.Mode mode() { return mode; }
    public Duration target() { return target; }
    public Instant start() { return start; }
    public Duration banked() { return banked; }
    public Instant resumedAt() { return resumedAt; }
}
