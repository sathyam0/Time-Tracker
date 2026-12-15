package tracker.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/**
 * A short two-note chime, synthesised in code: no audio file to ship, no media module.
 * Plays on its own thread and stays silent if the machine has no sound device (WSL, servers).
 */
final class Chime {

    private static final float RATE = 44_100f;
    private static final byte[] SOUND = synthesise();

    private Chime() {}

    static void play() {
        Thread t = new Thread(() -> {
            AudioFormat format = new AudioFormat(RATE, 16, 1, true, false);
            try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format);
                line.start();
                line.write(SOUND, 0, SOUND.length);
                line.drain();
            } catch (Exception | LinkageError noSound) {
                // No audio device: the animation still shows the timer finished.
            }
        }, "chime");
        t.setDaemon(true);
        t.start();
    }

    /** E6 then A6, each a soft sine with a quick attack and a bell-like exponential decay. */
    private static byte[] synthesise() {
        double[][] notes = {{1318.5, 0.0}, {1760.0, 0.14}}; // frequency, start in seconds
        int total = (int) (RATE * 0.9);
        double[] mix = new double[total];
        for (double[] n : notes) {
            int start = (int) (n[1] * RATE);
            for (int i = start; i < total; i++) {
                double t = (i - start) / RATE;
                double envelope = Math.min(1, t / 0.005) * Math.exp(-t * 6);
                mix[i] += 0.22 * envelope * Math.sin(2 * Math.PI * n[0] * t);
            }
        }
        byte[] pcm = new byte[total * 2];
        for (int i = 0; i < total; i++) {
            short s = (short) (Math.max(-1, Math.min(1, mix[i])) * Short.MAX_VALUE);
            pcm[2 * i] = (byte) s;
            pcm[2 * i + 1] = (byte) (s >> 8);
        }
        return pcm;
    }
}
