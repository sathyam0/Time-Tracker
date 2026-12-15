package tracker.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Task names: cleaning, case-insensitive matching (first spelling wins), and suggestions. */
public final class TaskNames {

    private final Map<String, String> firstSpelling = new LinkedHashMap<>();

    /** Tabs, line breaks and runs of spaces (including non-breaking ones) become one space. */
    public static String clean(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    public static String key(String name) {
        return clean(name).toLowerCase(Locale.ROOT);
    }

    /** Returns the first spelling ever used for this name, remembering it if it's new. */
    public String canonical(String raw) {
        String cleaned = clean(raw);
        if (cleaned.isEmpty()) return cleaned;
        return firstSpelling.computeIfAbsent(key(cleaned), k -> cleaned);
    }

    /** Known names that start with what has been typed so far, in the order they were first used. */
    public List<String> suggest(String typed, int limit) {
        String prefix = key(typed);
        if (prefix.isEmpty()) return List.of();
        return firstSpelling.entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix) && !e.getKey().equals(prefix))
                .map(Map.Entry::getValue)
                .limit(limit)
                .toList();
    }
}
