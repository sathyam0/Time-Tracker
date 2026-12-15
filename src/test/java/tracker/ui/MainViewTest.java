package tracker.ui;

import static java.time.Duration.ofMinutes;
import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
}
