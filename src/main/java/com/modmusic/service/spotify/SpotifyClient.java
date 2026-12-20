package com.modmusic.service.spotify;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.modmusic.player.PlaylistInfo;
import com.modmusic.player.TrackInfo;
import com.modmusic.service.Http;

import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * Spotify Web API. Spotify не отдаёт аудиопоток сторонним приложениям — музыка играет в самом
 * клиенте Spotify (ПК/телефон), а мод получает «что сейчас играет» + позицию для караоке
 * и управляет воспроизведением (управление требует Spotify Premium).
 */
public final class SpotifyClient {
    private static final String API = "https://api.spotify.com/v1";
    public static final String PREMIUM_MSG = "Spotify требует Premium у владельца приложения (аккаунта, где создан Client ID). "
            + "Если подписку оформили только что — подождите несколько часов.";

    private SpotifyClient() {
    }

    public record NowPlaying(TrackInfo track, long progressMs, boolean playing, long fetchedAt) {
    }

    /** @return null если ничего не играет */
    public static NowPlaying currentlyPlaying() throws Exception {
        Http.Response r = Http.send(auth(API + "/me/player/currently-playing").GET().build());
        if (r.status() == 204 || r.body() == null || r.body().isBlank()) return null;
        check(r);
        JsonObject o = r.json().getAsJsonObject();
        JsonElement item = o.get("item");
        if (item == null || item.isJsonNull()) return null;
        TrackInfo t = parseTrack(item.getAsJsonObject());
        long progress = o.has("progress_ms") && !o.get("progress_ms").isJsonNull() ? o.get("progress_ms").getAsLong() : 0;
        boolean playing = o.has("is_playing") && o.get("is_playing").getAsBoolean();
        return new NowPlaying(t, progress, playing, System.currentTimeMillis());
    }

    public static List<TrackInfo> search(String query) throws Exception {
        Http.Response r = Http.send(auth(API + "/search?type=track&limit=10&q=" + Http.enc(query)).GET().build());
        check(r);
        List<TrackInfo> list = new ArrayList<>();
        JsonArray items = r.json().getAsJsonObject().getAsJsonObject("tracks").getAsJsonArray("items");
        for (JsonElement e : items) list.add(parseTrack(e.getAsJsonObject()));
        return list;
    }

    /** Плейлисты пользователя (первым — «Любимые треки») */
    public static List<PlaylistInfo> playlists() throws Exception {
        List<PlaylistInfo> list = new ArrayList<>();
        list.add(new PlaylistInfo("spotify", PlaylistInfo.LIKED, "", "Любимые треки", -1));
        String url = API + "/me/playlists?limit=50";
        while (url != null && list.size() < 300) {
            Http.Response r = Http.send(auth(url).GET().build());
            check(r);
            JsonObject o = r.json().getAsJsonObject();
            for (JsonElement e : o.getAsJsonArray("items")) {
                if (e == null || e.isJsonNull()) continue;
                JsonObject p = e.getAsJsonObject();
                int count = -1;
                JsonObject counts = p.has("items") && p.get("items").isJsonObject() ? p.getAsJsonObject("items")
                        : p.has("tracks") && p.get("tracks").isJsonObject() ? p.getAsJsonObject("tracks") : null;
                if (counts != null && counts.has("total")) count = counts.get("total").getAsInt();
                list.add(new PlaylistInfo("spotify", p.get("id").getAsString(), "", p.get("name").getAsString(), count));
            }
            url = o.has("next") && !o.get("next").isJsonNull() ? o.get("next").getAsString() : null;
        }
        return list;
    }

    /** Треки плейлиста (до 300) */
    public static List<TrackInfo> playlistTracks(PlaylistInfo p) throws Exception {
        String url = p.isLiked() ? API + "/me/tracks?limit=50" : API + "/playlists/" + p.id() + "/items?limit=50";
        List<TrackInfo> list = new ArrayList<>();
        while (url != null && list.size() < 300) {
            Http.Response r = Http.send(auth(url).GET().build());
            check(r);
            JsonObject o = r.json().getAsJsonObject();
            for (JsonElement e : o.getAsJsonArray("items")) {
                if (e == null || e.isJsonNull()) continue;
                JsonObject it = e.getAsJsonObject();
                JsonElement tr = it.has("track") ? it.get("track") : it.get("item");
                if (tr == null || !tr.isJsonObject()) continue;
                JsonObject t = tr.getAsJsonObject();
                if (t.has("type") && !"track".equals(t.get("type").getAsString())) continue;
                if (!t.has("id") || t.get("id").isJsonNull()) continue; // локальные файлы
                list.add(parseTrack(t));
            }
            url = o.has("next") && !o.get("next").isJsonNull() ? o.get("next").getAsString() : null;
        }
        return list;
    }

