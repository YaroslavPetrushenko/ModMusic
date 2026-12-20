package com.modmusic.service.yandex;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.modmusic.config.MusicConfig;
import com.modmusic.player.PlaylistInfo;
import com.modmusic.player.TrackInfo;
import com.modmusic.service.Http;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Неофициальный API Яндекс Музыки (api.music.yandex.net), тот же, что используют мобильные клиенты
 * и библиотека yandex-music-api. Для полноценных треков нужна подписка Яндекс Плюс,
 * без неё отдаются 30-секундные превью.
 */
public final class YandexClient {
    private static final String API = "https://api.music.yandex.net";
    /** client_id официального приложения Яндекс Музыки (используется для получения токена) */
    public static final String OAUTH_CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d";
    private static final String SIGN_SALT = "XGRlBW9FXlekgbPrRHuSiA";

    private static String cachedUid;

    private YandexClient() {
    }

    public static String oauthUrl() {
        return "https://oauth.yandex.ru/authorize?response_type=token&client_id=" + OAUTH_CLIENT_ID;
    }

    public static boolean isLoggedIn() {
        String t = MusicConfig.get().yandexToken;
        return t != null && !t.isBlank();
    }

    /** Принимает как голый токен, так и целиком скопированный URL с #access_token=... */
    public static String extractToken(String input) {
        Matcher m = Pattern.compile("access_token=([^&\\s]+)").matcher(input);
        return m.find() ? m.group(1) : input.trim();
    }

    public static void setToken(String token) {
        MusicConfig.get().yandexToken = extractToken(token);
        MusicConfig.save();
        cachedUid = null;
        cachedLogin = null;
    }

    public static void logout() {
        MusicConfig.get().yandexToken = "";
        MusicConfig.save();
        cachedUid = null;
        cachedLogin = null;
    }

    /** Проверяет токен и возвращает логин пользователя */
    public static String account() throws Exception {
        JsonObject acc = get("/account/status").getAsJsonObject("account");
        cachedUid = acc.get("uid").getAsString();
        cachedLogin = acc.has("login") ? acc.get("login").getAsString() : cachedUid;
        return cachedLogin;
    }

    private static volatile String cachedLogin;

    /** Логин, если уже известен (без запроса) */
    public static String knownLogin() {
        return cachedLogin;
    }

    private static String uid() throws Exception {
        if (cachedUid == null) account();
        return cachedUid;
    }

    public static List<TrackInfo> search(String text) throws Exception {
        JsonObject res = get("/search?type=track&page=0&nocorrect=false&text=" + Http.enc(text));
        List<TrackInfo> list = new ArrayList<>();
        if (res.has("tracks") && !res.get("tracks").isJsonNull()) {
            for (JsonElement e : res.getAsJsonObject("tracks").getAsJsonArray("results")) {
                TrackInfo t = parseTrack(e.getAsJsonObject());
                if (t != null) list.add(t);
            }
        }
        return list;
    }

