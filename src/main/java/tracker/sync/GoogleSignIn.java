package tracker.sync;

import com.google.api.client.auth.oauth2.AuthorizationCodeFlow;
import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.auth.oauth2.StoredCredential;
import com.google.api.client.auth.oauth2.TokenResponse;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.UrlEncodedContent;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.DataStore;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Google sign-in for a desktop app: OAuth with PKCE, the browser returning to 127.0.0.1 on a
 * random free port. Keeps the token in a local folder and refreshes it. Knows nothing about
 * sheets or the UI. Never prints or logs the token or the client file.
 */
public final class GoogleSignIn {

    static final String SCOPE = "https://www.googleapis.com/auth/drive.file";
    static final String BUNDLED_CLIENT = "/tracker/oauth-client.json";
    private static final String USER = "user";
    private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";

    private final HttpTransport transport = new NetHttpTransport();
    private final JsonFactory json = GsonFactory.getDefaultInstance();
    private final GoogleClientSecrets client;
    private final FileDataStoreFactory tokens;
    private volatile CompletableFuture<String> pendingCode;

    private GoogleSignIn(GoogleClientSecrets client, Path tokenDir) throws IOException {
        this.client = client;
        this.tokens = new FileDataStoreFactory(tokenDir.toFile()); // creates the folder readable only by the owner
    }

    /**
     * Loads the OAuth client from inside the app first, then from {@code homeClientFile}.
     * Empty if neither exists or it can't be read: the app then runs without Google.
     */
    public static Optional<GoogleSignIn> load(Path tokenDir, Path homeClientFile) {
        Optional<InputStream> source = findClient(BUNDLED_CLIENT, homeClientFile);
        if (source.isEmpty()) return Optional.empty();
        try (InputStream in = source.get()) {
            GoogleClientSecrets secrets = GoogleClientSecrets.load(GsonFactory.getDefaultInstance(),
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            if (secrets.getDetails() == null || secrets.getDetails().getClientId() == null) {
                System.err.println("The OAuth client file isn't a desktop-app client; Google sign-in is off.");
                return Optional.empty();
            }
            return Optional.of(new GoogleSignIn(secrets, tokenDir));
        } catch (IOException | RuntimeException e) {
            // Deliberately no e.getMessage(): parser errors can quote the file's contents.
            System.err.println("The OAuth client file couldn't be read; Google sign-in is off.");
            return Optional.empty();
        }
    }

    static Optional<InputStream> findClient(String bundledResource, Path homeClientFile) {
        InputStream bundled = GoogleSignIn.class.getResourceAsStream(bundledResource);
        if (bundled != null) return Optional.of(bundled);
        try {
            return Files.isReadable(homeClientFile) ? Optional.of(Files.newInputStream(homeClientFile)) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** The saved sign-in from last time, if there is one. */
    public Optional<Credential> saved() throws IOException {
        Credential c = flow().loadCredential(USER);
        return c != null && c.getRefreshToken() != null ? Optional.of(c) : Optional.empty();
    }

    /**
     * Interactive sign-in. Blocks (call it off the UI thread) until the browser comes back, the
     * user cancels, or 5 minutes pass. {@code showLink} gets the URL to open or copy.
     */
    public Credential signIn(Consumer<String> showLink) throws IOException {
        // A new flow per sign-in, so each attempt gets its own PKCE verifier.
        AuthorizationCodeFlow flow = flow();
        String state = randomToken();
        CompletableFuture<String> code = new CompletableFuture<>();
        pendingCode = code;
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> handleRedirect(exchange, state, code));
        server.start();
        try {
            String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            GenericUrl url = flow.newAuthorizationUrl().setRedirectUri(redirect).setState(state);
            url.set("prompt", "select_account consent"); // pick the account; always return a refresh token
            showLink.accept(url.build());

            String authCode = code.get(5, TimeUnit.MINUTES);
            TokenResponse token = flow.newTokenRequest(authCode).setRedirectUri(redirect).execute();
            if (token.getScope() == null || !List.of(token.getScope().split(" ")).contains(SCOPE)) {
                throw new SessionLog.AccessLost("Time Tracker needs permission to create its sheet. "
                        + "Tick that box when you sign in.", null);
            }
            return flow.createAndStoreCredential(token, USER);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Sign-in interrupted");
        } catch (TimeoutException e) {
            throw new CancellationException("Sign-in timed out");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CancellationException c) throw c;
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } finally {
            pendingCode = null;
            server.stop(0);
        }
    }

    /** Stops a sign-in that is waiting for the browser. Safe to call any time. */
    public void cancel() {
        CompletableFuture<String> code = pendingCode;
        if (code != null) code.completeExceptionally(new CancellationException("Sign-in cancelled"));
    }

    /** Revokes the token at Google (best effort, e.g. offline) and deletes it locally. */
    public void signOut() {
        try {
            DataStore<StoredCredential> store = StoredCredential.getDefaultDataStore(tokens);
            StoredCredential saved = store.get(USER);
            if (saved != null && saved.getRefreshToken() != null) {
                try {
                    transport.createRequestFactory()
                            .buildPostRequest(new GenericUrl(REVOKE_URL),
                                    new UrlEncodedContent(Map.of("token", saved.getRefreshToken())))
                            .execute();
                } catch (IOException offline) {
                    System.err.println("Couldn't revoke at Google; the local sign-in is deleted anyway.");
                }
            }
            store.delete(USER);
        } catch (IOException e) {
            System.err.println("Couldn't delete the saved sign-in: " + e.getClass().getSimpleName());
        }
    }

    private AuthorizationCodeFlow flow() throws IOException {
        return new GoogleAuthorizationCodeFlow.Builder(transport, json, client, List.of(SCOPE))
                .setDataStoreFactory(tokens)
                .setAccessType("offline")
                .enablePKCE()
                .build();
    }

    static void handleRedirect(HttpExchange exchange, String state, CompletableFuture<String> code) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null || !query.contains("state=" + state)) {
            // Not Google's reply to this sign-in (a favicon request, a stray or forged request): refuse it, keep waiting.
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
            return;
        }
        String page;
        int status;
        try {
            code.complete(codeFrom(exchange.getRequestURI().getRawQuery(), state));
            page = "You're signed in. You can close this tab and go back to Time Tracker.";
            status = 200;
        } catch (IOException | RuntimeException e) { // RuntimeException: cancelled, or a malformed query
            code.completeExceptionally(e);
            page = "Sign-in didn't work: " + e.getMessage() + " You can close this tab and try again from Time Tracker.";
            status = 400;
        }
        // Plain text, never HTML: the message can echo Google's error text, which must not be able to run as a page.
        byte[] body = page.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** The authorization code from the redirect, if its {@code state} is the one we sent. */
    static String codeFrom(String rawQuery, String expectedState) throws IOException {
        Map<String, String> q = new HashMap<>();
        if (rawQuery != null) {
            for (String pair : rawQuery.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) q.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        if (!expectedState.equals(q.get("state"))) throw new IOException("The sign-in response didn't match this request.");
        if ("access_denied".equals(q.get("error"))) throw new CancellationException("You cancelled the sign-in.");
        if (q.containsKey("error")) throw new IOException("Google said: " + q.get("error") + ".");
        String code = q.get("code");
        if (code == null || code.isEmpty()) throw new IOException("Google didn't send a sign-in code.");
        return code;
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
