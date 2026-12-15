package tracker.ui;

import static java.time.Duration.ofMinutes;
import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tracker.core.MutableClock;
import tracker.core.RunningSession;
import tracker.core.Session;
import tracker.core.Session.Mode;

/** The text helpers only; they need no JavaFX toolkit. */
class MainViewTest {

    @Test
    void parsesMinutesMinutesSecondsAndHours() {
        assertEquals(Optional.of(ofMinutes(25)), MainView.parseDuration("25"));
        assertEquals(Optional.of(ofMinutes(25)), MainView.parseDuration(" 25:00 "));
        assertEquals(Optional.of(ofSeconds(90)), MainView.parseDuration("1:30"));
        assertEquals(Optional.of(ofMinutes(90)), MainView.parseDuration("1:30:00"));
    }

    @Test
    void rejectsZeroAndGarbage() {
        for (String bad : new String[] {"", "0", "00:00", "abc", "-5", "1:2:3:4", "1.5", "25:"}) {
            assertEquals(Optional.empty(), MainView.parseDuration(bad), bad);
        }
    }

    @Test
    void formatsClockAndShortForms() {
        assertEquals("00:00", MainView.format(Duration.ZERO));
        assertEquals("25:00", MainView.format(ofMinutes(25)));
        assertEquals("1:05:09", MainView.format(ofSeconds(3909)));
        assertEquals("45s", MainView.formatShort(ofSeconds(45)));
        assertEquals("12m", MainView.formatShort(ofMinutes(12)));
        assertEquals("1h 05m", MainView.formatShort(ofMinutes(65)));
    }

    @Test
    void todayTotalAddsSavedAndRunningTimeForSameTaskOnly() {
        ZoneId zone = ZoneId.of("Europe/London");
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T12:00:00Z"), zone);
        Instant today = Instant.parse("2026-12-15T09:00:00Z");
        Instant lateYesterday = Instant.parse("2026-12-14T23:50:00Z"); // crossed midnight: counts for yesterday
        List<Session> saved = List.of(
                new Session("1", "Mario Kart 8 Deluxe", Mode.STOPWATCH, today, today, ofMinutes(20)),
                new Session("2", "Reading", Mode.STOPWATCH, today, today, ofMinutes(99)),
                new Session("3", "Mario Kart 8 Deluxe", Mode.STOPWATCH, lateYesterday, today, ofMinutes(30)));
        RunningSession running = RunningSession.start("Mario Kart 8 Deluxe", Mode.TIMER, ofMinutes(25), clock);
        clock.advance(ofMinutes(5));

        assertEquals(ofMinutes(25), MainView.todayTotal(saved, running, " mario kart 8 deluxe", clock));
        assertEquals(ofMinutes(99), MainView.todayTotal(saved, running, "reading", clock));
        assertEquals(Duration.ZERO, MainView.todayTotal(saved, null, "Chess", clock));
    }
}
