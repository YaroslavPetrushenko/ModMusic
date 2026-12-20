package com.modmusic.audio;

import com.modmusic.ModMusic;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Захват звука с устройства записи (например «Стерео микшер» или виртуальный кабель VB-CABLE),
 * чтобы транслировать в голосовой чат музыку из приложения Spotify / Яндекс Музыки.
 * Spotify не даёт получить аудиопоток через API, поэтому это единственный легальный способ.
 */
public class CaptureSource {
    private static final AudioFormat FORMAT = new AudioFormat(48000, 16, 2, true, false);

    private final String deviceName;
    private volatile boolean running;
    private Thread thread;
    private TargetDataLine line;

    public CaptureSource(String deviceName) {
        this.deviceName = deviceName;
    }

    public static List<String> listDevices() {
        List<String> names = new ArrayList<>();
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, FORMAT);
        for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
            try {
                Mixer m = AudioSystem.getMixer(mi);
                if (m.isLineSupported(info)) names.add(mi.getName());
            } catch (Exception ignored) {
            }
        }
        return names;
    }

    public void start() throws Exception {
        Mixer.Info found = null;
        String needle = deviceName.toLowerCase(Locale.ROOT);
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, FORMAT);
        for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
            if (mi.getName().toLowerCase(Locale.ROOT).contains(needle)
                    && AudioSystem.getMixer(mi).isLineSupported(info)) {
                found = mi;
                break;
            }
        }
        if (found == null) throw new IllegalArgumentException("Устройство не найдено: " + deviceName);
        Line l = AudioSystem.getMixer(found).getLine(info);
        line = (TargetDataLine) l;
        line.open(FORMAT, 48000 * 4 / 10);
        line.start();
        running = true;
        thread = new Thread(this::loop, "ModMusic-Capture");
        thread.setDaemon(true);
        thread.start();
        ModMusic.LOGGER.info("Capturing audio from {}", found.getName());
    }

    private void loop() {
        byte[] buf = new byte[AudioBus.FRAME_SIZE * 4];
        short[] mono = new short[AudioBus.FRAME_SIZE];
        while (running) {
            int r = line.read(buf, 0, buf.length);
            int frames = r / 4;
            for (int i = 0; i < frames; i++) {
                short left = (short) ((buf[i * 4] & 0xFF) | (buf[i * 4 + 1] << 8));
                short right = (short) ((buf[i * 4 + 2] & 0xFF) | (buf[i * 4 + 3] << 8));
                mono[i] = (short) ((left + right) / 2);
            }
            AudioBus.write(mono, frames);
        }
    }

    public void stop() {
        running = false;
        if (line != null) {
            try {
                line.stop();
                line.close();
            } catch (Exception ignored) {
            }
        }
    }

    public boolean isRunning() {
        return running;
    }
}
