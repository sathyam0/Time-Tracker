package tracker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class TaskNamesTest {

    @Test
    void namesMatchIgnoringCaseAndExtraSpacesAndKeepFirstSpelling() {
        TaskNames names = new TaskNames();
        assertEquals("Mario Kart 8 Deluxe", names.canonical("Mario Kart 8 Deluxe"));
        assertEquals("Mario Kart 8 Deluxe", names.canonical(" mario kart 8 deluxe"));
        assertEquals("Mario Kart 8 Deluxe", names.canonical("MARIO  KART   8 DELUXE  "));
    }

    @Test
    void tabsAndLineBreaksBecomeSingleSpaces() {
        assertEquals("Mario Kart 8", TaskNames.clean("\tMario\tKart\r\n8\n"));
        assertEquals("Read book", TaskNames.clean("Read  book")); // non-breaking spaces
        assertEquals("", TaskNames.clean(" \t\n"));
        assertEquals("", TaskNames.clean(null));
    }

    @Test
    void suggestsKnownNamesByPrefix() {
        TaskNames names = new TaskNames();
        names.canonical("Mario Kart 8 Deluxe");
        names.canonical("Mario Party");
        names.canonical("Reading");
        assertEquals(List.of("Mario Kart 8 Deluxe", "Mario Party"), names.suggest("mar", 5));
        assertEquals(List.of("Mario Kart 8 Deluxe"), names.suggest("mar", 1));
        assertEquals(List.of(), names.suggest("  ", 5));
        assertEquals(List.of(), names.suggest("reading", 5)); // exact match: nothing left to suggest
    }
}
