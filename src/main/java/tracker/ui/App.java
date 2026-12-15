package tracker.ui;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.services.sheets.v4.Sheets;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import tracker.core.Session;
import tracker.core.TaskNames;
import tracker.storage.LocalStore;
import tracker.sync.GoogleSheetsLog;
import tracker.sync.GoogleSignIn;
import tracker.sync.SessionLog;
import tracker.sync.Syncer;

/**
 * Entry point and wiring: the one class that knows about both the window and Google.
 * It hands the window plain callbacks, so the UI itself never calls Google.
 */
public final class App extends Application {

    private final Clock clock = Clock.systemDefaultZone();
    private final NetHttpTransport transport = new NetHttpTransport();
    private LocalStore store;
    private GoogleSignIn google; // null when the app has no OAuth client: it then runs fully offline
    private Syncer syncer;
    private MainView view;
    private volatile boolean recreating; // a lost sheet is recreated once, never in a loop

    @Override
    public void start(Stage stage) throws Exception {
        Path dir = LocalStore.defaultDir();
        store = new LocalStore(dir);
        google = GoogleSignIn.load(dir.resolve("tokens"), dir.resolve("oauth-client.json")).orElse(null);
        List<Session> saved = store.sessions();
        TaskNames names = new TaskNames();
        saved.forEach(s -> names.canonical(s.task())); // oldest first, so the first spelling wins

        syncer = new Syncer(store, this::onSyncState);
        view = new MainView(clock, names, store, saved, new MainView.GoogleActions(
                google != null, this::connect, this::disconnect, syncer::syncSoon),
                reduceMotion(dir.resolve("config.properties")));

        Scene scene = new Scene(view.root(), 380, 460);
        scene.getStylesheets().add(App.class.getResource("app.css").toExternalForm());
        stage.setTitle("Time Tracker");
        stage.setMinWidth(340);
        stage.setMinHeight(420);
        stage.setScene(scene);
        stage.show();
        view.offerRecovery();

        syncer.start();
        if (google != null && signedInBefore()) {
            syncer.connect(this::openSheet); // quietly: the saved sign-in means no browser
        }
    }

    private boolean signedInBefore() {
        try {
            return google.saved().isPresent();
        } catch (IOException e) {
            System.err.println("Couldn't read the saved sign-in: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** {@code reduceMotion=true} in config.properties swaps the finish animation for a fade. */
    static boolean reduceMotion(Path config) {
        if (!Files.exists(config)) return false;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(config)) {
            p.load(r);
        } catch (IOException e) {
            System.err.println("Couldn't read config.properties: " + e.getMessage());
        }
        return Boolean.parseBoolean(p.getProperty("reduceMotion", "false").strip());
    }

    @Override
    public void stop() {
        if (google != null) google.cancel(); // frees the sign-in port if the window closes mid sign-in
        if (syncer != null) syncer.shutdown();
    }

    /** Runs on the sync thread. A deleted (or binned) sheet is replaced straight away, without asking. */
    private void onSyncState(Syncer.State state) {
        if (state.status() == Syncer.Status.SHEET_MISSING && !recreating) {
            recreating = true;
            createSheet();
        } else if (state.status() == Syncer.Status.SYNCED) {
            recreating = false;
        }
        Platform.runLater(() -> view.showSync(state));
    }

    /** Connect and Reconnect: drop any old sign-in, then sign in fresh with the account picker. */
    private void connect() {
        recreating = false;
        syncer.disconnect(google::signOut);
        syncer.connect(this::openSheet);
    }

    private void disconnect() {
        syncer.disconnect(google::signOut);
    }

    /** Forgetting the sheet id makes the next open create a new sheet. */
    private void createSheet() {
        try {
            store.clearSheetId();
        } catch (IOException e) {
            System.err.println("Couldn't forget the old sheet: " + e.getMessage());
            return;
        }
        syncer.connect(this::openSheet);
    }

    /**
     * Runs on the sync thread, and again on retries, so it must be safe to repeat: it uses the
     * saved sign-in when there is one, and only creates a sheet when no sheet id is saved.
     */
    private SessionLog openSheet() throws IOException {
        Optional<Credential> saved = google.saved();
        Credential credential = saved.isPresent() ? saved.get() : google.signIn(this::showSignInLink);
        Sheets api = GoogleSheetsLog.api(transport, credential);
        Optional<String> id = store.sheetId();
        if (id.isPresent()) return GoogleSheetsLog.open(api, id.get(), clock.getZone());
        GoogleSheetsLog log = GoogleSheetsLog.create(api, clock.getZone());
        store.saveSheetId(log.id());
        store.clearSynced(); // a new sheet gets every session saved on this computer
        return log;
    }

    private void showSignInLink(String url) {
        Platform.runLater(() -> {
            getHostServices().showDocument(url);
            view.showSignInLink(url, google::cancel);
        });
    }

    public static void main(String[] args) {
        // IPv4 sockets: Java's default IPv6 listener isn't forwarded from Windows into WSL, which breaks sign-in there.
        System.setProperty("java.net.preferIPv4Stack", "true");
        launch(args);
    }
}
