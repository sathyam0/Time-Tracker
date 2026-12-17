package tracker.sync;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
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

    @Test
    void redirectPageIsPlainTextSoAnErrorCanNeverRunAsScript() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        CompletableFuture<String> code = new CompletableFuture<>();
        server.createContext("/", ex -> GoogleSignIn.handleRedirect(ex, "s3cret", code));
        server.start();
        try {
            var reply = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                                    + "/?state=s3cret&error=%3Cscript%3Ealert(1)%3C%2Fscript%3E")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(400, reply.statusCode());
            assertTrue(reply.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
            assertEquals("nosniff", reply.headers().firstValue("X-Content-Type-Options").orElse(""));
            assertTrue(code.isCompletedExceptionally());
        } finally {
            server.stop(0);
        }
    }
}
