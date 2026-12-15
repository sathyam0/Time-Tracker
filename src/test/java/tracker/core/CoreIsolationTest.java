package tracker.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Timing logic must stay free of UI, storage, sync and Google code. */
class CoreIsolationTest {

    static final List<String> FORBIDDEN = List.of("javafx", "tracker.storage", "tracker.sync", "tracker.ui", "com.google");

    @Test
    void coreImportsOnlyTheStandardLibrary() throws IOException {
        Path core = Path.of("src/main/java/tracker/core");
        try (Stream<Path> files = Files.list(core)) {
            List<Path> sources = files.filter(p -> p.toString().endsWith(".java")).toList();
            assertFalse(sources.isEmpty(), "no core sources found at " + core.toAbsolutePath());
            for (Path p : sources) {
                for (String line : Files.readAllLines(p)) {
                    if (!line.startsWith("import")) continue;
                    for (String bad : FORBIDDEN) {
                        assertFalse(line.contains(bad), p.getFileName() + " imports " + bad + ": " + line);
                    }
                }
            }
        }
    }
}
