package com.modmusic.service.spotify;

import com.google.gson.JsonObject;
import com.modmusic.ModMusic;
import com.modmusic.config.MusicConfig;
import com.modmusic.service.Http;
import net.minecraft.Util;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Вход в Spotify по OAuth 2.0 Authorization Code + PKCE (без client secret).
 * Открывается браузер, Spotify возвращает код на http://127.0.0.1:PORT/callback, который ловит
 * крошечный локальный HTTP-сервер.
 */
public final class SpotifyAuth {
    public static final String SCOPES = "user-read-currently-playing user-read-playback-state user-modify-playback-state "
            + "playlist-read-private playlist-read-collaborative user-library-read";

    private SpotifyAuth() {
    }

    public static String redirectUri() {
        return "http://127.0.0.1:" + MusicConfig.get().spotifyRedirectPort + "/callback";
    }

    public static CompletableFuture<Void> login(Consumer<String> status) {
        MusicConfig cfg = MusicConfig.get();
        if (cfg.spotifyClientId == null || cfg.spotifyClientId.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Не задан Spotify Client ID. Создайте приложение на developer.spotify.com/dashboard, " +
                            "добавьте Redirect URI " + redirectUri() + " и выполните /music spotify clientid <id>"));
        }
        // повторное нажатие «Войти» — отменяем предыдущую попытку и освобождаем порт
        cancelPending();

        CompletableFuture<Void> future = new CompletableFuture<>();
        String url;
        try {
            String verifier = randomString(64);
            String challenge = base64Url(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            String state = randomString(16);

            Map<String, String> q = new LinkedHashMap<>();
            q.put("client_id", cfg.spotifyClientId.trim());
            q.put("response_type", "code");
            q.put("redirect_uri", redirectUri());
            q.put("code_challenge_method", "S256");
            q.put("code_challenge", challenge);
            q.put("scope", SCOPES);
            q.put("state", state);
            url = "https://accounts.spotify.com/authorize?" + Http.form(q);

            pending = new Pending(verifier, state, future);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }

        ServerSocket server = null;
        try {
            server = new ServerSocket(cfg.spotifyRedirectPort, 50, InetAddress.getLoopbackAddress());
            activeServer = server;
            ServerSocket srv = server;
            Thread t = new Thread(() -> serve(srv), "ModMusic-SpotifyCallback");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            // порт занят — вход всё равно возможен вставкой адреса из браузера
            ModMusic.LOGGER.warn("Cannot listen on port {}: {}", cfg.spotifyRedirectPort, e.getMessage());
        }

        status.accept("Открываю браузер для входа в Spotify...");
        com.modmusic.player.MusicManager.send(net.minecraft.network.chat.Component.literal("Если браузер не открылся: ")
                .withStyle(net.minecraft.ChatFormatting.GRAY)
                .append(com.modmusic.client.MusicCommands.link(url)));
        if (server == null) {
            status.accept("Если после входа браузер покажет ошибку — скопируйте адрес из браузера и вставьте его в поле во вкладке Spotify (клавиша M).");
        }
        Util.getPlatform().openUri(url);
        return future;
    }

    private record Pending(String verifier, String state, CompletableFuture<Void> future) {
    }

    private static volatile Pending pending;
    private static volatile ServerSocket activeServer;

    private static void cancelPending() {
        ServerSocket s = activeServer;
        activeServer = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Есть незавершённый вход (ждём ответа от Spotify) */
    public static boolean isLoginPending() {
        Pending p = pending;
        return p != null && !p.future().isDone();
    }

    /**
     * Запасной путь: пользователь вставил адрес вида http://127.0.0.1:8888/callback?code=...&amp;state=...
     * из браузера (если локальный сервер не получил запрос).
     */
    public static CompletableFuture<Void> finishWithUrl(String pasted) {
        String query = pasted.contains("?") ? pasted.substring(pasted.indexOf('?') + 1) : pasted;
        Map<String, String> params = parseQuery(query.trim());
        Pending p = pending;
        if (p == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Сначала нажмите «Войти», затем вставьте адрес"));
        }
        return CompletableFuture.supplyAsync(() -> finish(params)).thenAccept(err -> {
            if (err != null) throw new IllegalStateException(err);
        });
    }

    private static void serve(ServerSocket server) {
        try {
            server.setSoTimeout(600_000);
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    // Chrome открывает «предварительные» соединения без запроса — не ждём их вечно
                    s.setSoTimeout(3000);
                    String first;
                    try {
                        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        first = r.readLine();
                    } catch (java.net.SocketTimeoutException e) {
                        continue;
                    }
                    if (first == null || !first.startsWith("GET /callback")) {
                        respond(s, 404, "Not found");
                        continue;
                    }
                    String path = first.split(" ")[1];
                    Map<String, String> params = parseQuery(path.contains("?") ? path.substring(path.indexOf('?') + 1) : "");
                    String err = finish(params);
                    respond(s, 200, err == null
                            ? "Готово! ModMusic подключён к Spotify. Можно закрыть вкладку и вернуться в Minecraft."
                            : "Ошибка: " + err);
                    if (err == null) break;
                } catch (java.net.SocketTimeoutException e) {
                    break;
                } catch (Exception e) {
                    if (server.isClosed()) break;
                    ModMusic.LOGGER.warn("Spotify callback error", e);
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                server.close();
            } catch (Exception ignored) {
            }
            if (activeServer == server) activeServer = null;
        }
    }

    /** @return null при успехе, иначе текст ошибки */
    private static synchronized String finish(Map<String, String> params) {
        Pending p = pending;
        if (p == null) return "вход не начат — нажмите «Войти»";
        if (p.future().isDone()) return p.future().isCompletedExceptionally() ? "нажмите «Войти» ещё раз" : null;
        // устаревшая ссылка или пустой адрес — не обрываем текущую попытку входа
        if (!params.containsKey("error") && !p.state().equals(params.get("state"))) {
            return "устаревшая ссылка входа — нажмите «Войти» ещё раз";
        }
        String code = params.get("code");
        if (!params.containsKey("error") && (code == null || code.isBlank())) return "в адресе нет code=...";
        try {
            if (params.containsKey("error")) throw new IllegalStateException("Spotify: вход отменён (" + params.get("error") + ")");
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "authorization_code");
            form.put("code", code);
            form.put("redirect_uri", redirectUri());
            form.put("client_id", MusicConfig.get().spotifyClientId.trim());
            form.put("code_verifier", p.verifier());
            tokenRequest(form);
            p.future().complete(null);
            cancelPending();
            return null;
        } catch (Exception e) {
            p.future().completeExceptionally(e);
            return e.getMessage();
        }
    }

    /** Обновляет access token, если он скоро истечёт. Возвращает актуальный токен. */
    public static synchronized String accessToken() throws Exception {
        MusicConfig cfg = MusicConfig.get();
        if (cfg.spotifyRefreshToken == null || cfg.spotifyRefreshToken.isBlank()) {
            throw new IllegalStateException("Spotify не подключён: /music spotify login");
        }
        if (System.currentTimeMillis() > cfg.spotifyExpiresAt - 60_000) {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "refresh_token");
            form.put("refresh_token", cfg.spotifyRefreshToken);
            form.put("client_id", cfg.spotifyClientId.trim());
            tokenRequest(form);
        }
        return cfg.spotifyAccessToken;
    }

    private static void tokenRequest(Map<String, String> form) throws Exception {
        HttpRequest req = Http.request("https://accounts.spotify.com/api/token")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(Http.form(form)))
                .build();
        Http.Response r = Http.send(req);
        if (!r.ok()) throw new IllegalStateException("Spotify token error " + r.status() + ": " + r.body());
        JsonObject o = r.json().getAsJsonObject();
        MusicConfig cfg = MusicConfig.get();
        cfg.spotifyAccessToken = o.get("access_token").getAsString();
        if (o.has("refresh_token")) cfg.spotifyRefreshToken = o.get("refresh_token").getAsString();
        if (o.has("scope")) cfg.spotifyScopes = o.get("scope").getAsString();
        cfg.spotifyExpiresAt = System.currentTimeMillis() + o.get("expires_in").getAsLong() * 1000L;
        MusicConfig.save();
        ModMusic.LOGGER.info("Spotify token updated");
    }

    public static void logout() {
        MusicConfig cfg = MusicConfig.get();
        cfg.spotifyAccessToken = "";
        cfg.spotifyRefreshToken = "";
        cfg.spotifyExpiresAt = 0;
        MusicConfig.save();
    }

    /** Токен получен старой версией мода без доступа к плейлистам — нужно войти заново */
    public static boolean needsRelogin() {
        String sc = MusicConfig.get().spotifyScopes;
        return isLoggedIn() && (sc == null || !sc.contains("playlist-read-private") || !sc.contains("user-library-read"));
    }

    public static boolean isLoggedIn() {
        String t = MusicConfig.get().spotifyRefreshToken;
        return t != null && !t.isBlank();
    }

    private static void respond(Socket s, int code, String text) throws Exception {
        String html = "<!doctype html><meta charset=utf-8><title>ModMusic</title>"
                + "<body style='font-family:sans-serif;background:#121212;color:#fff;display:flex;align-items:center;justify-content:center;height:100vh'>"
                + "<h2>" + text.replace("<", "&lt;") + "</h2></body>";
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        for (String part : q.split("&")) {
            int i = part.indexOf('=');
            if (i > 0) {
                m.put(URLDecoder.decode(part.substring(0, i), StandardCharsets.UTF_8),
                        URLDecoder.decode(part.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static String randomString(int len) {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(chars.charAt(rnd.nextInt(chars.length())));
        return sb.toString();
    }

    private static String base64Url(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
