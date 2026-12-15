package tracker.ui;

import java.time.Clock;
import java.util.List;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;
import tracker.core.Session;
import tracker.core.TaskNames;
import tracker.storage.LocalStore;

/** Entry point: builds the pieces and hands them to the window. */
public final class App extends Application {

    private MainView view;

    @Override
    public void start(Stage stage) throws Exception {
        LocalStore store = new LocalStore(LocalStore.defaultDir());
        List<Session> saved = store.sessions();
        TaskNames names = new TaskNames();
        saved.forEach(s -> names.canonical(s.task())); // oldest first, so the first spelling wins
        view = new MainView(Clock.systemDefaultZone(), names, store, saved);
        Scene scene = new Scene(view.root(), 380, 460);
        scene.getStylesheets().add(App.class.getResource("app.css").toExternalForm());
        stage.setTitle("Time Tracker");
        stage.setMinWidth(340);
        stage.setMinHeight(420);
        stage.setScene(scene);
        stage.show();
        view.offerRecovery();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
