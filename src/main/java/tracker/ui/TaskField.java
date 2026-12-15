package tracker.ui;

import java.util.List;
import java.util.Locale;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import tracker.core.TaskNames;

/**
 * Task name field with inline completion: typing "mar" fills in "io Kart 8 Deluxe" as selected
 * text. Keep typing to overwrite it, Backspace to drop it, Up/Down to cycle through other matches.
 * Inline, rather than a popup list, so it adds nothing to the screen and works by keyboard alone.
 */
final class TaskField extends TextField {

    private final TaskNames names;
    private List<String> matches = List.of();
    private int matchIndex;
    private int typedLength;

    TaskField(TaskNames names) {
        this.names = names;
        setPromptText("What are you working on?");
        setAccessibleText("Task name");
        addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (matches.size() < 2) return;
            if (e.getCode() == KeyCode.DOWN) { show(matchIndex + 1); e.consume(); }
            if (e.getCode() == KeyCode.UP) { show(matchIndex - 1); e.consume(); }
        });
    }

    @Override
    public void replaceText(int start, int end, String text) {
        super.replaceText(start, end, text);
        matches = List.of();
        boolean typingAtEnd = !text.isEmpty() && getCaretPosition() == getLength();
        if (!typingAtEnd) return;
        String typed = getText();
        String lower = typed.toLowerCase(Locale.ROOT);
        // Only names whose spelling literally continues what was typed can be completed inline.
        matches = names.suggest(typed, 10).stream()
                .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(lower))
                .toList();
        typedLength = typed.length();
        if (!matches.isEmpty()) show(0);
    }

    private void show(int index) {
        matchIndex = Math.floorMod(index, matches.size());
        String typed = getText().substring(0, typedLength);
        String full = typed + matches.get(matchIndex).substring(typedLength);
        super.replaceText(0, getLength(), full);
        selectRange(full.length(), typedLength); // caret stays after what was typed
    }
}
