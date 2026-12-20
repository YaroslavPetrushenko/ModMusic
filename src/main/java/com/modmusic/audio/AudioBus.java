package com.modmusic.audio;

/**
 * Кольцевой буфер PCM 48 кГц / 16 бит / моно для отправки музыки в голосовой чат.
 * Источники (плеер, захват) пишут сюда, интеграция с войс-чатом читает кадрами по 20 мс (960 сэмплов).
 * Не зависит от API войс-чата, поэтому работает и без него.
 */
public final class AudioBus {
    public static final int SAMPLE_RATE = 48000;
    public static final int FRAME_SIZE = 960; // 20 ms
    private static final int CAPACITY = SAMPLE_RATE * 2; // 2 секунды
    private static final int MAX_LATENCY = SAMPLE_RATE / 2; // держим не больше 0.5с задержки

    private static final short[] ring = new short[CAPACITY];
    private static int readPos = 0;
    private static int size = 0;
    private static volatile long lastWrite = 0;

    private AudioBus() {
    }

    public static synchronized void write(short[] mono48k, int len) {
        for (int i = 0; i < len; i++) {
            int writePos = (readPos + size) % CAPACITY;
            ring[writePos] = mono48k[i];
            if (size < CAPACITY) {
                size++;
            } else {
                readPos = (readPos + 1) % CAPACITY;
            }
        }
        // не даём накапливаться задержке: выбрасываем самое старое
        while (size > MAX_LATENCY) {
            readPos = (readPos + 1) % CAPACITY;
            size--;
        }
        lastWrite = System.currentTimeMillis();
    }

    /**
     * Возвращает кадр 20 мс или null, если музыки сейчас нет.
     */
    public static synchronized short[] readFrame(float volume) {
        if (size < FRAME_SIZE) {
            if (System.currentTimeMillis() - lastWrite > 300) {
                size = 0;
            }
            return null;
        }
        short[] out = new short[FRAME_SIZE];
        for (int i = 0; i < FRAME_SIZE; i++) {
            int v = Math.round(ring[readPos] * volume);
            out[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
            readPos = (readPos + 1) % CAPACITY;
        }
        size -= FRAME_SIZE;
        return out;
    }

    public static synchronized void clear() {
        size = 0;
    }

    public static boolean isActive() {
        return System.currentTimeMillis() - lastWrite < 500;
    }
}
