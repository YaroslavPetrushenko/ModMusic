package com.modmusic.audio;

import com.modmusic.ModMusic;
import com.modmusic.config.MusicConfig;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Захват звука конкретного приложения (Spotify, браузер, Яндекс Музыка...) средствами Windows —
 * без «Стерео микшера», виртуальных кабелей и без микрофона. Если приложение не удаётся определить,
 * захватывается весь звук компьютера, кроме самого Minecraft (чтобы не было эха от войс-чата).
 */
public final class AppLoopbackCapture {
    private static Process process;
    private static Thread reader;
    private static volatile String target; // что сейчас захватываем (для сравнения)
    private static volatile String description = "";

    private AppLoopbackCapture() {
    }

    public static boolean isRunning() {
        return process != null && process.isAlive();
    }

    /** Например: «Spotify» или «весь звук ПК (кроме игры)» */
    public static String description() {
        return isRunning() ? description : "";
    }

    /**
     * Захватывать звук приложения с таким идентификатором (как его называет Windows, например "Spotify.exe").
     * Повторный вызов с тем же приложением ничего не делает.
     */
    public static synchronized void ensure(String appId, String appName) {
        String exe = appId != null && appId.toLowerCase(Locale.ROOT).endsWith(".exe") ? appId : null;
        long pid = exe != null ? findRootPid(exe) : -1;
        boolean include = pid > 0;
        if (!include) pid = ProcessHandle.current().pid();
        String key = (include ? "inc:" : "exc:") + pid;
        if (key.equals(target) && isRunning()) return;
        stop();
        try {
            start(pid, include);
            target = key;
            description = include ? appName : "весь звук ПК (кроме игры)";
            ModMusic.LOGGER.info("Loopback capture: {} (pid {}, {})", description, pid, include ? "include" : "exclude");
        } catch (Exception e) {
            ModMusic.LOGGER.warn("Loopback capture failed", e);
        }
    }

    public static synchronized void stop() {
        target = null;
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
    }

    private static void start(long pid, boolean include) throws Exception {
        Path script = MusicConfig.dir().resolve("loopback.ps1");
        try (InputStream in = AppLoopbackCapture.class.getResourceAsStream("/assets/modmusic/loopback.ps1")) {
            if (in == null) throw new IllegalStateException("loopback.ps1 not found");
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        }
        String ps = System.getenv().getOrDefault("SystemRoot", "C:\\Windows") + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";
        ProcessBuilder pb = new ProcessBuilder(ps, "-MTA", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", script.toString(), "-TargetPid", Long.toString(pid), "-Mode", include ? "include" : "exclude");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        process = p;
        reader = new Thread(() -> readLoop(p), "ModMusic-Loopback");
        reader.setDaemon(true);
        reader.start();
    }

    private static void readLoop(Process p) {
        byte[] buf = new byte[AudioBus.FRAME_SIZE * 4];
        short[] mono = new short[AudioBus.FRAME_SIZE];
        int filled = 0;
        try (InputStream in = p.getInputStream()) {
            while (true) {
                int r = in.read(buf, filled, buf.length - filled);
                if (r < 0) break;
                filled += r;
                int frames = filled / 4;
                if (frames == 0) continue;
                for (int i = 0; i < frames; i++) {
                    short left = (short) ((buf[i * 4] & 0xFF) | (buf[i * 4 + 1] << 8));
                    short right = (short) ((buf[i * 4 + 2] & 0xFF) | (buf[i * 4 + 3] << 8));
                    mono[i] = (short) ((left + right) / 2);
                }
                AudioBus.write(mono, frames);
                int rest = filled - frames * 4;
                System.arraycopy(buf, frames * 4, buf, 0, rest);
                filled = rest;
            }
        } catch (Exception ignored) {
        }
    }

    /** PID «главного» процесса приложения (у Spotify/браузеров их много — нужен корень дерева) */
    private static long findRootPid(String exe) {
        String suffix = "\\" + exe.toLowerCase(Locale.ROOT);
        List<ProcessHandle> matches = ProcessHandle.allProcesses()
                .filter(ph -> ph.info().command().map(c -> c.toLowerCase(Locale.ROOT).endsWith(suffix)).orElse(false))
                .toList();
        for (ProcessHandle ph : matches) {
            Optional<ProcessHandle> parent = ph.parent();
            boolean parentSame = parent.isPresent() && matches.stream().anyMatch(m -> m.pid() == parent.get().pid());
            if (!parentSame) return ph.pid();
        }
        return matches.isEmpty() ? -1 : matches.get(0).pid();
    }
}
