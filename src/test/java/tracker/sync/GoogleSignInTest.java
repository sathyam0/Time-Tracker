package tracker.sync;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoogleSignInTest {

    @TempDir Path dir;

    @Test
    void redirectWithTheRightStateGivesTheCode() throws IOException {
        assertEquals("4/abc def", GoogleSignIn.codeFrom("state=s1&code=4%2Fabc+def&scope=x", "s1"));
    }

    @Test
    void redirectWithTheWrongStateIsRejected() {
        assertThrows(IOException.class, () -> GoogleSignIn.codeFrom("state=forged&code=abc", "s1"));
        assertThrows(IOException.class, () -> GoogleSignIn.codeFrom("code=abc", "s1"));
        assertThrows(IOException.class, () -> GoogleSignIn.codeFrom(null, "s1"));
    }

    @Test
    void deniedConsentCountsAsCancelAndMissingCodeIsAnError() {
        assertThrows(CancellationException.class, () -> GoogleSignIn.codeFrom("state=s1&error=access_denied", "s1"));
        assertThrows(IOException.class, () -> GoogleSignIn.codeFrom("state=s1", "s1"));
    }

    @Test
    void clientInsideTheAppWinsOverTheHomeFolderOne() throws IOException {
        Path home = dir.resolve("oauth-client.json");
        Files.writeString(home, "home");
        try (InputStream in = GoogleSignIn.findClient("/tracker/test-oauth-client.json", home).orElseThrow()) {
            assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("test-client"));
        }
    }

    @Test
    void homeFolderClientIsUsedWhenNoneIsBundled() throws IOException {
        Path home = dir.resolve("oauth-client.json");
        Files.writeString(home, "home");
        try (InputStream in = GoogleSignIn.findClient("/tracker/not-bundled.json", home).orElseThrow()) {
            assertEquals("home", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void noClientMeansNoGoogleButNoCrash() {
        assertEquals(Optional.empty(), GoogleSignIn.findClient("/tracker/not-bundled.json", dir.resolve("missing.json")));
    }

    @Test
    void unreadableClientFileTurnsGoogleOffQuietly() throws IOException {
        // Only meaningful when no client is bundled in src/main/resources (the normal dev setup).
        if (GoogleSignIn.class.getResource(GoogleSignIn.BUNDLED_CLIENT) != null) return;
        Path home = dir.resolve("oauth-client.json");
        Files.writeString(home, "{ this is not json");
        assertEquals(Optional.empty(), GoogleSignIn.load(dir.resolve("tokens"), home));
    }
}
