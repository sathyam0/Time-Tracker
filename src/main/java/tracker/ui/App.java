package tracker.ui;

import java.time.Clock;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;
import tracker.core.TaskNames;

/** Entry point: builds the pieces and hands them to the window. */
public final class App extends Application {

    private MainView view;

    @Override
    public void start(Stage stage) {
        view = new MainView(Clock.systemDefaultZone(), new TaskNames());
        Scene scene = new Scene(view.root(), 380, 460);
        scene.getStylesheets().add(App.class.getResource("app.css").toExternalForm());
        stage.setTitle("Time Tracker");
        stage.setMinWidth(340);
        stage.setMinHeight(420);
        stage.setScene(scene);
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
