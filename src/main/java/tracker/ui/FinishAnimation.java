package tracker.ui;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

/**
 * The timer finishing, the app's one big moment: the digits pop, two rings ripple out behind
 * them like a bell, and a caption rises in, holds, and leaves. Only scale, opacity and
 * translateY move. With reduce motion on it is just the caption fading in and out.
 */
final class FinishAnimation {

    // Strong curves from the emil skills: ease-out for things arriving, ease-in-out for on-screen settling.
    private static final Interpolator EASE_OUT = Interpolator.SPLINE(0.23, 1, 0.32, 1);
    private static final Interpolator EASE_IN_OUT = Interpolator.SPLINE(0.77, 0, 0.175, 1);

    private final Node digits;
    private final Node next; // what replaces the digits afterwards (the duration for the next timer)
    private final Circle inner = ring();
    private final Circle outer = ring();
    private final Label caption = new Label();
    private final boolean reduceMotion;
    private Timeline running;
    private Timeline handOver;
    private Runnable onDone;

    /** Adds its rings (behind) and caption (below the digits) to the slot that holds the digits. */
    FinishAnimation(StackPane slot, Node digits, Node next, boolean reduceMotion) {
        this.digits = digits;
        this.next = next;
        this.reduceMotion = reduceMotion;
        caption.getStyleClass().add("finish-caption");
        caption.setMouseTransparent(true);
        StackPane.setAlignment(caption, Pos.BOTTOM_CENTER);
        for (Circle ring : new Circle[] {outer, inner}) {
            // Unmanaged, so the rings never change the layout; centred on the digits by hand.
            ring.setManaged(false);
            ring.layoutXProperty().bind(slot.widthProperty().divide(2));
            ring.layoutYProperty().bind(slot.heightProperty().divide(2));
            slot.getChildren().add(0, ring);
        }
        slot.getChildren().add(caption);
        reset();
    }

    boolean isPlaying() {
        return running != null;
    }

    /** Plays once. The session must already be saved: closing the window mid-animation loses nothing. */
    void play(String text, Runnable onDone) {
        stop();
        this.onDone = onDone;
        caption.setText(text);
        running = reduceMotion ? fadeOnly() : full();
        running.setOnFinished(e -> {
            end();
            fadeInNext();
        });
        running.play();
    }

    /** Jumps straight to the end state, e.g. on a key press. Nothing ever waits for the animation. */
    void stop() {
        if (handOver != null) {
            handOver.stop();
            handOver = null;
            next.setOpacity(1);
        }
        if (running != null) {
            running.stop();
            end();
        }
    }

    private void end() {
        running = null;
        reset();
        Runnable done = onDone;
        onDone = null;
        if (done != null) done.run();
    }

    /** The digits left with the caption; fade the next timer's duration in, so nothing swaps abruptly. */
    private void fadeInNext() {
        next.setOpacity(0);
        handOver = new Timeline(new KeyFrame(Duration.millis(200), new KeyValue(next.opacityProperty(), 1, EASE_OUT)));
        handOver.setOnFinished(e -> handOver = null);
        handOver.play();
    }

    private Timeline full() {
        return new Timeline(
                new KeyFrame(Duration.ZERO,
                        kv(digits.scaleXProperty(), 1), kv(digits.scaleYProperty(), 1),
                        kv(inner.scaleXProperty(), 0.9), kv(inner.scaleYProperty(), 0.9), kv(inner.opacityProperty(), 0.45),
                        kv(outer.scaleXProperty(), 0.9), kv(outer.scaleYProperty(), 0.9), kv(outer.opacityProperty(), 0),
                        kv(caption.opacityProperty(), 0), kv(caption.translateYProperty(), 8)),
                // Digits: a quick pop, then settle back.
                new KeyFrame(Duration.millis(160),
                        new KeyValue(digits.scaleXProperty(), 1.08, EASE_OUT), new KeyValue(digits.scaleYProperty(), 1.08, EASE_OUT)),
                new KeyFrame(Duration.millis(560),
                        new KeyValue(digits.scaleXProperty(), 1, EASE_IN_OUT), new KeyValue(digits.scaleYProperty(), 1, EASE_IN_OUT)),
                // Second ring starts 140 ms after the first, so it reads as one ring of a bell, not two.
                new KeyFrame(Duration.millis(140),
                        kv(outer.scaleXProperty(), 0.9), kv(outer.scaleYProperty(), 0.9),
                        new KeyValue(outer.opacityProperty(), 0.3, Interpolator.DISCRETE)),
                new KeyFrame(Duration.millis(200),
                        kv(caption.opacityProperty(), 0), kv(caption.translateYProperty(), 8)),
                new KeyFrame(Duration.millis(500),
                        new KeyValue(caption.opacityProperty(), 1, EASE_OUT), new KeyValue(caption.translateYProperty(), 0, EASE_OUT)),
                new KeyFrame(Duration.millis(900),
                        new KeyValue(inner.scaleXProperty(), 1.5, EASE_OUT), new KeyValue(inner.scaleYProperty(), 1.5, EASE_OUT),
                        new KeyValue(inner.opacityProperty(), 0, EASE_OUT)),
                new KeyFrame(Duration.millis(1040),
                        new KeyValue(outer.scaleXProperty(), 1.5, EASE_OUT), new KeyValue(outer.scaleYProperty(), 1.5, EASE_OUT),
                        new KeyValue(outer.opacityProperty(), 0, EASE_OUT)),
                captionHold(), captionExit());
    }

    private Timeline fadeOnly() {
        return new Timeline(
                new KeyFrame(Duration.ZERO, kv(caption.opacityProperty(), 0), kv(caption.translateYProperty(), 0)),
                new KeyFrame(Duration.millis(200), new KeyValue(caption.opacityProperty(), 1, EASE_OUT)),
                captionHold(), captionExit());
    }

    private KeyFrame captionHold() {
        return new KeyFrame(Duration.millis(2900), kv(caption.opacityProperty(), 1), kv(digits.opacityProperty(), 1));
    }

    /** Leaving is faster than arriving. The digits leave with the caption. */
    private KeyFrame captionExit() {
        return new KeyFrame(Duration.millis(3100), new KeyValue(caption.opacityProperty(), 0, EASE_OUT),
                new KeyValue(digits.opacityProperty(), 0, EASE_OUT));
    }

    private void reset() {
        digits.setOpacity(1);
        digits.setScaleX(1);
        digits.setScaleY(1);
        for (Circle c : new Circle[] {inner, outer}) {
            c.setOpacity(0);
            c.setScaleX(0.9);
            c.setScaleY(0.9);
        }
        caption.setOpacity(0);
        caption.setTranslateY(0);
    }

    private static KeyValue kv(javafx.beans.value.WritableValue<Number> target, double value) {
        return new KeyValue(target, value);
    }

    private static Circle ring() {
        Circle c = new Circle(72); // at full spread (1.5x) it still stays inside the time area
        c.getStyleClass().add("finish-ring");
        c.setMouseTransparent(true);
        return c;
    }
}
