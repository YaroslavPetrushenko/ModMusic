package com.modmusic.audio;

/** Тестовый сигнал (мелодичный «бип-бип») в войс-чат — проверка пути без Spotify. */
public final class TestTone {
    private TestTone() {
    }

    public static void play(int durationMs) {
        Thread t = new Thread(() -> {
            short[] frame = new short[AudioBus.FRAME_SIZE];
            int total = durationMs / 20;
            long phase = 0;
            long start = System.nanoTime();
            for (int f = 0; f < total; f++) {
                // чередуем 440 и 660 Гц каждые полсекунды
                double freq = (f / 25) % 2 == 0 ? 440 : 660;
                for (int i = 0; i < frame.length; i++, phase++) {
                    frame[i] = (short) (Math.sin(2 * Math.PI * freq * phase / AudioBus.SAMPLE_RATE) * 12000);
                }
                AudioBus.write(frame, frame.length);
                long wait = start + (f + 1) * 20_000_000L - System.nanoTime();
                if (wait > 0) {
                    try {
                        Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "ModMusic-TestTone");
        t.setDaemon(true);
        t.start();
    }
}
