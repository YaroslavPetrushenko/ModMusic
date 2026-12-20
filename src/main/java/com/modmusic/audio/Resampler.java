package com.modmusic.audio;

/**
 * Простой потоковый линейный ресемплер interleaved PCM -> 48 кГц моно.
 */
public final class Resampler {
    private final int srcRate;
    private final int channels;
    private double pos = 0; // дробная позиция в исходном потоке относительно начала текущего блока
    private short last = 0;
    private short[] out = new short[4096];

    public Resampler(int srcRate, int channels) {
        this.srcRate = srcRate;
        this.channels = Math.max(1, channels);
    }

    /**
     * @return количество сэмплов в {@link #buffer()}
     */
    public int process(short[] interleaved, int len) {
        int frames = len / channels;
        if (frames == 0) return 0;
        double step = (double) srcRate / AudioBus.SAMPLE_RATE;
        int needed = (int) Math.ceil((frames - pos) / step) + 2;
        if (out.length < needed) out = new short[needed];
        int n = 0;
        while (pos < frames) {
            int i = (int) pos;
            double frac = pos - i;
            short a = i == 0 && pos < 0 ? last : mono(interleaved, i);
            short b = i + 1 < frames ? mono(interleaved, i + 1) : a;
            out[n++] = (short) (a + (b - a) * frac);
            pos += step;
        }
        pos -= frames;
        last = mono(interleaved, frames - 1);
        return n;
    }

    public short[] buffer() {
        return out;
    }

    private short mono(short[] buf, int frame) {
        if (channels == 1) return buf[frame];
        int sum = 0;
        for (int c = 0; c < channels; c++) sum += buf[frame * channels + c];
        return (short) (sum / channels);
    }
}
