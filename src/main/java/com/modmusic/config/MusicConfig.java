package com.modmusic.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.modmusic.ModMusic;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Настройки и токены. Хранятся в config/modmusic/config.json (только на этом компьютере).
 */
public class MusicConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static MusicConfig instance = new MusicConfig();

    // ---- Spotify ----
    /** Client ID приложения из https://developer.spotify.com/dashboard */
    public String spotifyClientId = "";
    public String spotifyAccessToken = "";
    public String spotifyRefreshToken = "";
    public long spotifyExpiresAt = 0;
    public String spotifyScopes = "";
    public int spotifyRedirectPort = 8888;

    // ---- «С компьютера» ----
    /** Подхватывать музыку из любого плеера Windows; включается снова при запуске игры */
    public boolean systemMode = false;

    // ---- Yandex Music ----
    public String yandexToken = "";

    // ---- Playback ----
    /** Громкость локального воспроизведения 0..1 (дополнительно умножается на громкость «Музыкальные блоки» в настройках MC) */
    public float volume = 0.6f;
    /** Громкость музыки в голосовом чате 0..1 */
    public float voiceVolume = 0.35f;
    /** Транслировать музыку в Simple Voice Chat */
    public boolean voiceEnabled = false;
    /** Имя устройства записи для режима захвата (например "CABLE Output" или "Stereo Mix"). Пусто = не используется */
    public String captureDevice = "";

    // ---- HUD / Karaoke ----
    public boolean hudEnabled = true;
    public boolean karaokeEnabled = true;
    /** Сдвиг текста в мс (положительный — текст позже) */
    public int lyricsOffsetMs = 0;
    /** Показывать тексты без таймингов (строки распределяются по треку примерно) */
    public boolean showUnsyncedLyrics = false;
    /** Слышать свою музыку через войс-чат (для проверки в одиночку) */
    public boolean voiceEcho = false;
    /** Положение караоке: 0 = снизу над хотбаром, 1 = сверху, 2 = по центру */
    public int karaokePosition = 0;
    public float karaokeScale = 1.25f;
    public int karaokeColor = 0xFF55FFFF;
    public int karaokeBaseColor = 0xFFFFFFFF;

    public static MusicConfig get() {
        return instance;
    }

    public static Path dir() {
        Path p = FMLPaths.CONFIGDIR.get().resolve("modmusic");
        try {
            Files.createDirectories(p);
            Files.createDirectories(p.resolve("lyrics"));
        } catch (IOException ignored) {
        }
        return p;
    }

    private static Path file() {
        return dir().resolve("config.json");
    }

    public static void load() {
        Path f = file();
        if (Files.exists(f)) {
            try {
                MusicConfig c = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), MusicConfig.class);
                if (c != null) instance = c;
            } catch (Exception e) {
                ModMusic.LOGGER.error("Failed to read ModMusic config", e);
            }
        }
        save();
    }

    public static synchronized void save() {
        try {
            Files.writeString(file(), GSON.toJson(instance), StandardCharsets.UTF_8);
        } catch (IOException e) {
            ModMusic.LOGGER.error("Failed to save ModMusic config", e);
        }
    }
}
