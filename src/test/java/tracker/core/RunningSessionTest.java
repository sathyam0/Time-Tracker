package tracker.core;

import static java.time.Duration.ofMinutes;
import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import tracker.core.Session.Mode;

class RunningSessionTest {

    static final ZoneId ZONE = ZoneId.of("Europe/London");
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-15T10:00:00Z"), ZONE);

    @Test
    void stopwatchCountsUpFromTimestamps() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(7));
        assertEquals(ofMinutes(7), s.active());
    }

    @Test
    void pausedTimeDoesNotCount() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(10));
        s.pause();
        clock.advance(ofMinutes(30));
        assertEquals(ofMinutes(10), s.active());
        s.resume();
        clock.advance(ofMinutes(5));
        Session done = s.stop();
        assertEquals(ofMinutes(15), done.active());
        assertEquals(Instant.parse("2026-12-15T10:45:00Z"), done.end());
    }

    @Test
    void pauseAndResumeTwiceAreHarmless() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(1));
        s.pause();
        s.pause();
        s.resume();
        s.resume();
        clock.advance(ofMinutes(1));
        assertEquals(ofMinutes(2), s.active());
    }

    @Test
    void timerCountsDownAndFinishes() {
        RunningSession s = RunningSession.start("Run", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(20));
        assertEquals(ofMinutes(5), s.remaining());
        assertFalse(s.isFinished());
        clock.advance(ofMinutes(5).plusSeconds(1)); // the tick that notices is a bit late
        assertTrue(s.isFinished());
        Session done = s.stop();
        assertEquals(ofMinutes(25), done.active());
        assertEquals(Instant.parse("2026-12-15T10:25:00Z"), done.end()); // the zero moment, not the late tick
    }

    @Test
    void stoppingTimerEarlyLogsTimeActuallySpent() {
        RunningSession s = RunningSession.start("Run", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(12));
        Session done = s.stop();
        assertEquals(ofMinutes(12), done.active());
        assertEquals(Mode.TIMER, done.mode());
    }

    @Test
    void sessionCrossingMidnightBelongsToStartDate() {
        MutableClock late = new MutableClock(Instant.parse("2026-12-15T23:50:00Z"), ZONE);
        RunningSession s = RunningSession.start("Mario Kart 8 Deluxe", Mode.STOPWATCH, null, late);
        late.advance(ofMinutes(30));
        Session done = s.stop();
        assertEquals(LocalDate.of(2026, 12, 15), done.date(ZONE));
        assertEquals(LocalDate.of(2026, 12, 16), done.end().atZone(ZONE).toLocalDate());
        assertEquals(ofMinutes(30), done.active());
    }

    @Test
    void normalTicksAreNotSleep() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofSeconds(1));
        assertEquals(Duration.ZERO, s.tick());
    }

    @Test
    void sleepGapIsReportedAndCanBeDropped() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        clock.advance(ofMinutes(10));
        s.tick();
        clock.advance(ofMinutes(40)); // laptop asleep
        Duration gap = s.tick();
        assertEquals(ofMinutes(40), gap);
        s.dropSleep(gap);
        clock.advance(ofMinutes(5));
        assertEquals(ofMinutes(15), s.stop().active());
    }

    @Test
    void sleepWhilePausedIsNotReported() {
        RunningSession s = RunningSession.start("Read", Mode.STOPWATCH, null, clock);
        s.pause();
        clock.advance(ofMinutes(40));
        assertEquals(Duration.ZERO, s.tick());
    }

    @Test
    void timerThatEndedDuringCountedSleepLogsPlannedDurationEndingAtZero() {
        RunningSession s = RunningSession.start("Run", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(10));
        s.tick();
        clock.advance(ofMinutes(60)); // asleep past the zero moment; user says "count it"
        assertEquals(ofMinutes(60), s.tick());
        assertTrue(s.isFinished());
        Session done = s.stop();
        assertEquals(ofMinutes(25), done.active());
        assertEquals(Instant.parse("2026-12-15T10:25:00Z"), done.end());
    }

    @Test
    void timerWithDroppedSleepKeepsCountingAfterWake() {
        RunningSession s = RunningSession.start("Run", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(10));
        s.tick();
        clock.advance(ofMinutes(60));
        s.dropSleep(s.tick());
        assertEquals(ofMinutes(15), s.remaining());
        clock.advance(ofMinutes(15));
        Session done = s.stop();
        assertEquals(ofMinutes(25), done.active());
        assertEquals(Instant.parse("2026-12-15T11:25:00Z"), done.end());
    }

    @Test
    void timerNeedsAPositiveDuration() {
        assertThrows(IllegalArgumentException.class,
                () -> RunningSession.start("Run", Mode.TIMER, Duration.ZERO, clock));
    }
}
