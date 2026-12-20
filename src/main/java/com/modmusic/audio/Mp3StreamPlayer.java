package com.modmusic.audio;

import com.modmusic.ModMusic;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.DoubleSupplier;

/**
 * Потоковое воспроизведение MP3 по URL: декодирование JLayer, вывод через javax.sound,
 * и копия звука в {@link AudioBus} для голосового чата.
 */
public class Mp3StreamPlayer {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final String url;
    private final DoubleSupplier volume;
    private final Runnable onFinished;
    private final Thread thread;

    private volatile boolean stopped = false;
    private volatile boolean paused = false;
    private volatile SourceDataLine line;
    private volatile int sampleRate = 44100;
    private volatile long skippedMs = 0;
    private volatile String error;

    public Mp3StreamPlayer(String url, DoubleSupplier volume, Runnable onFinished) {
        this.url = url;
        this.volume = volume;
        this.onFinished = onFinished;
        this.thread = new Thread(this::run, "ModMusic-Player");
        this.thread.setDaemon(true);
    }

    public void start() {
        thread.start();
    }

    public void stop() {
        stopped = true;
        SourceDataLine l = line;
        if (l != null) {
            try {
                l.stop();
                l.flush();
            } catch (Exception ignored) {
            }
        }
        synchronized (this) {
            notifyAll();
        }
        thread.interrupt();
    }

    public void setPaused(boolean p) {
        paused = p;
        SourceDataLine l = line;
        if (l != null) {
            if (p) l.stop();
            else l.start();
        }
        if (!p) {
            synchronized (this) {
                notifyAll();
            }
        }
    }

    public boolean isPaused() {
        return paused;
    }

    public String error() {
        return error;
    }

    /** Текущая позиция воспроизведения (то, что реально слышно), мс */
    public long positionMs() {
        SourceDataLine l = line;
        if (l == null) return skippedMs;
        return skippedMs + l.getLongFramePosition() * 1000L / Math.max(1, sampleRate);
    }

    private void run() {
        InputStream in = null;
        Bitstream bitstream = null;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(30))
                    .GET().build();
            HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                throw new IllegalStateException("HTTP " + resp.statusCode());
            }
            in = new BufferedInputStream(resp.body(), 64 * 1024);
            bitstream = new Bitstream(in);
            Decoder decoder = new Decoder();
            Resampler resampler = null;
            byte[] bytes = new byte[0];

            while (!stopped) {
                while (paused && !stopped) {
                    synchronized (this) {
                        wait(200);
                    }
                }
                if (stopped) break;

                Header header = bitstream.readFrame();
                if (header == null) break; // конец трека
                SampleBuffer out = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                bitstream.closeFrame();

                int channels = out.getChannelCount();
                int rate = out.getSampleFrequency();
                if (line == null) {
                    sampleRate = rate;
                    AudioFormat fmt = new AudioFormat(rate, 16, channels, true, false);
                    SourceDataLine l = AudioSystem.getSourceDataLine(fmt);
                    // ~0.25с буфер: небольшая задержка, чтобы караоке и войс были синхронны со звуком
                    l.open(fmt, rate * channels * 2 / 4);
                    if (!paused) l.start();
                    line = l;
                    resampler = new Resampler(rate, channels);
                }

                short[] pcm = out.getBuffer();
                int len = out.getBufferLength();
                float vol = (float) Math.max(0, Math.min(1, volume.getAsDouble()));
                if (bytes.length < len * 2) bytes = new byte[len * 2];
                for (int i = 0; i < len; i++) {
                    int s = Math.round(pcm[i] * vol);
                    bytes[i * 2] = (byte) s;
                    bytes[i * 2 + 1] = (byte) (s >> 8);
                }

                // копия в голосовой чат (громкость войса применяется отдельно)
                int n = resampler.process(pcm, len);
                AudioBus.write(resampler.buffer(), n);

                line.write(bytes, 0, len * 2); // блокируется — задаёт темп реального времени
            }
            if (!stopped && line != null) {
                line.drain();
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            if (!stopped) {
                error = e.getMessage();
                ModMusic.LOGGER.error("Playback failed", e);
            }
        } finally {
            try {
                if (bitstream != null) bitstream.close();
            } catch (Exception ignored) {
            }
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            SourceDataLine l = line;
            if (l != null) {
                try {
                    l.close();
                } catch (Exception ignored) {
                }
            }
            if (!stopped && onFinished != null) {
                onFinished.run();
            }
        }
    }
}
