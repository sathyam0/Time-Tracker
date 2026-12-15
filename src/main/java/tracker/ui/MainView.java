package tracker.ui;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import tracker.core.RunningSession;
import tracker.core.Session;
import tracker.core.Session.Mode;
import tracker.core.TaskNames;
import tracker.storage.LocalStore;
import tracker.sync.Syncer;

/**
 * The one window. Seven things on screen: mode switch, task, time, primary button, Stop,
 * today's total, sync status. Keys: Enter start/pause/resume, Esc stop, Ctrl/Cmd+1/2 mode.
 */
final class MainView {

    /** What the window can ask of Google. App supplies these, so the UI never touches Google itself. */
    record GoogleActions(boolean available, Runnable connect, Runnable disconnect,
                         Runnable createSheet, Runnable syncSoon) {}

    private static final KeyCombination STOPWATCH_KEY = new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.SHORTCUT_DOWN);
    private static final KeyCombination TIMER_KEY = new KeyCodeCombination(KeyCode.DIGIT2, KeyCombination.SHORTCUT_DOWN);

    private static final Duration HEARTBEAT = Duration.ofSeconds(30);

    private final Clock clock;
    private final TaskNames names;
    private final LocalStore store;
    private final List<Session> sessions; // what's in the store, kept in memory for today's total
    private final GoogleActions google;
    private final boolean reduceMotion;

    private final VBox root = new VBox();
    private final ToggleButton stopwatchTab = new ToggleButton("Stopwatch");
    private final ToggleButton timerTab = new ToggleButton("Timer");
    private final TaskField task;
    /** A light system font: SF on macOS, Segoe UI on Windows, Ubuntu Sans on Ubuntu, else JavaFX's default. */
    static final String FAMILY = Font.getFamilies().contains("Ubuntu Sans") ? "Ubuntu Sans" : "System";
    private final ClockDigits time = new ClockDigits(Font.font(FAMILY, FontWeight.EXTRA_LIGHT, 76));
    private final TextField duration = new TextField();
    private String timerDigits = "2500"; // typed like a phone timer: digits fill hh mm ss from the right
    private final Button primary = new Button("Start");
    private final Button stop = new Button("Stop");
    private final Label today = new Label();
    private final Button sync = new Button();
    private final ContextMenu syncMenu = new ContextMenu();
    private final StackPane timeSlot = new StackPane();
    private FinishAnimation finish;
    private boolean celebrating; // the timer's finish is showing "00:00" and its caption

    private RunningSession running;
    private Instant lastCheckpoint = Instant.MIN;
    private boolean askingAboutSleep;
    private Syncer.State syncState = new Syncer.State(Syncer.Status.NOT_CONNECTED, 0);
    private Alert signInDialog;

    MainView(Clock clock, TaskNames names, LocalStore store, List<Session> saved, GoogleActions google, boolean reduceMotion) {
        this.clock = clock;
        this.names = names;
        this.store = store;
        this.sessions = new ArrayList<>(saved);
        this.google = google;
        this.reduceMotion = reduceMotion;
        this.task = new TaskField(names);
        build();
        wire();
        refresh();
    }

    Parent root() {
        return root;
    }

    private void build() {
        ToggleGroup modes = new ToggleGroup();
        stopwatchTab.setToggleGroup(modes);
        timerTab.setToggleGroup(modes);
        stopwatchTab.setSelected(true);
        // A segmented control always has one side selected.
        modes.selectedToggleProperty().addListener((obs, old, now) -> {
            if (now == null) old.setSelected(true);
            if (finish != null) finish.stop();
            refresh();
        });
        stopwatchTab.setMaxWidth(Double.MAX_VALUE);
        timerTab.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(stopwatchTab, Priority.ALWAYS);
        HBox.setHgrow(timerTab, Priority.ALWAYS);
        HBox modeSwitch = new HBox(stopwatchTab, timerTab);
        modeSwitch.getStyleClass().add("mode-switch");

        time.setFocusTraversable(false);
        duration.getStyleClass().add("duration");
        // Inline so the stylesheet's font settings can't override it.
        duration.setStyle("-fx-font-family: '" + FAMILY + "'; -fx-font-weight: 200; -fx-font-size: 44px;");
        duration.setAlignment(Pos.CENTER);
        duration.setAccessibleText("Timer duration. Type digits: 5 is 5 seconds, 500 is 5 minutes, 10000 is 1 hour");
        duration.setText(showDigits(timerDigits));
        timeSlot.getChildren().addAll(time, duration);
        VBox.setVgrow(timeSlot, Priority.ALWAYS);
        finish = new FinishAnimation(timeSlot, time, duration, reduceMotion);

        primary.getStyleClass().add("primary");
        primary.setDefaultButton(true);
        stop.getStyleClass().add("secondary");
        stop.setCancelButton(true);
        primary.setMaxWidth(Double.MAX_VALUE);
        stop.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(primary, Priority.ALWAYS);
        HBox.setHgrow(stop, Priority.ALWAYS);
        HBox buttons = new HBox(12, primary, stop);

        today.getStyleClass().add("muted");
        sync.getStyleClass().add("sync");
        MenuItem syncNow = new MenuItem("Sync now");
        syncNow.setOnAction(e -> google.syncSoon().run());
        MenuItem disconnect = new MenuItem("Disconnect Google");
        disconnect.setOnAction(e -> google.disconnect().run());
        syncMenu.getItems().addAll(syncNow, disconnect);
        showSync(syncState);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(today, spacer, sync);

        root.getStyleClass().add("main");
        root.setStyle("-fx-font-family: '" + FAMILY + "';");
        root.setSpacing(16);
        root.getChildren().addAll(modeSwitch, task, timeSlot, buttons, footer);
    }

    private void wire() {
        primary.setOnAction(e -> onPrimary());
        sync.setOnAction(e -> onSyncButton());
        stop.setOnAction(e -> onStop());
        task.textProperty().addListener((obs, old, now) -> refresh());
        // Digits only, filling from the right; Backspace removes the last one. Paste and cut are undone.
        duration.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            String c = e.getCharacter();
            if (c.length() == 1 && Character.isDigit(c.charAt(0))) setTimerDigits(pushDigit(timerDigits, c.charAt(0)));
            e.consume();
        });
        duration.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.BACK_SPACE) {
                setTimerDigits(timerDigits.isEmpty() ? "" : timerDigits.substring(0, timerDigits.length() - 1));
                e.consume();
            }
        });
        duration.textProperty().addListener((obs, old, now) -> {
            if (!now.equals(showDigits(timerDigits))) duration.setText(showDigits(timerDigits));
        });
        // Any key or click ends the finish celebration at once, so it never blocks editing the next timer.
        root.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> finish.stop());
        root.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            finish.stop();
            if (running != null) return;
            if (STOPWATCH_KEY.match(e)) { stopwatchTab.setSelected(true); e.consume(); }
            if (TIMER_KEY.match(e)) { timerTab.setSelected(true); e.consume(); }
        });
        Timeline ticker = new Timeline(new KeyFrame(javafx.util.Duration.millis(100), e -> onTick()));
        ticker.setCycleCount(Animation.INDEFINITE);
        ticker.play();
    }

    private Mode mode() {
        return timerTab.isSelected() ? Mode.TIMER : Mode.STOPWATCH;
    }

    private void onPrimary() {
        if (running == null) {
            start();
        } else if (running.isPaused()) {
            running.resume();
            checkpoint();
        } else {
            running.pause();
            checkpoint();
        }
        refresh();
    }

    private void start() {
        finish.stop(); // starting again mid-celebration skips straight to the end of it
        String name = TaskNames.clean(task.getText());
        if (name.isEmpty()) {
            task.requestFocus();
            return;
        }
        Duration target = null;
        if (mode() == Mode.TIMER) {
            target = timerDuration(timerDigits);
            if (target.isZero()) {
                toggleClass(duration, "error", true);
                duration.requestFocus();
                return;
            }
            setTimerDigits(digitsOf(target)); // "90" seconds becomes 00h 01m 30s
        }
        String canonical = names.canonical(name);
        task.setText(canonical);
        running = RunningSession.start(canonical, mode(), target, clock);
        checkpoint();
        primary.requestFocus();
    }

    private void onStop() {
        if (running == null) return;
        if (running.mode() == Mode.TIMER && !running.isFinished()) {
            stopTimerEarly();
        } else {
            record(running.stop());
        }
        refresh();
    }

    /** Pauses while asking, so the time spent reading the dialog doesn't count. */
    private void stopTimerEarly() {
        boolean wasPaused = running.isPaused();
        running.pause();
        ButtonType log = new ButtonType("Log " + formatShort(running.active()), ButtonData.OK_DONE);
        ButtonType discard = new ButtonType("Discard", ButtonData.OTHER);
        ButtonType keepGoing = new ButtonType("Keep going", ButtonData.CANCEL_CLOSE);
        Alert ask = dialog("Stop the timer early?",
                "You've done " + formatShort(running.active()) + " of " + formatShort(running.target()) + ".",
                log, discard, keepGoing);
        ButtonType choice = ask.showAndWait().orElse(keepGoing);
        if (choice == log) {
            record(running.stop());
        } else if (choice == discard) {
            running = null;
            clearCheckpoint();
        } else if (!wasPaused) {
            running.resume();
            checkpoint();
        }
    }

    /** Save first, then clear the checkpoint: a crash in between is caught by the session id on recovery. */
    private void record(Session session) {
        running = null;
        try {
            store.append(session);
            sessions.add(session);
        } catch (IOException e) {
            // Keep the checkpoint so the session can still be recovered on the next launch.
            showError("Couldn't save the session", e);
            return;
        }
        clearCheckpoint();
        google.syncSoon().run();
    }

    /** The sync spot: a Connect button until connected, then the status, with a small menu. */
    void showSync(Syncer.State state) {
        Syncer.Status previous = syncState.status();
        syncState = state;
        String dot = null;
        String text;
        switch (state.status()) {
            case NOT_CONNECTED -> text = google.available() ? "Connect Google" : "Saved on this computer";
            case CONNECTING -> text = "Connecting…";
            case SYNCED -> { text = "Synced"; dot = "ok"; }
            case PENDING -> { text = state.waiting() + " waiting to sync"; dot = "pending"; }
            case FAILED -> { text = "Sync failed, retrying"; dot = "failed"; }
            case RECONNECT -> text = "Reconnect Google";
            case SHEET_MISSING -> text = "Sheet not found";
            default -> throw new IllegalStateException();
        }
        sync.setText(text);
        Syncer.Status st = state.status();
        toggleClass(sync, "action", (st == Syncer.Status.NOT_CONNECTED && google.available())
                || st == Syncer.Status.RECONNECT || st == Syncer.Status.SHEET_MISSING);
        if (dot == null) {
            sync.setGraphic(null);
        } else {
            Circle c = new Circle(4);
            c.getStyleClass().addAll("dot", dot);
            sync.setGraphic(c);
        }
        sync.setDisable(state.status() == Syncer.Status.CONNECTING
                || (state.status() == Syncer.Status.NOT_CONNECTED && !google.available()));
        if (state.status() != Syncer.Status.CONNECTING && signInDialog != null) {
            signInDialog.close();
            signInDialog = null;
        }
        if (state.status() == Syncer.Status.SHEET_MISSING && previous != Syncer.Status.SHEET_MISSING && root.getScene() != null) {
            Platform.runLater(this::askAboutMissingSheet);
        }
    }

    private void onSyncButton() {
        switch (syncState.status()) {
            case NOT_CONNECTED, RECONNECT -> google.connect().run();
            case SHEET_MISSING -> askAboutMissingSheet();
            default -> syncMenu.show(sync, javafx.geometry.Side.TOP, 0, -4);
        }
    }

    /** Shown while the browser sign-in is open; also offers the link, for when no browser opens (WSL). */
    void showSignInLink(String url, Runnable cancel) {
        TextField link = new TextField(url);
        link.setEditable(false);
        Button copy = new Button("Copy link");
        copy.getStyleClass().add("secondary");
        copy.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(url);
            Clipboard.getSystemClipboard().setContent(content);
            copy.setText("Copied");
        });
        HBox.setHgrow(link, Priority.ALWAYS);
        VBox body = new VBox(12, new Label("Finish signing in to Google in your browser.\nIf no browser opened, copy this link into one:"),
                new HBox(8, link, copy));
        signInDialog = dialog("Connect Google", "", ButtonType.CANCEL);
        signInDialog.getDialogPane().setContent(body);
        signInDialog.setOnHidden(e -> cancel.run()); // harmless once sign-in has finished
        signInDialog.show();
    }

    private void askAboutMissingSheet() {
        if (syncState.status() != Syncer.Status.SHEET_MISSING) return;
        ButtonType other = new ButtonType("Try another account", ButtonData.OTHER);
        ButtonType create = new ButtonType("Create a new sheet", ButtonData.OK_DONE);
        ButtonType later = new ButtonType("Not now", ButtonData.CANCEL_CLOSE);
        Alert ask = dialog("Your Time Tracker sheet wasn't found",
                "It may have been deleted, or you may have signed in with a different Google account.\n\n"
                        + "A new sheet gets every session saved on this computer.", other, create, later);
        ButtonType choice = ask.showAndWait().orElse(later);
        if (choice == create) google.createSheet().run();
        if (choice == other) google.connect().run(); // connect always lets you pick the account
    }

    private void onTick() {
        if (running != null && !askingAboutSleep) {
            Duration slept = running.tick();
            if (!slept.isZero()) {
                askingAboutSleep = true;
                Platform.runLater(() -> askAboutSleep(slept)); // dialogs can't open inside an animation pulse
            } else if (running.mode() == Mode.TIMER && running.isFinished()) {
                Session done = running.stop();
                record(done); // saved before anything plays, so closing the window now loses nothing
                Chime.play();
                celebrating = true;
                finish.play(done.task() + " · " + formatShort(done.active()) + " logged", () -> {
                    celebrating = false;
                    refresh();
                });
            } else if (Duration.between(lastCheckpoint, clock.instant()).compareTo(HEARTBEAT) >= 0) {
                checkpoint();
            }
        }
        refresh();
    }

    private void askAboutSleep(Duration slept) {
        ButtonType count = new ButtonType("Count it", ButtonData.YES);
        ButtonType skip = new ButtonType("Don't count it", ButtonData.NO);
        Alert ask = dialog("Your computer was asleep", "It looks like your computer slept for "
                + formatShort(slept) + " during \"" + running.task() + "\". Count that time?", count, skip);
        if (ask.showAndWait().orElse(skip) == skip && running != null) {
            running.dropSleep(slept);
        }
        askingAboutSleep = false;
        if (running != null) checkpoint();
        refresh();
    }

    /** Called once at launch: if the app died mid-session last time, offer to log what was done. */
    void offerRecovery() {
        Optional<Session> lost;
        try {
            lost = store.recover(clock.getZone());
        } catch (IOException e) {
            showError("Couldn't read the unfinished session", e);
            return;
        }
        if (lost.isEmpty()) return;
        Session s = lost.get();
        ButtonType log = new ButtonType("Log " + formatShort(s.active()), ButtonData.OK_DONE);
        ButtonType discard = new ButtonType("Discard", ButtonData.CANCEL_CLOSE);
        Alert ask = dialog("Recover session", "Time Tracker closed while \"" + s.task()
                + "\" was running. Log the " + formatShort(s.active()) + " recorded before it closed?", log, discard);
        if (ask.showAndWait().orElse(discard) == log) {
            names.canonical(s.task());
            record(s);
        } else {
            clearCheckpoint();
        }
        refresh();
    }

    private void checkpoint() {
        lastCheckpoint = clock.instant();
        try {
            store.checkpoint(running, lastCheckpoint);
        } catch (IOException e) {
            System.err.println("Checkpoint failed: " + e.getMessage()); // the session itself still runs fine
        }
    }

    private void clearCheckpoint() {
        try {
            store.clearCheckpoint();
        } catch (IOException e) {
            System.err.println("Couldn't clear checkpoint: " + e.getMessage()); // recovery dedupes by id
        }
    }

    private Alert dialog(String title, String text, ButtonType... buttons) {
        Alert a = new Alert(Alert.AlertType.NONE, text, buttons);
        a.setResizable(true);
        a.setTitle(title);
        a.setHeaderText(title);
        a.initOwner(root.getScene().getWindow());
        a.getDialogPane().getStylesheets().addAll(root.getScene().getStylesheets());
        a.getDialogPane().setStyle("-fx-font-family: '" + FAMILY + "';");
        return a;
    }

    private void showError(String title, IOException e) {
        dialog(title, e.getMessage(), ButtonType.OK).show();
    }

    private void refresh() {
        boolean idle = running == null;
        boolean timerIdle = idle && mode() == Mode.TIMER;
        stopwatchTab.setDisable(!idle);
        timerTab.setDisable(!idle);
        task.setEditable(idle);
        duration.setVisible(timerIdle && !celebrating);
        time.setVisible(!timerIdle || celebrating);

        if (idle) {
            time.setText(format(Duration.ZERO));
        } else if (running.mode() == Mode.TIMER) {
            time.setText(format(ceilToSecond(running.remaining())));
        } else {
            time.setText(format(running.active()));
        }
        toggleClass(time, "paused", !idle && running.isPaused());

        primary.setText(idle ? "Start" : running.isPaused() ? "Resume" : "Pause");
        primary.setDisable(idle && TaskNames.clean(task.getText()).isEmpty());
        stop.setDisable(idle);

        String name = TaskNames.clean(task.getText());
        today.setVisible(!name.isEmpty());
        today.setText("Today " + formatShort(todayTotal(sessions, running, name, clock)));
    }

    /** Saved time plus the running session, for this task, on today's date (sessions count on their start date). */
    static Duration todayTotal(List<Session> sessions, RunningSession running, String name, Clock clock) {
        String key = TaskNames.key(name);
        LocalDate date = LocalDate.now(clock);
        Duration total = sessions.stream()
                .filter(s -> s.date(clock.getZone()).equals(date) && TaskNames.key(s.task()).equals(key))
                .map(Session::active)
                .reduce(Duration.ZERO, Duration::plus);
        if (running != null && TaskNames.key(running.task()).equals(key) && running.start().atZone(clock.getZone()).toLocalDate().equals(date)) {
            total = total.plus(running.active());
        }
        return total;
    }

    private static void toggleClass(javafx.scene.Node node, String cls, boolean on) {
        if (on && !node.getStyleClass().contains(cls)) node.getStyleClass().add(cls);
        if (!on) node.getStyleClass().remove(cls);
    }

    private static Duration ceilToSecond(Duration d) {
        return Duration.ofSeconds((d.toMillis() + 999) / 1000);
    }

    /** "25:00" under an hour, "1:05:00" from an hour up. */
    static String format(Duration d) {
        long s = d.toSeconds();
        return s >= 3600
                ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format("%02d:%02d", s / 60, s % 60);
    }

    /** "45s", "12m", "1h 05m". */
    static String formatShort(Duration d) {
        long s = d.toSeconds();
        if (s < 60) return s + "s";
        long m = s / 60;
        return m < 60 ? m + "m" : String.format("%dh %02dm", m / 60, m % 60);
    }

    private void setTimerDigits(String digits) {
        timerDigits = digits;
        toggleClass(duration, "error", false);
        duration.setText(showDigits(digits));
        duration.positionCaret(duration.getLength());
    }

    /** Adds a typed digit on the right; leading zeros are dropped and at most 6 digits (hh mm ss) are kept. */
    static String pushDigit(String digits, char d) {
        String next = (digits + d).replaceFirst("^0+", "");
        return next.length() > 6 ? digits : next;
    }

    /** "5" is 5 s, "500" is 5 min, "13000" is 1 h 30 min. Each pair may overflow: "90" is 90 s. */
    static Duration timerDuration(String digits) {
        String p = ("000000" + digits).substring(digits.length());
        return Duration.ofHours(Long.parseLong(p.substring(0, 2)))
                .plusMinutes(Long.parseLong(p.substring(2, 4)))
                .plusSeconds(Long.parseLong(p.substring(4, 6)));
    }

    /** The digits a duration would be typed as, after tidying overflow (90 s becomes "130"). */
    static String digitsOf(Duration d) {
        long s = Math.min(d.toSeconds(), 99 * 3600 + 59 * 60 + 59);
        return String.valueOf(s / 3600 * 10000 + s / 60 % 60 * 100 + s % 60).replaceFirst("^0+", "");
    }

    static String showDigits(String digits) {
        String p = ("000000" + digits).substring(digits.length());
        return p.substring(0, 2) + "h " + p.substring(2, 4) + "m " + p.substring(4, 6) + "s";
    }
}