    /** Треки «Мне нравится» */
    public static List<TrackInfo> likedTracks(int limit) throws Exception {
        JsonObject res = get("/users/" + uid() + "/likes/tracks");
        JsonArray arr = res.getAsJsonObject("library").getAsJsonArray("tracks");
        List<String> ids = new ArrayList<>();
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            String id = o.get("id").getAsString();
            if (o.has("albumId")) id += ":" + o.get("albumId").getAsString();
            ids.add(id);
            if (ids.size() >= limit) break;
        }
        return tracks(ids);
    }

    /** Плейлисты пользователя (первым — «Мне нравится») */
    public static List<PlaylistInfo> playlists() throws Exception {
        List<PlaylistInfo> list = new ArrayList<>();
        list.add(new PlaylistInfo("yandex", PlaylistInfo.LIKED, uid(), "Мне нравится", -1));
        JsonElement res = getRaw("/users/" + uid() + "/playlists/list");
        if (res != null && res.isJsonArray()) {
            for (JsonElement e : res.getAsJsonArray()) {
                JsonObject p = e.getAsJsonObject();
                String owner = p.has("uid") ? p.get("uid").getAsString()
                        : p.getAsJsonObject("owner").get("uid").getAsString();
                list.add(new PlaylistInfo("yandex", p.get("kind").getAsString(), owner,
                        p.get("title").getAsString(), p.has("trackCount") ? p.get("trackCount").getAsInt() : -1));
            }
        }
        return list;
    }

    public static List<TrackInfo> playlistTracks(PlaylistInfo p) throws Exception {
        if (p.isLiked()) return likedTracks(300);
        JsonObject res = get("/users/" + p.ownerId() + "/playlists/" + p.id() + "?rich-tracks=true");
        List<TrackInfo> list = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        if (res.has("tracks")) {
            for (JsonElement e : res.getAsJsonArray("tracks")) {
                JsonObject item = e.getAsJsonObject();
                if (item.has("track") && item.get("track").isJsonObject()) {
                    TrackInfo t = parseTrack(item.getAsJsonObject("track"));
                    if (t != null) list.add(t);
                } else if (item.has("id")) {
                    missing.add(item.get("id").getAsString() + (item.has("albumId") ? ":" + item.get("albumId").getAsString() : ""));
                }
                if (list.size() + missing.size() >= 300) break;
            }
        }
        if (!missing.isEmpty()) list.addAll(tracks(missing));
        return list;
    }

    /** Волна (радио-сессия): результат — id сессии и первая партия треков */
    public record Wave(String sessionId, List<TrackInfo> tracks) {
    }

    public static final String MY_WAVE = "user:onyourwave";

    /**
     * Запускает волну по сидам: "user:onyourwave", "track:123", "artist:1", "album:1"...
     */
    public static Wave waveStart(List<String> seeds) throws Exception {
        JsonObject body = new JsonObject();
        JsonArray arr = new JsonArray();
        seeds.forEach(arr::add);
        body.add("seeds", arr);
        body.addProperty("includeTracksInResponse", true);
        try {
            JsonObject res = postJson("/rotor/session/new", body);
            List<TrackInfo> tracks = sequence(res);
            if (!tracks.isEmpty()) {
                return new Wave(res.has("radioSessionId") ? res.get("radioSessionId").getAsString() : null, tracks);
            }
        } catch (Exception e) {
            if (seeds.size() != 1) throw e;
        }
        // запасной (старый) API станций
        JsonObject res = get("/rotor/station/" + seeds.get(0) + "/tracks?settings2=true");
        return new Wave(null, sequence(res));
    }

    /** Следующая партия волны. played — уже сыгранные треки (чтобы не повторялись) */
    public static List<TrackInfo> waveNext(Wave wave, List<String> seeds, List<TrackInfo> played) throws Exception {
        if (wave.sessionId() != null) {
            JsonObject body = new JsonObject();
            JsonArray q = new JsonArray();
            for (int i = Math.max(0, played.size() - 50); i < played.size(); i++) q.add(played.get(i).id());
            body.add("queue", q);
            return sequence(postJson("/rotor/session/" + wave.sessionId() + "/tracks", body));
        }
        return waveStart(seeds).tracks();
    }

    /** «Моя волна» */
    public static List<TrackInfo> myWave() throws Exception {
        return waveStart(List.of(MY_WAVE)).tracks();
    }

    /** Сиды для волны по плейлисту: несколько треков из него (сиды комбинируются) */
    public static List<String> playlistSeeds(List<TrackInfo> tracks) {
        List<TrackInfo> copy = new ArrayList<>(tracks);
        java.util.Collections.shuffle(copy);
        List<String> seeds = new ArrayList<>();
        for (TrackInfo t : copy) {
            seeds.add("track:" + t.id().split(":")[0]);
            if (seeds.size() >= 5) break;
        }
        return seeds;
    }

    private static List<TrackInfo> sequence(JsonObject res) {
        List<TrackInfo> list = new ArrayList<>();
        if (res == null || !res.has("sequence")) return list;
        for (JsonElement e : res.getAsJsonArray("sequence")) {
            JsonObject item = e.getAsJsonObject();
            if (!item.has("track") || !item.get("track").isJsonObject()) continue;
            TrackInfo t = parseTrack(item.getAsJsonObject("track"));
            if (t != null) list.add(t);
        }
        return list;
    }

    private static JsonObject postJson(String path, JsonObject body) throws Exception {
        HttpRequest req = auth(API + path)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        Http.Response r = Http.send(req);
        check(r);
        return r.json().getAsJsonObject().getAsJsonObject("result");
    }

    public static List<TrackInfo> tracks(List<String> ids) throws Exception {
        if (ids.isEmpty()) return List.of();
        HttpRequest req = auth(API + "/tracks")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("track-ids=" + Http.enc(String.join(",", ids)) + "&with-positions=false"))
                .build();
        Http.Response r = Http.send(req);
        check(r);
        List<TrackInfo> list = new ArrayList<>();
        for (JsonElement e : r.json().getAsJsonObject().getAsJsonArray("result")) {
            TrackInfo t = parseTrack(e.getAsJsonObject());
            if (t != null) list.add(t);
        }
        return list;
    }

    /** Прямая ссылка на MP3 лучшего доступного качества */
    public static String streamUrl(TrackInfo track) throws Exception {
        String trackId = track.id().split(":")[0];
        JsonElement res = getRaw("/tracks/" + trackId + "/download-info");
        JsonObject best = null;
        for (JsonElement e : res.getAsJsonArray()) {
            JsonObject o = e.getAsJsonObject();
            if (!"mp3".equals(o.get("codec").getAsString())) continue;
            if (best == null || o.get("bitrateInKbps").getAsInt() > best.get("bitrateInKbps").getAsInt()) best = o;
        }
        if (best == null) throw new IllegalStateException("Трек недоступен для воспроизведения");

        String infoUrl = best.get("downloadInfoUrl").getAsString();
        Http.Response xml = Http.send(auth(infoUrl).GET().build());
        check(xml);
        String host = tag(xml.body(), "host");
        String path = tag(xml.body(), "path");
        String ts = tag(xml.body(), "ts");
        String s = tag(xml.body(), "s");
        String sign = HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                .digest((SIGN_SALT + path.substring(1) + s).getBytes(StandardCharsets.UTF_8)));
        return "https://" + host + "/get-mp3/" + sign + "/" + ts + path;
    }

    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + ">(.*?)</" + name + ">", Pattern.DOTALL).matcher(xml);
        if (!m.find()) throw new IllegalStateException("Некорректный ответ download-info (" + name + ")");
        return m.group(1).trim();
    }

    private static TrackInfo parseTrack(JsonObject o) {
        if (o == null) return null;
        if (o.has("available") && !o.get("available").getAsBoolean()) return null;
        String id = o.get("id").getAsString();
        String album = "";
        if (o.has("albums") && !o.getAsJsonArray("albums").isEmpty()) {
            JsonObject a = o.getAsJsonArray("albums").get(0).getAsJsonObject();
            album = a.has("title") ? a.get("title").getAsString() : "";
            if (!id.contains(":")) id += ":" + a.get("id").getAsString();
        }
        StringBuilder artists = new StringBuilder();
        if (o.has("artists")) {
            for (JsonElement a : o.getAsJsonArray("artists")) {
                if (!artists.isEmpty()) artists.append(", ");
                artists.append(a.getAsJsonObject().get("name").getAsString());
            }
        }
        String title = o.get("title").getAsString();
        if (o.has("version") && !o.get("version").isJsonNull() && !o.get("version").getAsString().isBlank()) {
            title += " (" + o.get("version").getAsString() + ")";
        }
        long duration = o.has("durationMs") ? o.get("durationMs").getAsLong() : 0;
        return new TrackInfo("yandex", id, title, artists.toString(), album, duration);
    }

    private static JsonObject get(String path) throws Exception {
        return getRaw(path).getAsJsonObject();
    }

    private static JsonElement getRaw(String path) throws Exception {
        Http.Response r = Http.send(auth(API + path).GET().build());
        check(r);
        return r.json().getAsJsonObject().get("result");
    }

    private static HttpRequest.Builder auth(String url) {
        if (!isLoggedIn()) throw new IllegalStateException("Яндекс Музыка не подключена: /music yandex login");
        return Http.request(url)
                .header("Authorization", "OAuth " + MusicConfig.get().yandexToken)
                .header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
                .header("Accept-Language", "ru");
    }

    private static void check(Http.Response r) {
        if (r.status() == 401 || r.status() == 403) {
            throw new IllegalStateException("Токен Яндекса недействителен — войдите заново (/music yandex login)");
        }
        if (!r.ok()) throw new IllegalStateException("Яндекс API " + r.status());
    }
}
