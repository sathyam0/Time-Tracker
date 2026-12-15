package tracker.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

/**
 * The big ticking clock. Each digit sits in a cell as wide as the widest digit, so a thin,
 * proportional system font ticks without anything shifting sideways (JavaFX can't switch on
 * a font's tabular numerals, and no thin monospaced font exists on every platform).
 */
final class ClockDigits extends HBox {

    private final Font font;
    private final double digitWidth;

    ClockDigits(Font font) {
        this.font = font;
        this.digitWidth = widestDigit(font);
        setAlignment(Pos.CENTER);
        getStyleClass().add("clock");
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
    }

    void setText(String text) {
        if (getChildren().size() != text.length()) {
            getChildren().clear();
            for (int i = 0; i < text.length(); i++) getChildren().add(cell());
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Label cell = (Label) getChildren().get(i);
            cell.setText(String.valueOf(c));
            double w = Character.isDigit(c) ? digitWidth : Label.USE_COMPUTED_SIZE;
            cell.setMinWidth(w);
            cell.setPrefWidth(w);
        }
        setAccessibleText(text);
    }

    private Label cell() {
        Label l = new Label();
        l.setFont(font);
        l.setAlignment(Pos.CENTER);
        l.getStyleClass().add("clock-digit");
        return l;
    }

    private static double widestDigit(Font font) {
        double max = 0;
        for (char c = '0'; c <= '9'; c++) {
            Text t = new Text(String.valueOf(c));
            t.setFont(font);
            max = Math.max(max, t.getLayoutBounds().getWidth());
        }
        return Math.ceil(max);
    }
}
