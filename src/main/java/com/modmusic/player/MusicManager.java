package com.modmusic.player;

import com.modmusic.ModMusic;
import com.modmusic.audio.AppLoopbackCapture;
import com.modmusic.audio.AudioBus;
import com.modmusic.audio.CaptureSource;
import com.modmusic.audio.Mp3StreamPlayer;
import com.modmusic.config.MusicConfig;
import com.modmusic.lyrics.Lyrics;
import com.modmusic.lyrics.LyricsService;
import com.modmusic.service.spotify.SpotifyClient;
import com.modmusic.service.system.SystemMediaSource;
import com.modmusic.service.yandex.YandexClient;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.sounds.SoundSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Центральное состояние плеера: что играет, откуда, позиция и текст.
 */
public final class MusicManager {
    public enum Mode {NONE, YANDEX, SPOTIFY, SYSTEM}

    private static final ScheduledExecutorService EXEC = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "ModMusic-Worker");
        t.setDaemon(true);
        return t;
    });

    private static volatile Mode mode = Mode.NONE;

    // Яндекс: собственное воспроизведение
    private static final List<TrackInfo> queue = new ArrayList<>();
    private static int queueIndex = -1;
    private static YandexClient.Wave wave; // не null — играет волна
    private static List<String> waveSeeds = List.of();
    private static volatile String queueLabel = "";
    private static volatile Mp3StreamPlayer player;
    private static volatile TrackInfo yandexTrack;

    // Spotify: синхронизация с приложением
    private static ScheduledFuture<?> spotifyPoll;
    private static volatile SpotifyClient.NowPlaying spotifyNow;

    // Захват звука для войса
    private static CaptureSource capture;

    // Текст
    private static volatile TrackInfo lyricsFor;
    private static volatile Lyrics lyrics;
    private static volatile boolean lyricsLoading;
    private static volatile String manualText;
    private static volatile long manualTextUntil;

    private MusicManager() {
    }

    // ------------------------------------------------------------------ состояние

    public static Mode mode() {
        return mode;
    }

    public static TrackInfo currentTrack() {
        return switch (mode) {
            case YANDEX -> yandexTrack;
            case SPOTIFY -> spotifyNow == null ? null : spotifyNow.track();
            case SYSTEM -> SystemMediaSource.now() == null ? null : SystemMediaSource.now().track();
            default -> null;
        };
    }

    /** Из какого приложения играет музыка в режиме «С компьютера» */
    public static String systemApp() {
        SystemMediaSource.NowPlaying np = SystemMediaSource.now();
        return mode == Mode.SYSTEM && np != null ? np.app() : null;
    }

    public static boolean isPlaying() {
        return switch (mode) {
            case YANDEX -> player != null && !player.isPaused();
            case SPOTIFY -> spotifyNow != null && spotifyNow.playing();
            case SYSTEM -> SystemMediaSource.now() != null && SystemMediaSource.now().playing();
            default -> false;
        };
    }

    public static long positionMs() {
        return switch (mode) {
            case YANDEX -> player == null ? 0 : player.positionMs();
            case SPOTIFY -> {
                SpotifyClient.NowPlaying np = spotifyNow;
                if (np == null) yield 0;
                long p = np.progressMs() + (np.playing() ? System.currentTimeMillis() - np.fetchedAt() : 0);
                yield Math.min(p, np.track().durationMs());
            }
            case SYSTEM -> SystemMediaSource.now() == null ? 0 : SystemMediaSource.now().currentPosition();
            default -> 0;
        };
    }

    public static Lyrics lyrics() {
        TrackInfo t = currentTrack();
        return t != null && lyricsFor != null && t.key().equals(lyricsFor.key()) ? lyrics : null;
    }

    public static boolean lyricsLoading() {
        return lyricsLoading;
    }

    public static String manualText() {
        if (manualText != null && manualTextUntil > 0 && System.currentTimeMillis() > manualTextUntil) manualText = null;
        return manualText;
    }

    public static void setManualText(String text, int seconds) {
        manualText = text == null || text.isBlank() ? null : text;
        manualTextUntil = seconds > 0 ? System.currentTimeMillis() + seconds * 1000L : 0;
    }

    public static int queueSize() {
        return queue.size();
    }

    public static int queueIndex() {
        return queueIndex;
    }

    public static List<TrackInfo> queueView() {
        return List.copyOf(queue);
    }

    /** Громкость локального воспроизведения с учётом ползунков Minecraft */
    public static double effectiveVolume() {
        Minecraft mc = Minecraft.getInstance();
        float master = mc.options.getSoundSourceVolume(SoundSource.MASTER);
        float records = mc.options.getSoundSourceVolume(SoundSource.RECORDS);
        return MusicConfig.get().volume * master * records;
    }

    // ------------------------------------------------------------------ тик (главный поток)

    private static long lastLoopbackCheck = 0;

    /** Звук приложения на ПК → войс-чат (режимы «С компьютера» и Spotify) */
    private static void updateLoopback() {
        long now = System.currentTimeMillis();
        if (now - lastLoopbackCheck < 2000) return;
        lastLoopbackCheck = now;
        boolean voice = MusicConfig.get().voiceEnabled && !isCapturing();
        if (voice && mode == Mode.SYSTEM && SystemMediaSource.now() != null) {
            SystemMediaSource.NowPlaying np = SystemMediaSource.now();
            EXEC.execute(() -> AppLoopbackCapture.ensure(np.appId(), np.app()));
        } else if (voice && mode == Mode.SPOTIFY) {
            EXEC.execute(() -> AppLoopbackCapture.ensure("Spotify.exe", "Spotify"));
        } else if (AppLoopbackCapture.isRunning()) {
            AppLoopbackCapture.stop();
        }
    }

    public static void tick() {
        updateLoopback();
        TrackInfo t = currentTrack();
        if (t != null && (lyricsFor == null || !t.key().equals(lyricsFor.key()))) {
            lyricsFor = t;
            lyrics = null;
            lyricsLoading = true;
            LyricsService.get(t).whenComplete((l, err) -> {
                if (lyricsFor != null && lyricsFor.key().equals(t.key())) {
                    lyrics = l;
                    lyricsLoading = false;
                }
            });
        }
    }

    public static void reloadLyrics() {
        TrackInfo t = currentTrack();
        LyricsService.invalidate(t);
        lyricsFor = null;
    }

    // ------------------------------------------------------------------ Яндекс Музыка

    public static void yandexSearchAndPlay(String query) {
        async("Ищу «" + query + "» в Яндекс Музыке...", () -> {
            List<TrackInfo> found = YandexClient.search(query);
            if (found.isEmpty()) throw new IllegalStateException("Ничего не найдено");
            onMain(() -> playQueue(found.subList(0, 1), 0, "Поиск"));
        });
    }

    public static void yandexLiked() {
        async("Загружаю «Мне нравится»...", () -> {
            List<TrackInfo> liked = YandexClient.likedTracks(200);
            if (liked.isEmpty()) throw new IllegalStateException("Список «Мне нравится» пуст");
            onMain(() -> playQueue(liked, 0, "Мне нравится"));
        });
    }

    public static void yandexWave() {
        yandexWave(List.of(YandexClient.MY_WAVE), "Моя волна");
    }

    /** Волна по треку */
    public static void yandexTrackWave(TrackInfo t) {
        yandexWave(List.of("track:" + t.id().split(":")[0]), "Волна по треку «" + t.title() + "»");
    }

    /** Волна по плейлисту (сиды — треки из плейлиста) */
    public static void yandexPlaylistWave(PlaylistInfo p, List<TrackInfo> tracks) {
        if (tracks.isEmpty()) {
            error("Плейлист пустой");
            return;
        }
        yandexWave(YandexClient.playlistSeeds(tracks), "Волна по плейлисту «" + p.title() + "»");
    }

    public static void yandexWave(List<String> seeds, String label) {
        async("Запускаю: " + label + "...", () -> {
            YandexClient.Wave w = YandexClient.waveStart(seeds);
            if (w.tracks().isEmpty()) throw new IllegalStateException("Волна пустая");
            onMain(() -> {
                playQueue(w.tracks(), 0, label);
                wave = w;
                waveSeeds = seeds;
            });
        });
    }

    /** Включить плейлист Яндекса с выбранного трека */
    public static void playYandexPlaylist(PlaylistInfo p, List<TrackInfo> tracks, int start) {
        playQueue(tracks, start, p.title());
    }

    public static void playQueue(List<TrackInfo> tracks, int start, String label) {
        stopSpotifySync();
        leaveSystem();
        queue.clear();
        queue.addAll(tracks);
        wave = null;
        waveSeeds = List.of();
        queueLabel = label == null ? "" : label;
        mode = Mode.YANDEX;
        playIndex(start);
    }

    public static String queueLabel() {
        return mode == Mode.YANDEX ? queueLabel : "";
    }

    private static void playIndex(int idx) {
        stopPlayer();
        if (idx < 0 || idx >= queue.size()) {
            yandexTrack = null;
            queueIndex = -1;
            return;
        }
        queueIndex = idx;
        TrackInfo t = queue.get(idx);
        yandexTrack = t;
        final int myIndex = idx;
        CompletableFuture.supplyAsync(() -> {
            try {
                return YandexClient.streamUrl(t);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }, EXEC).whenComplete((url, err) -> onMain(() -> {
            if (queueIndex != myIndex || mode != Mode.YANDEX) return;
            if (err != null) {
                error("Не удалось получить поток: " + rootMessage(err));
                return;
            }
            Mp3StreamPlayer p = new Mp3StreamPlayer(url, MusicManager::effectiveVolume,
                    () -> onMain(() -> {
                        if (queueIndex == myIndex && mode == Mode.YANDEX) next();
                    }));
            player = p;
            p.start();
            nowPlayingMessage(t);
        }));
    }

    private static void stopPlayer() {
        Mp3StreamPlayer p = player;
        player = null;
        if (p != null) p.stop();
        AudioBus.clear();
    }

    // ------------------------------------------------------------------ Spotify

    public static void spotifyConnect() {
        leaveSystem();
        stopPlayer();
        queue.clear();
        queueIndex = -1;
        yandexTrack = null;
        mode = Mode.SPOTIFY;
        if (spotifyPoll == null) {
            spotifyPoll = EXEC.scheduleWithFixedDelay(MusicManager::pollSpotify, 0, 1500, TimeUnit.MILLISECONDS);
        }
        if (spotifyPoll == null || spotifyNow == null) {
            info("Spotify: синхронизация включена — мод показывает то, что играет в приложении Spotify.");
        }
    }

    // ------------------------------------------------------------------ «С компьютера»

    /** Подхватывать музыку из любого плеера Windows (без аккаунтов) */
    public static void systemConnect() {
        stopPlayer();
        stopSpotifySync();
        queue.clear();
        queueIndex = -1;
        yandexTrack = null;
        try {
            SystemMediaSource.start();
            mode = Mode.SYSTEM;
            MusicConfig.get().systemMode = true;
            MusicConfig.save();
            info("Подхватываю музыку с компьютера: Spotify, Яндекс Музыка, браузер — что угодно. Аккаунт не нужен.");
        } catch (Exception e) {
            error("Не удалось включить: " + rootMessage(e));
        }
    }

    public static void systemDisconnect() {
        leaveSystem();
        if (mode == Mode.SYSTEM) mode = Mode.NONE;
    }

    private static void leaveSystem() {
        if (SystemMediaSource.isRunning()) SystemMediaSource.stop();
        if (MusicConfig.get().systemMode) {
            MusicConfig.get().systemMode = false;
            MusicConfig.save();
        }
        if (mode == Mode.SYSTEM) mode = Mode.NONE;
    }

    private static void stopSpotifySync() {
        if (spotifyPoll != null) {
            spotifyPoll.cancel(false);
            spotifyPoll = null;
        }
        spotifyNow = null;
    }

    private static String lastSpotifyError;

    private static volatile long spotifyPauseUntil = 0;

    private static void pollSpotify() {
        if (System.currentTimeMillis() < spotifyPauseUntil) return;
        try {
            SpotifyClient.NowPlaying np = SpotifyClient.currentlyPlaying();
            SpotifyClient.NowPlaying prev = spotifyNow;
            spotifyNow = np;
            lastSpotifyError = null;
            if (np != null && (prev == null || !prev.track().key().equals(np.track().key()))) {
                onMain(() -> nowPlayingMessage(np.track()));
            }
        } catch (Exception e) {
            String msg = rootMessage(e);
            // при отказе по Premium не долбим API каждые 1.5с
            if (msg.equals(SpotifyClient.PREMIUM_MSG)) spotifyPauseUntil = System.currentTimeMillis() + 60_000;
            if (!msg.equals(lastSpotifyError)) {
                lastSpotifyError = msg;
                error("Spotify: " + msg);
            }
        }
    }

    public static void playSpotifyPlaylist(PlaylistInfo p, List<TrackInfo> tracks, int start, boolean shuffle) {
        async(null, () -> {
            SpotifyClient.playPlaylist(p, tracks, start, shuffle);
            Thread.sleep(500);
            onMain(() -> {
                if (mode != Mode.SPOTIFY) spotifyConnect();
            });
            pollSpotify();
        });
    }

    public static void playSpotifyTrack(TrackInfo t) {
        async(null, () -> {
            SpotifyClient.playTrack(t);
            Thread.sleep(500);
            onMain(() -> {
                if (mode != Mode.SPOTIFY) spotifyConnect();
            });
            pollSpotify();
        });
    }

    public static void spotifySearchAndPlay(String query) {
        async("Ищу «" + query + "» в Spotify...", () -> {
            List<TrackInfo> found = SpotifyClient.search(query);
            if (found.isEmpty()) throw new IllegalStateException("Ничего не найдено");
            SpotifyClient.playTrack(found.get(0));
            onMain(() -> {
                if (mode != Mode.SPOTIFY) spotifyConnect();
            });
        });
    }

    // ------------------------------------------------------------------ общее управление

    public static void togglePause() {
        switch (mode) {
            case YANDEX -> {
                Mp3StreamPlayer p = player;
                if (p != null) {
                    p.setPaused(!p.isPaused());
                    if (p.isPaused()) AudioBus.clear();
                }
            }
            case SPOTIFY -> {
                boolean playing = isPlaying();
                async(null, () -> {
                    if (playing) SpotifyClient.pause();
                    else SpotifyClient.resume();
                    pollSpotify();
                });
            }
            case SYSTEM -> SystemMediaSource.command("toggle");
            default -> info("Ничего не играет. /music help");
        }
    }

    public static void next() {
        switch (mode) {
            case YANDEX -> {
                if (queueIndex + 1 < queue.size()) {
                    playIndex(queueIndex + 1);
                } else if (wave != null) {
                    YandexClient.Wave w = wave;
                    List<String> seeds = waveSeeds;
                    List<TrackInfo> played = List.copyOf(queue);
                    async(null, () -> {
                        List<TrackInfo> more = YandexClient.waveNext(w, seeds, played);
                        if (more.isEmpty()) throw new IllegalStateException("Волна закончилась");
                        onMain(() -> {
                            queue.addAll(more);
                            playIndex(queueIndex + 1);
                        });
                    });
                } else {
                    stopPlayer();
                    yandexTrack = null;
                    info("Очередь закончилась");
                }
            }
            case SPOTIFY -> async(null, () -> {
                SpotifyClient.next();
                Thread.sleep(400);
                pollSpotify();
            });
            case SYSTEM -> SystemMediaSource.command("next");
            default -> {
            }
        }
    }

    public static void previous() {
        switch (mode) {
            case YANDEX -> {
                if (player != null && player.positionMs() > 5000) playIndex(queueIndex);
                else playIndex(Math.max(0, queueIndex - 1));
            }
            case SPOTIFY -> async(null, () -> {
                SpotifyClient.previous();
                Thread.sleep(400);
                pollSpotify();
            });
            case SYSTEM -> SystemMediaSource.command("prev");
            default -> {
            }
        }
    }

    public static void stop() {
        if (mode == Mode.SYSTEM) {
            leaveSystem();
            return;
        }
        stopPlayer();
        stopSpotifySync();
        queue.clear();
        queueIndex = -1;
        yandexTrack = null;
        wave = null;
        queueLabel = "";
        mode = Mode.NONE;
    }

    // ------------------------------------------------------------------ захват звука для войса

    public static void startCapture(String device) {
        stopCapture();
        try {
            CaptureSource c = new CaptureSource(device);
            c.start();
            capture = c;
            MusicConfig.get().captureDevice = device;
            MusicConfig.save();
            info("Захват звука включён: " + device);
        } catch (Exception e) {
            error("Не удалось включить захват: " + rootMessage(e));
        }
    }

    public static void stopCapture() {
        if (capture != null) {
            capture.stop();
            capture = null;
        }
    }

    public static boolean isCapturing() {
        return capture != null && capture.isRunning();
    }

    public static void shutdown() {
        AppLoopbackCapture.stop();
        if (SystemMediaSource.isRunning()) SystemMediaSource.stop();
        stopPlayer();
        stopCapture();
    }

    // ------------------------------------------------------------------ утилиты

    @FunctionalInterface
    public interface Task {
        void run() throws Exception;
    }

    public static void async(String startMessage, Task task) {
        if (startMessage != null) info(startMessage);
        EXEC.execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                ModMusic.LOGGER.warn("ModMusic task failed", e);
                error(rootMessage(e));
            }
        });
    }

    public static void onMain(Runnable r) {
        Minecraft.getInstance().execute(r);
    }

    private static void nowPlayingMessage(TrackInfo t) {
        MutableComponent c = Component.literal("♪ ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(t.display()).withStyle(ChatFormatting.WHITE));
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(c, true);
    }

    public static void info(String msg) {
        send(Component.literal("[ModMusic] ").withStyle(ChatFormatting.DARK_AQUA)
                .append(Component.literal(msg).withStyle(ChatFormatting.GRAY)));
    }

    public static void error(String msg) {
        send(Component.literal("[ModMusic] ").withStyle(ChatFormatting.DARK_AQUA)
                .append(Component.literal(msg).withStyle(ChatFormatting.RED)));
    }

    public static void send(Component c) {
        onMain(() -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) mc.player.displayClientMessage(c, false);
            else ModMusic.LOGGER.info(c.getString());
        });
    }

    public static String rootMessage(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }

    public static void runLater(Runnable r, long ms) {
        EXEC.schedule(() -> onMain(r), ms, TimeUnit.MILLISECONDS);
    }
}
