package com.modmusic.lyrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.modmusic.ModMusic;
import com.modmusic.config.MusicConfig;
import com.modmusic.player.TrackInfo;
import com.modmusic.service.Http;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Откуда берётся текст (по приоритету):
 * 1. Свой файл config/modmusic/lyrics/&lt;Исполнитель - Название&gt;.lrc (или .txt) — «назначенный» текст;
 * 2. LRCLIB (lrclib.net) — бесплатная база синхронизированных текстов.
 */
public final class LyricsService {
    private static final Map<String, CompletableFuture<Lyrics>> CACHE = new ConcurrentHashMap<>();

    private LyricsService() {
    }

    public static CompletableFuture<Lyrics> get(TrackInfo track) {
        return CACHE.computeIfAbsent(track.key(), k -> CompletableFuture.supplyAsync(() -> load(track)));
    }

    public static void invalidate(TrackInfo track) {
        if (track != null) CACHE.remove(track.key());
    }

    public static Path lyricsDir() {
        return MusicConfig.dir().resolve("lyrics");
    }

    /** Имя файла, по которому мод ищет пользовательский текст для трека */
    public static String fileBaseName(TrackInfo track) {
        String name = (track.artist().isEmpty() ? "" : firstArtist(track.artist()) + " - ") + track.title();
        return name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    /** Сохраняет пользовательский текст для трека (LRC или обычный текст) */
    public static Path saveCustom(TrackInfo track, String content) throws Exception {
        boolean isLrc = content.contains("[") && content.matches("(?s).*\\[\\d{1,3}:\\d{2}.*");
        Path p = lyricsDir().resolve(fileBaseName(track) + (isLrc ? ".lrc" : ".txt"));
        Files.writeString(p, content, StandardCharsets.UTF_8);
        invalidate(track);
        return p;
    }

    private static Lyrics load(TrackInfo track) {
        try {
            Lyrics local = loadLocal(track);
            if (local != null) return local;
        } catch (Exception e) {
            ModMusic.LOGGER.warn("Failed to read local lyrics", e);
        }
        try {
            return loadLrclib(track);
        } catch (Exception e) {
            ModMusic.LOGGER.warn("LRCLIB lookup failed for {}: {}", track.display(), e.getMessage());
            return null;
        }
    }

    private static Lyrics loadLocal(TrackInfo track) throws Exception {
        Path dir = lyricsDir();
        String base = fileBaseName(track).toLowerCase(Locale.ROOT);
        String titleOnly = track.title().replaceAll("[\\\\/:*?\"<>|]", "_").trim().toLowerCase(Locale.ROOT);
        if (!Files.isDirectory(dir)) return null;
        Path match = null;
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString();
                String lower = fn.toLowerCase(Locale.ROOT);
                int dot = lower.lastIndexOf('.');
                if (dot < 0) continue;
                String stem = lower.substring(0, dot);
                String ext = lower.substring(dot + 1);
                if (!ext.equals("lrc") && !ext.equals("txt")) continue;
                if (stem.equals(base)) {
                    match = p;
                    break;
                }
                if (stem.equals(titleOnly) && match == null) match = p;
            }
        }
        if (match == null) return null;
        String content = Files.readString(match, StandardCharsets.UTF_8);
        if (match.toString().toLowerCase(Locale.ROOT).endsWith(".lrc")) {
            Lyrics l = Lyrics.parseLrc(content, "файл " + match.getFileName());
            if (!l.lines.isEmpty()) return l;
        }
        return Lyrics.fromPlain(content, track.durationMs(), "файл " + match.getFileName());
    }

    private static Lyrics loadLrclib(TrackInfo track) throws Exception {
        String artist = firstArtist(track.artist());
        String title = cleanTitle(track.title());
        String url = "https://lrclib.net/api/get?artist_name=" + Http.enc(artist)
                + "&track_name=" + Http.enc(title)
                + (track.album().isEmpty() ? "" : "&album_name=" + Http.enc(track.album()))
                + (track.durationMs() > 0 ? "&duration=" + Math.round(track.durationMs() / 1000.0) : "");
        Http.Response r = Http.send(Http.request(url).GET().build());
        JsonObject o = null;
        if (r.ok() && r.json() != null && r.json().isJsonObject() && matches(r.json().getAsJsonObject(), track)) {
            o = r.json().getAsJsonObject();
        }
        if (o == null) {
            // запасной вариант — поиск, но берём только точное совпадение исполнителя, названия и длительности,
            // иначе на экране окажется текст ДРУГОЙ песни
            o = bestMatch("https://lrclib.net/api/search?artist_name=" + Http.enc(artist) + "&track_name=" + Http.enc(title), track);
            if (o == null) o = bestMatch("https://lrclib.net/api/search?q=" + Http.enc(artist + " " + title), track);
        }
        if (o == null) return null;
        if (has(o, "syncedLyrics")) return Lyrics.parseLrc(o.get("syncedLyrics").getAsString(), "LRCLIB");
        // текст без таймингов как «караоке» только путает — показываем лишь если пользователь включил
        if (MusicConfig.get().showUnsyncedLyrics && has(o, "plainLyrics")) {
            return Lyrics.fromPlain(o.get("plainLyrics").getAsString(), track.durationMs(), "LRCLIB (без таймингов)");
        }
        return null;
    }

    private static JsonObject bestMatch(String url, TrackInfo track) throws Exception {
        Http.Response s = Http.send(Http.request(url).GET().build());
        if (!s.ok() || s.json() == null || !s.json().isJsonArray()) return null;
        JsonObject best = null;
        for (JsonElement e : s.json().getAsJsonArray()) {
            JsonObject c = e.getAsJsonObject();
            if (!matches(c, track)) continue;
            if (has(c, "syncedLyrics")) return c;
            if (best == null) best = c;
        }
        return best;
    }

    /** Тот же трек: совпадает название, исполнитель и длительность (±4 с) */
    private static boolean matches(JsonObject c, TrackInfo track) {
        String cTitle = norm(c.has("trackName") && !c.get("trackName").isJsonNull() ? c.get("trackName").getAsString() : "");
        String cArtist = norm(c.has("artistName") && !c.get("artistName").isJsonNull() ? c.get("artistName").getAsString() : "");
        String title = norm(cleanTitle(track.title()));
        String artist = norm(firstArtist(track.artist()));
        if (cTitle.isEmpty() || title.isEmpty()) return false;
        boolean titleOk = cTitle.equals(title) || cTitle.startsWith(title) || title.startsWith(cTitle);
        boolean artistOk = artist.isEmpty() || cArtist.contains(artist) || artist.contains(cArtist);
        boolean durationOk = true;
        if (track.durationMs() > 0 && c.has("duration") && !c.get("duration").isJsonNull()) {
            durationOk = Math.abs(c.get("duration").getAsDouble() - track.durationMs() / 1000.0) <= 4;
        }
        return titleOk && artistOk && durationOk;
    }

    private static String cleanTitle(String t) {
        return t.replaceAll("\\s*\\((feat|ft)\\.?[^)]*\\)", "")
                .replaceAll("(?i)\\s*-\\s*(remaster(ed)?|live|radio edit|single version).*$", "")
                .trim();
    }

    /** Только буквы и цифры в нижнем регистре: «Дайте танк (!)» → «дайтетанк» */
    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static boolean has(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() && !o.get(key).getAsString().isBlank();
    }

    private static String firstArtist(String artists) {
        int i = artists.indexOf(',');
        return i > 0 ? artists.substring(0, i).trim() : artists.trim();
    }
}
