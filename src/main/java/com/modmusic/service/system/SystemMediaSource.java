package com.modmusic.service.system;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.modmusic.ModMusic;
import com.modmusic.config.MusicConfig;
import com.modmusic.player.TrackInfo;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * «С компьютера»: берёт то, что играет в любом плеере Windows (Spotify, в том числе бесплатный,
 * Яндекс Музыка, браузер, VLC...), через системные медиа-элементы управления Windows.
 * Без аккаунтов и подписок. Работает через встроенный Windows PowerShell 5.1.
 */
public final class SystemMediaSource {
    public record NowPlaying(TrackInfo track, String app, String appId, boolean playing, long positionMs, long updatedAt) {
        public long currentPosition() {
            long p = positionMs + (playing ? Math.max(0, System.currentTimeMillis() - updatedAt) : 0);
            return track.durationMs() > 0 ? Math.min(p, track.durationMs()) : p;
        }
    }

    private static Process process;
    private static Thread reader;
    private static volatile NowPlaying now;
    private static volatile String lastError;
    private static volatile boolean running;

    private SystemMediaSource() {
    }

    public static boolean isSupported() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static boolean isRunning() {
        return running && process != null && process.isAlive();
    }

    public static NowPlaying now() {
        return now;
    }

    public static String lastError() {
        return lastError;
    }

    public static synchronized void start() throws Exception {
        if (isRunning()) return;
        if (!isSupported()) throw new IllegalStateException("Режим «С компьютера» пока работает только в Windows");
        Path dir = MusicConfig.dir();
        Path script = dir.resolve("smtc.ps1");
        try (InputStream in = SystemMediaSource.class.getResourceAsStream("/assets/modmusic/smtc.ps1")) {
            if (in == null) throw new IllegalStateException("smtc.ps1 not found in mod jar");
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.deleteIfExists(commandFile());

        String ps = System.getenv().getOrDefault("SystemRoot", "C:\\Windows") + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";
        ProcessBuilder pb = new ProcessBuilder(ps, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", script.toString(), "-CommandFile", commandFile().toString());
        pb.redirectErrorStream(true);
        process = pb.start();
        running = true;
        Process p = process;
        reader = new Thread(() -> readLoop(p), "ModMusic-SystemMedia");
        reader.setDaemon(true);
        reader.start();
        ModMusic.LOGGER.info("System media watcher started");
    }

    public static synchronized void stop() {
        running = false;
        now = null;
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
    }

    private static void readLoop(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.startsWith("{")) continue;
                try {
                    parse(JsonParser.parseString(line).getAsJsonObject());
                } catch (Exception e) {
                    ModMusic.LOGGER.debug("Bad SMTC line: {}", line);
                }
            }
        } catch (Exception e) {
            lastError = e.getMessage();
        } finally {
            if (running) {
                lastError = "Процесс чтения медиа завершился";
                running = false;
            }
        }
    }

    private static void parse(JsonObject o) {
        if (o.has("error")) {
            lastError = o.get("error").getAsString();
            return;
        }
        lastError = null;
        if (o.has("none") || !o.has("title") || o.get("title").isJsonNull() || o.get("title").getAsString().isBlank()) {
            now = null;
            return;
        }
        String title = str(o, "title");
        String artist = str(o, "artist");
        String album = str(o, "album");
        String appId = str(o, "app");
        String app = appName(appId);
        long duration = o.has("duration") ? o.get("duration").getAsLong() : 0;
        long position = o.has("position") ? o.get("position").getAsLong() : 0;
        long updated = o.has("updated") ? o.get("updated").getAsLong() : System.currentTimeMillis();
        // если плеер давно не обновлял позицию, а время «updated» некорректно (0/1601 год) — считаем от текущего момента
        if (updated < 1_000_000_000_000L) updated = System.currentTimeMillis();
        boolean playing = "Playing".equalsIgnoreCase(str(o, "status"));

        TrackInfo track = new TrackInfo("system", (artist + "|" + title).toLowerCase(Locale.ROOT), title, artist, album, duration);
        NowPlaying prev = now;
        // защита от «скачков»: если трек тот же и позиция не менялась — оставляем прежний отсчёт
        now = new NowPlaying(track, app, appId, playing, position, updated);
        if (prev != null && !prev.track().key().equals(track.key())) {
            ModMusic.LOGGER.debug("System media track: {} ({})", track.display(), app);
        }
    }

    /** Команда плееру: toggle / next / prev */
    public static void command(String cmd) {
        try {
            Files.writeString(commandFile(), cmd, StandardCharsets.UTF_8);
        } catch (Exception e) {
            lastError = e.getMessage();
        }
    }

    private static Path commandFile() {
        return MusicConfig.dir().resolve("smtc_cmd.txt");
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    private static String appName(String id) {
        String l = id.toLowerCase(Locale.ROOT);
        if (l.contains("spotify")) return "Spotify";
        if (l.contains("yandex") || l.contains("яндекс")) return "Яндекс Музыка";
        if (l.contains("chrome")) return "Chrome";
        if (l.contains("msedge") || l.contains("edge")) return "Edge";
        if (l.contains("firefox")) return "Firefox";
        if (l.contains("opera")) return "Opera";
        if (l.contains("browser")) return "Яндекс Браузер";
        if (l.contains("vlc")) return "VLC";
        if (l.contains("aimp")) return "AIMP";
        if (l.contains("zunemusic") || l.contains("media")) return "Медиаплеер";
        int slash = Math.max(id.lastIndexOf('\\'), id.lastIndexOf('!'));
        String n = slash >= 0 ? id.substring(slash + 1) : id;
        return n.endsWith(".exe") ? n.substring(0, n.length() - 4) : n;
    }
}