    /** Включить плейлист с выбранного трека */
    public static void playPlaylist(PlaylistInfo p, List<TrackInfo> tracks, int startIndex, boolean shuffle) throws Exception {
        setShuffle(shuffle);
        JsonObject body = new JsonObject();
        if (p.isLiked()) {
            // «Любимые» нельзя включить как контекст — передаём список треков
            JsonArray uris = new JsonArray();
            int from = Math.max(0, startIndex);
            for (int i = from; i < Math.min(tracks.size(), from + 100); i++) uris.add("spotify:track:" + tracks.get(i).id());
            body.add("uris", uris);
        } else {
            body.addProperty("context_uri", "spotify:playlist:" + p.id());
            if (startIndex > 0 && startIndex < tracks.size()) {
                JsonObject offset = new JsonObject();
                offset.addProperty("uri", "spotify:track:" + tracks.get(startIndex).id());
                body.add("offset", offset);
            }
        }
        player("PUT", "/play", body.toString());
    }

    public static void setShuffle(boolean on) throws Exception {
        try {
            player("PUT", "/shuffle?state=" + on, null);
        } catch (IllegalStateException ignored) {
            // нет активного устройства — /play ниже выдаст понятную ошибку
        }
    }

    public static void playTrack(TrackInfo t) throws Exception {
        JsonObject body = new JsonObject();
        JsonArray uris = new JsonArray();
        uris.add("spotify:track:" + t.id());
        body.add("uris", uris);
        player("PUT", "/play", body.toString());
    }

    public static void resume() throws Exception {
        player("PUT", "/play", null);
    }

    public static void pause() throws Exception {
        player("PUT", "/pause", null);
    }

    public static void next() throws Exception {
        player("POST", "/next", null);
    }

    public static void previous() throws Exception {
        player("POST", "/previous", null);
    }

    public static void volume(int percent) throws Exception {
        player("PUT", "/volume?volume_percent=" + Math.max(0, Math.min(100, percent)), null);
    }

    private static void player(String method, String path, String json) throws Exception {
        HttpRequest.Builder b = auth(API + "/me/player" + path);
        HttpRequest.BodyPublisher pub = json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json);
        if (json != null) b.header("Content-Type", "application/json");
        b.method(method, pub);
        Http.Response r = Http.send(b.build());
        if (r.status() == 404) throw new IllegalStateException("Нет активного устройства Spotify — запустите Spotify и включите любой трек");
        if (r.status() == 403) {
            check(r);
            throw new IllegalStateException("Spotify запретил управление (нужен Premium)");
        }
        check(r);
    }

    private static TrackInfo parseTrack(JsonObject item) {
        StringBuilder artists = new StringBuilder();
        if (item.has("artists")) {
            for (JsonElement a : item.getAsJsonArray("artists")) {
                if (!artists.isEmpty()) artists.append(", ");
                artists.append(a.getAsJsonObject().get("name").getAsString());
            }
        }
        String album = item.has("album") ? item.getAsJsonObject("album").get("name").getAsString() : "";
        String id = item.has("id") && !item.get("id").isJsonNull() ? item.get("id").getAsString() : item.get("name").getAsString();
        return new TrackInfo("spotify", id, item.get("name").getAsString(), artists.toString(), album,
                item.has("duration_ms") ? item.get("duration_ms").getAsLong() : 0);
    }

    private static HttpRequest.Builder auth(String url) throws Exception {
        return Http.request(url).header("Authorization", "Bearer " + SpotifyAuth.accessToken());
    }

    private static void check(Http.Response r) {
        if (r.status() == 403 && r.body() != null && r.body().toLowerCase().contains("premium")) {
            throw new IllegalStateException(PREMIUM_MSG);
        }
        if (!r.ok()) throw new IllegalStateException("Spotify API " + r.status() + ": " + r.body());
    }
}
