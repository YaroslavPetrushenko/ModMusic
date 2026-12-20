package com.modmusic.client;

import com.modmusic.audio.CaptureSource;
import com.modmusic.config.MusicConfig;
import com.modmusic.lyrics.LyricsService;
import com.modmusic.player.MusicManager;
import com.modmusic.player.PlaylistInfo;
import com.modmusic.player.TrackInfo;
import com.modmusic.service.spotify.SpotifyAuth;
import com.modmusic.service.spotify.SpotifyClient;
import com.modmusic.service.system.SystemMediaSource;
import com.modmusic.service.yandex.YandexClient;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Меню мода (клавиша M).
 * Вкладки: Яндекс Музыка / Spotify / Настройки. Если сервис не подключён — показывается только
 * подключение; после подключения — поиск, плейлисты, треки и волны.
 * Вёрстка считается от размера экрана, поэтому работает при любом масштабе интерфейса.
 */
public class MusicScreen extends Screen {
    private enum Tab {PC, YANDEX, SPOTIFY, SETTINGS}

    private enum View {ROOT, PLAYLIST, SEARCH}

    /** Состояние вкладки сервиса — сохраняется между открытиями меню */
    private static final class ServiceState {
        View view = View.ROOT;
        List<PlaylistInfo> playlists;
        boolean playlistsLoading;
        String playlistsError;
        PlaylistInfo playlist;
        List<TrackInfo> tracks;
        boolean tracksLoading;
        String tracksError;
        String query = "";
    }

    private static Tab tab = null;
    private static final ServiceState YA = new ServiceState();
    private static final ServiceState SP = new ServiceState();

    private int left, contentW, listTop, listBottom;
    private EditBox searchBox;
    private EditBox inputBox;
    private MusicList list;
    private Button playPause;
    private String lastTrackKey = "";

    public MusicScreen() {
        super(Component.literal("ModMusic"));
    }

    public static void open() {
        Minecraft.getInstance().setScreen(new MusicScreen());
    }

    private ServiceState state() {
        return tab == Tab.SPOTIFY ? SP : YA;
    }

    private boolean connected() {
        return tab == Tab.SPOTIFY ? SpotifyAuth.isLoggedIn() : YandexClient.isLoggedIn();
    }

    // =================================================================== layout

    @Override
    protected void init() {
        if (tab == null) {
            tab = YandexClient.isLoggedIn() ? Tab.YANDEX
                    : SpotifyAuth.isLoggedIn() && !SpotifyAuth.needsRelogin() ? Tab.SPOTIFY : Tab.PC;
        }
        contentW = Math.min(width - 16, 440);
        left = (width - contentW) / 2;
        listTop = 0;
        list = null;
        searchBox = null;
        inputBox = null;

        // ---- вкладки
        int tabW = (contentW - 6) / 4;
        addTab(Tab.PC, "С компьютера", left, tabW, "Без аккаунта: музыка из любого плеера на ПК");
        addTab(Tab.YANDEX, "Яндекс Музыка", left + tabW + 2, tabW, "Играть Яндекс Музыку прямо в игре");
        addTab(Tab.SPOTIFY, "Spotify", left + 2 * (tabW + 2), tabW, "Плейлисты и поиск Spotify (нужен Premium)");
        addTab(Tab.SETTINGS, "Настройки", left + 3 * (tabW + 2), contentW - 3 * (tabW + 2), null);

        // ---- нижняя панель плеера
        int by = height - 24;
        addRenderableWidget(Button.builder(Component.literal("◀ Пред."), b -> MusicManager.previous())
                .bounds(left, by, 50, 20).tooltip(Tooltip.create(Component.literal("Предыдущий трек"))).build());
        playPause = addRenderableWidget(Button.builder(Component.literal(""), b -> MusicManager.togglePause())
                .bounds(left + 52, by, 62, 20).build());
        addRenderableWidget(Button.builder(Component.literal("След. ▶"), b -> MusicManager.next())
                .bounds(left + 116, by, 50, 20).tooltip(Tooltip.create(Component.literal("Следующий трек"))).build());
        updatePlayPause();

        switch (tab) {
            case SETTINGS -> initSettings();
            case PC -> initPc();
            default -> {
                if (connected()) initService();
                else initConnect();
            }
        }
    }

    private void addTab(Tab t, String name, int x, int w, String hint) {
        Button.Builder bb = Button.builder(Component.literal(tab == t ? "§n" + name : name), btn -> {
            tab = t;
            rebuildWidgets();
        }).bounds(x, 6, w, 20);
        if (hint != null) bb.tooltip(Tooltip.create(Component.literal(hint)));
        Button b = addRenderableWidget(bb.build());
        b.active = tab != t;
    }

    // ------------------------------------------------------------------- подключение

    private void initConnect() {
        int y = 34 + 9 * 4 + 8; // под текстом инструкции (рисуется в render)
        int bw = Math.min(contentW, 300);
        int bx = (width - bw) / 2;
        if (tab == Tab.YANDEX) {
            addRenderableWidget(Button.builder(Component.literal("1. Войти через браузер"),
                    b -> Util.getPlatform().openUri(YandexClient.oauthUrl())).bounds(bx, y, bw, 20).build());
            y += 24;
            inputBox = new EditBox(font, bx, y, bw - 84, 20, Component.literal("Токен"));
            inputBox.setMaxLength(4000);
            inputBox.setHint(Component.literal("2. Вставьте адрес страницы (Ctrl+V)"));
            addRenderableWidget(inputBox);
            addRenderableWidget(Button.builder(Component.literal("Подключить"), b -> {
                if (inputBox.getValue().isBlank()) return;
                YandexClient.setToken(inputBox.getValue());
                inputBox.setValue("");
                MusicManager.async(null, () -> {
                    String login = YandexClient.account();
                    MusicManager.info("Яндекс Музыка подключена: " + login);
                    MusicManager.onMain(this::refreshIfOpen);
                });
                rebuildWidgets();
            }).bounds(bx + bw - 80, y, 80, 20).build());
            y += 30;
            addRenderableWidget(pcShortcut(bx, y, bw, "Без аккаунта: взять музыку из приложения на ПК"));
        } else {
            int half = (bw - 4) / 2;
            addRenderableWidget(Button.builder(Component.literal("1. Сайт Spotify"),
                            b -> Util.getPlatform().openUri("https://developer.spotify.com/dashboard"))
                    .bounds(bx, y, half, 20)
                    .tooltip(Tooltip.create(Component.literal("Create app → Web API. Redirect URI: " + SpotifyAuth.redirectUri())))
                    .build());
            addRenderableWidget(Button.builder(Component.literal("Копировать Redirect URI"), b -> {
                minecraft.keyboardHandler.setClipboard(SpotifyAuth.redirectUri());
                b.setMessage(Component.literal("Скопировано ✔"));
            }).bounds(bx + half + 4, y, bw - half - 4, 20).build());
            y += 24;
            inputBox = new EditBox(font, bx, y, bw - 84, 20, Component.literal("Client ID"));
            inputBox.setMaxLength(4000);
            inputBox.setValue(MusicConfig.get().spotifyClientId);
            inputBox.setHint(Component.literal("2. Client ID приложения"));
            addRenderableWidget(inputBox);
            addRenderableWidget(Button.builder(Component.literal("3. Войти"), b -> {
                String v = inputBox.getValue().trim();
                if (v.contains("code=") || v.contains("error=")) {
                    // запасной путь: вставлен адрес из браузера после входа
                    MusicCommands.spotifyFinishWithUrl(v);
                    inputBox.setValue(MusicConfig.get().spotifyClientId);
                    return;
                }
                MusicConfig.get().spotifyClientId = v;
                MusicConfig.save();
                MusicCommands.spotifyLogin();
            }).bounds(bx + bw - 80, y, 80, 20)
                    .tooltip(Tooltip.create(Component.literal("Если после входа браузер показал ошибку — скопируйте адрес "
                            + "из адресной строки (127.0.0.1:8888/callback?code=...), вставьте в это поле и нажмите ещё раз.")))
                    .build());
            y += 30;
            addRenderableWidget(pcShortcut(bx, y, bw, "Нет Premium? Взять Spotify с ПК (бесплатно)"));
        }
    }

    private Button pcShortcut(int x, int y, int w, String text) {
        return Button.builder(Component.literal("§e" + text), b -> {
            MusicManager.systemConnect();
            tab = Tab.PC;
            rebuildWidgets();
        }).bounds(x, y, w, 20).tooltip(Tooltip.create(Component.literal(
                "Включите музыку в Spotify, Яндекс Музыке или браузере на этом компьютере — мод подхватит её сам. Аккаунт и подписка не нужны."))).build();
    }

    // ------------------------------------------------------------------- «С компьютера»

    private static final int PC_BUTTON_Y = 34 + 10 * 3 + 6;

    private void initPc() {
        MusicConfig cfg = MusicConfig.get();
        int bw = Math.min(contentW, 300);
        int bx = (width - bw) / 2;
        int y = PC_BUTTON_Y;
        boolean on = MusicManager.mode() == MusicManager.Mode.SYSTEM;
        addRenderableWidget(Button.builder(Component.literal(on ? "■ Перестать подхватывать" : "§a▶ Подхватывать музыку с ПК"), b -> {
            if (MusicManager.mode() == MusicManager.Mode.SYSTEM) MusicManager.systemDisconnect();
            else MusicManager.systemConnect();
            rebuildWidgets();
        }).bounds(bx, y, bw, 20).build());
        y += 24 + 22; // место под строку статуса (рисуется в render)
        addRenderableWidget(toggle(bx, y, bw, "Музыка в войс-чат", "Друзья слышат музыку отдельным звуком от вашего персонажа. "
                        + "Микрофон не используется. Нужен Simple Voice Chat и ModMusic на сервере.",
                () -> cfg.voiceEnabled, MusicCommands::voiceToggle));
    }

    private static void cycleCapture() {
        List<String> devices = CaptureSource.listDevices();
        String cur = MusicManager.isCapturing() ? MusicConfig.get().captureDevice : null;
        int idx = cur == null ? -1 : devices.indexOf(cur);
        if (idx + 1 < devices.size()) MusicManager.startCapture(devices.get(idx + 1));
        else MusicManager.stopCapture();
    }

    // ------------------------------------------------------------------- сервис подключён

    private void initService() {
        ServiceState st = state();
        boolean ya = tab == Tab.YANDEX;
        int y = 32;

        // строка поиска
        searchBox = new EditBox(font, left, y, contentW - 64, 20, Component.literal("Поиск"));
        searchBox.setMaxLength(200);
        searchBox.setValue(st.query);
        searchBox.setHint(Component.literal("Найти трек или исполнителя..."));
        searchBox.setResponder(v -> st.query = v);
        addRenderableWidget(searchBox);
        addRenderableWidget(Button.builder(Component.literal("Найти"), b -> doSearch()).bounds(left + contentW - 60, y, 60, 20).build());
        y += 24;

        // строка навигации
        int right = left + contentW;
        if (st.view == View.ROOT) {
            Button out = addRenderableWidget(Button.builder(Component.literal("Выйти"), b -> {
                if (ya) YandexClient.logout();
                else {
                    SpotifyAuth.logout();
                    MusicManager.stop();
                }
                st.playlists = null;
                st.view = View.ROOT;
                rebuildWidgets();
            }).bounds(right - 50, y, 50, 20).tooltip(Tooltip.create(Component.literal("Отключить аккаунт"))).build());
            if (ya) {
                addRenderableWidget(Button.builder(Component.literal("≈ Моя волна"), b -> MusicManager.yandexWave())
                        .bounds(right - 50 - 4 - 84, y, 84, 20)
                        .tooltip(Tooltip.create(Component.literal("Бесконечный поток под ваш вкус"))).build());
            } else if (SpotifyAuth.needsRelogin()) {
                addRenderableWidget(Button.builder(Component.literal("Переподключить"), b -> MusicCommands.spotifyLogin())
                        .bounds(right - 50 - 4 - 96, y, 96, 20)
                        .tooltip(Tooltip.create(Component.literal("Нужно, чтобы мод видел ваши плейлисты"))).build());
            }
            out.active = true;
        } else {
            addRenderableWidget(Button.builder(Component.literal("← Назад"), b -> {
                st.view = View.ROOT;
                rebuildWidgets();
            }).bounds(left, y, 56, 20).build());
            if (st.view == View.PLAYLIST && st.tracks != null && !st.tracks.isEmpty()) {
                PlaylistInfo p = st.playlist;
                List<TrackInfo> tracks = st.tracks;
                if (ya) {
                    addRenderableWidget(Button.builder(Component.literal("≈ Волна"), b -> MusicManager.yandexPlaylistWave(p, tracks))
                            .bounds(right - 60, y, 60, 20)
                            .tooltip(Tooltip.create(Component.literal("Бесконечная волна по мотивам этого плейлиста"))).build());
                    addRenderableWidget(Button.builder(Component.literal("Перемешать"), b -> {
                        List<TrackInfo> sh = new ArrayList<>(tracks);
                        java.util.Collections.shuffle(sh);
                        MusicManager.playQueue(sh, 0, p.title());
                    }).bounds(right - 60 - 4 - 70, y, 70, 20).build());
                    addRenderableWidget(Button.builder(Component.literal("▶ Играть"), b -> MusicManager.playYandexPlaylist(p, tracks, 0))
                            .bounds(right - 60 - 4 - 70 - 4 - 60, y, 60, 20).build());
                } else {
                    addRenderableWidget(Button.builder(Component.literal("Перемешать"), b -> MusicManager.playSpotifyPlaylist(p, tracks, 0, true))
                            .bounds(right - 70, y, 70, 20).build());
                    addRenderableWidget(Button.builder(Component.literal("▶ Играть"), b -> MusicManager.playSpotifyPlaylist(p, tracks, 0, false))
                            .bounds(right - 70 - 4 - 60, y, 60, 20).build());
                }
            }
        }
        y += 24;

        listTop = y;
        listBottom = height - 30;
        list = new MusicList(minecraft, left, listTop, contentW, Math.max(20, listBottom - listTop));
        addRenderableWidget(list);
        fillList();

        if (st.view == View.ROOT && st.playlists == null && !st.playlistsLoading && st.playlistsError == null) loadPlaylists();
    }

    private void fillList() {
        if (list == null) return;
        ServiceState st = state();
        boolean ya = tab == Tab.YANDEX;
        List<MusicList.Row> rows = new ArrayList<>();
        switch (st.view) {
            case ROOT -> {
                if (st.playlistsLoading) rows.add(MusicList.Row.info("Загрузка плейлистов..."));
                else if (st.playlistsError != null) {
                    for (String part : wrap(st.playlistsError)) rows.add(MusicList.Row.info("§c" + part));
                    rows.add(MusicList.Row.of("↻", "Повторить", "", this::loadPlaylists));
                    if (!ya) {
                        rows.add(MusicList.Row.of("→", "§eНет Premium? Взять Spotify с ПК (бесплатно)", "", () -> {
                            MusicManager.systemConnect();
                            tab = Tab.PC;
                            rebuildWidgets();
                        }));
                    }
                } else if (st.playlists != null) {
                    for (PlaylistInfo p : st.playlists) {
                        rows.add(MusicList.Row.of(p.isLiked() ? "♥" : "♫", p.title(),
                                p.count() >= 0 ? p.count() + " тр." : "", () -> openPlaylist(p)));
                    }
                    if (st.playlists.size() <= 1) rows.add(MusicList.Row.info("Других плейлистов нет"));
                }
            }
            case PLAYLIST, SEARCH -> {
                if (st.tracksLoading) rows.add(MusicList.Row.info("Загрузка..."));
                else if (st.tracksError != null) {
                    for (String part : wrap(st.tracksError)) rows.add(MusicList.Row.info("§c" + part));
                }
                else if (st.tracks != null) {
                    if (st.tracks.isEmpty()) rows.add(MusicList.Row.info("Ничего не найдено"));
                    TrackInfo cur = MusicManager.currentTrack();
                    for (int i = 0; i < st.tracks.size(); i++) {
                        TrackInfo t = st.tracks.get(i);
                        final int idx = i;
                        boolean playing = cur != null && cur.key().equals(t.key());
                        Runnable play = () -> playFrom(idx);
                        rows.add(new MusicList.Row(playing ? "▶" : String.valueOf(i + 1), t.display(),
                                MusicHud.fmt(t.durationMs()), playing ? 0xFF55FFFF : 0xFFFFFFFF, play,
                                ya ? "Волна" : null, "Волна по этому треку",
                                ya ? () -> MusicManager.yandexTrackWave(t) : null));
                    }
                }
            }
        }
        list.setRows(rows);
    }

    /** Разбивает длинный текст ошибки на строки по ширине списка */
    private List<String> wrap(String text) {
        List<String> out = new ArrayList<>();
        int maxW = Math.max(60, contentW - 24);
        for (var seq : font.split(Component.literal(text), maxW)) {
            StringBuilder sb = new StringBuilder();
            seq.accept((i, style, cp) -> {
                sb.appendCodePoint(cp);
                return true;
            });
            out.add(sb.toString());
        }
        return out;
    }

    /** Перерисовать меню, если оно открыто (например, после входа) */
    public static void refreshOpen() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof MusicScreen s) {
            SP.playlistsError = null;
            YA.playlistsError = null;
            s.rebuildWidgets();
        }
    }

    private void playFrom(int idx) {
        ServiceState st = state();
        if (st.tracks == null) return;
        if (tab == Tab.YANDEX) {
            if (st.view == View.PLAYLIST) MusicManager.playYandexPlaylist(st.playlist, st.tracks, idx);
            else MusicManager.playQueue(st.tracks, idx, "Поиск: " + st.query);
        } else {
            if (st.view == View.PLAYLIST) MusicManager.playSpotifyPlaylist(st.playlist, st.tracks, idx, false);
            else MusicManager.playSpotifyTrack(st.tracks.get(idx));
        }
    }

    // ------------------------------------------------------------------- загрузка данных

    private void loadPlaylists() {
        ServiceState st = state();
        boolean ya = tab == Tab.YANDEX;
        st.playlistsLoading = true;
        st.playlistsError = null;
        fillList();
        CompletableFuture.supplyAsync(() -> {
            try {
                return ya ? YandexClient.playlists() : SpotifyClient.playlists();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).whenComplete((res, err) -> MusicManager.onMain(() -> {
            st.playlistsLoading = false;
            if (err != null) st.playlistsError = MusicManager.rootMessage(err);
            else st.playlists = res;
            refreshIfOpen();
        }));
    }

    private void openPlaylist(PlaylistInfo p) {
        ServiceState st = state();
        boolean ya = tab == Tab.YANDEX;
        st.view = View.PLAYLIST;
        st.playlist = p;
        loadTracks(st, () -> ya ? YandexClient.playlistTracks(p) : SpotifyClient.playlistTracks(p));
    }

    private void doSearch() {
        if (searchBox == null) return;
        String q = searchBox.getValue().trim();
        if (q.isEmpty()) return;
        ServiceState st = state();
        boolean ya = tab == Tab.YANDEX;
        st.view = View.SEARCH;
        st.query = q;
        st.playlist = null;
        loadTracks(st, () -> ya ? YandexClient.search(q) : SpotifyClient.search(q));
    }

    @FunctionalInterface
    private interface Loader {
        List<TrackInfo> load() throws Exception;
    }

    private void loadTracks(ServiceState st, Loader loader) {
        st.tracks = null;
        st.tracksError = null;
        st.tracksLoading = true;
        rebuildWidgets();
        CompletableFuture.supplyAsync(() -> {
            try {
                return loader.load();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).whenComplete((res, err) -> MusicManager.onMain(() -> {
            st.tracksLoading = false;
            if (err != null) st.tracksError = MusicManager.rootMessage(err);
            else st.tracks = res;
            refreshIfOpen();
        }));
    }

    private void refreshIfOpen() {
        if (minecraft != null && minecraft.screen == this) rebuildWidgets();
    }

    // ------------------------------------------------------------------- настройки

    private void initSettings() {
        MusicConfig cfg = MusicConfig.get();
        int colW = (contentW - 6) / 2;
        int x1 = left, x2 = left + colW + 6;
        int y = 34;
        int step = 24;

        addRenderableWidget(new Slider(x1, y, colW, "Громкость", () -> cfg.volume, v -> cfg.volume = v, 1f));
        addRenderableWidget(new Slider(x2, y, colW, "Громкость в войсе", () -> cfg.voiceVolume, v -> cfg.voiceVolume = v, 2f));
        y += step;

        addRenderableWidget(toggle(x1, y, colW, "Караоке-текст", "Текст песни на экране",
                () -> cfg.karaokeEnabled, v -> cfg.karaokeEnabled = v));
        addRenderableWidget(toggle(x2, y, colW, "Мини-плеер", "Название трека в углу экрана",
                () -> cfg.hudEnabled, v -> cfg.hudEnabled = v));
        y += step;

        addRenderableWidget(toggle(x1, y, colW, "Музыка в войс-чат", "Другие игроки слышат музыку через Simple Voice Chat",
                () -> cfg.voiceEnabled, MusicCommands::voiceToggle));
        addRenderableWidget(cycle(x2, y, colW, () -> "Текст: " + new String[]{"снизу", "сверху", "по центру"}[cfg.karaokePosition],
                () -> cfg.karaokePosition = (cfg.karaokePosition + 1) % 3));
        y += step;

        int[] scales = {75, 100, 125, 150, 200};
        addRenderableWidget(cycle(x1, y, colW, () -> "Размер текста: " + Math.round(cfg.karaokeScale * 100) + "%", () -> {
            int cur = Math.round(cfg.karaokeScale * 100), next = scales[0];
            for (int i = 0; i < scales.length; i++) if (scales[i] == cur) next = scales[(i + 1) % scales.length];
            cfg.karaokeScale = next / 100f;
        }));
        // сдвиг текста: [-] значение [+]
        Button value = Button.builder(offsetLabel(), b -> {
            cfg.lyricsOffsetMs = 0;
            MusicConfig.save();
            b.setMessage(offsetLabel());
        }).bounds(x2 + 22, y, colW - 44, 20).tooltip(Tooltip.create(Component.literal(
                "Если текст опережает музыку — нажмите «+», отстаёт — «−». Клик по значению сбрасывает."))).build();
        addRenderableWidget(Button.builder(Component.literal("−"), b -> {
            cfg.lyricsOffsetMs -= 250;
            MusicConfig.save();
            value.setMessage(offsetLabel());
        }).bounds(x2, y, 20, 20).build());
        addRenderableWidget(value);
        addRenderableWidget(Button.builder(Component.literal("+"), b -> {
            cfg.lyricsOffsetMs += 250;
            MusicConfig.save();
            value.setMessage(offsetLabel());
        }).bounds(x2 + colW - 20, y, 20, 20).build());
        y += step;

        addRenderableWidget(Button.builder(captureLabel(), b -> {
            cycleCapture();
            b.setMessage(captureLabel());
        }).bounds(x1, y, colW, 20).tooltip(Tooltip.create(Component.literal(
                "Для Spotify: откуда брать звук для войс-чата. Выберите «Стерео микшер» или «CABLE Output». Нажимайте, чтобы перебрать устройства."))).build());
        addRenderableWidget(Button.builder(Component.literal("Папка с текстами"), b ->
                        Util.getPlatform().openFile(LyricsService.lyricsDir().toFile())).bounds(x2, y, colW, 20)
                .tooltip(Tooltip.create(Component.literal("Свои тексты: «Исполнитель - Название.lrc» или .txt"))).build());
    }

    private static Component offsetLabel() {
        int ms = MusicConfig.get().lyricsOffsetMs;
        return Component.literal("Сдвиг текста: " + (ms >= 0 ? "+" : "") + String.format("%.2f", ms / 1000f) + "с");
    }

    private static Component captureLabel() {
        return Component.literal("Захват звука: " + (MusicManager.isCapturing() ? MusicConfig.get().captureDevice : "выкл"));
    }

    // =================================================================== рендер

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);

        if (tab == Tab.PC) {
            int y = 36;
            String[] lines = {"§fЗапустите музыку в любом приложении на этом ПК —",
                    "Spotify (даже бесплатный), Яндекс Музыка, браузер, VLC...",
                    "Мод покажет текст песни и даст управлять плеером. Без аккаунта."};
            for (String l : lines) {
                g.drawCenteredString(font, l, width / 2, y, 0xFFAAAAAA);
                y += 10;
            }
            String status;
            if (MusicManager.mode() != MusicManager.Mode.SYSTEM) status = "§7Выключено";
            else if (SystemMediaSource.lastError() != null && SystemMediaSource.now() == null) status = "§cОшибка: " + SystemMediaSource.lastError();
            else if (MusicManager.currentTrack() == null) status = "§7Жду музыку... включите трек в любом плеере";
            else status = "§a" + MusicManager.systemApp() + ": §f" + MusicManager.currentTrack().display();
            g.drawCenteredString(font, font.plainSubstrByWidth(status, contentW), width / 2, PC_BUTTON_Y + 24 + 7, 0xFFFFFFFF);
            if (MusicConfig.get().voiceEnabled) {
                String vs;
                if (!com.modmusic.compat.VoiceChatCompat.isLoaded()) vs = "§cВойс-чат: Simple Voice Chat не установлен";
                else if (minecraft.getConnection() == null) vs = "§7Войс-чат: зайдите на сервер";
                else if (!com.modmusic.compat.VoiceChatCompat.serverSupports()) vs = "§cВойс-чат: на сервере нет ModMusic";
                else if (com.modmusic.compat.VoiceChatCompat.clientSending())
                    vs = "§aВ войс-чат идёт звук: " + com.modmusic.audio.AppLoopbackCapture.description();
                else vs = "§7Войс-чат: жду звук из плеера...";
                g.drawCenteredString(font, font.plainSubstrByWidth(vs, contentW), width / 2, PC_BUTTON_Y + 24 + 22 + 26, 0xFFFFFFFF);
            }
        } else if (tab != Tab.SETTINGS && !connected()) {
            int y = 36;
            String[] lines = tab == Tab.YANDEX
                    ? new String[]{"§fПодключите Яндекс Музыку", "Нажмите «Войти через браузер» и войдите в аккаунт.",
                    "Затем скопируйте адрес страницы из браузера", "и вставьте его в поле ниже."}
                    : new String[]{"§fПодключите Spotify", "Создайте приложение на сайте Spotify, добавьте в него",
                    "Redirect URI " + SpotifyAuth.redirectUri() + ",", "вставьте Client ID и нажмите «Войти»."};
            if (tab == Tab.SPOTIFY && SpotifyAuth.isLoginPending()) {
                lines = new String[]{"§fЖду подтверждения в браузере...", "Нажмите «Принять» на странице Spotify.",
                        "§eЕсли браузер показал ошибку — скопируйте адрес", "§eиз адресной строки, вставьте в поле и нажмите «Войти»."};
            }
            for (String l : lines) {
                g.drawCenteredString(font, l, width / 2, y, 0xFFAAAAAA);
                y += 10;
            }
        } else if (tab != Tab.SETTINGS) {
            ServiceState st = state();
            String title = switch (st.view) {
                case ROOT -> tab == Tab.YANDEX
                        ? "Аккаунт: " + (YandexClient.knownLogin() != null ? YandexClient.knownLogin() : "Яндекс")
                        : (SpotifyAuth.needsRelogin() ? "§eНужно переподключить" : "Ваши плейлисты");
                case PLAYLIST -> st.playlist != null ? st.playlist.title() : "";
                case SEARCH -> "Поиск: " + st.query;
            };
            int tx = st.view == View.ROOT ? left : left + 62;
            int maxW = Math.max(20, contentW - (tx - left) - (st.view == View.ROOT ? 150 : 200));
            g.drawString(font, font.plainSubstrByWidth(title, maxW), tx, 62, 0xFFFFFFFF);
        }

        // нижняя панель: что играет
        TrackInfo t = MusicManager.currentTrack();
        int tx = left + 172;
        int maxW = left + contentW - tx;
        if (maxW > 30) {
            String line1 = t == null ? "Ничего не играет" : t.display();
            String line2 = t == null ? "" : MusicHud.fmt(MusicManager.positionMs()) + " / " + MusicHud.fmt(t.durationMs())
                    + (MusicManager.queueLabel().isEmpty() ? "" : "  •  " + MusicManager.queueLabel());
            g.drawString(font, font.plainSubstrByWidth(line1, maxW), tx, height - 23, 0xFFFFFFFF);
            g.drawString(font, font.plainSubstrByWidth(line2, maxW), tx, height - 12, 0xFF888888);
        }

        updatePlayPause();
    }

    @Override
    public void tick() {
        TrackInfo t = MusicManager.currentTrack();
        String key = t == null ? "" : t.key();
        if (!key.equals(lastTrackKey)) {
            lastTrackKey = key;
            if (state().view != View.ROOT) {
                double scroll = list != null ? list.getScrollAmount() : 0;
                fillList();
                if (list != null) list.setScrollAmount(scroll);
            }
        }
    }

    private void updatePlayPause() {
        if (playPause != null) {
            playPause.setMessage(Component.literal(MusicManager.isPlaying() ? "❚❚ Пауза" : "▶ Играть"));
        }
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if ((key == 257 || key == 335) && searchBox != null && searchBox.isFocused()) {
            doSearch();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void removed() {
        MusicConfig.save();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // =================================================================== виджеты

    private static Button toggle(int x, int y, int w, String name, String hint, Supplier<Boolean> get, Consumer<Boolean> set) {
        return Button.builder(label(name, get.get()), b -> {
            set.accept(!get.get());
            MusicConfig.save();
            b.setMessage(label(name, get.get()));
        }).bounds(x, y, w, 20).tooltip(Tooltip.create(Component.literal(hint))).build();
    }

    private static Button cycle(int x, int y, int w, Supplier<String> label, Runnable next) {
        return Button.builder(Component.literal(label.get()), b -> {
            next.run();
            MusicConfig.save();
            b.setMessage(Component.literal(label.get()));
        }).bounds(x, y, w, 20).build();
    }

    private static Component label(String name, boolean on) {
        return Component.literal(name + ": " + (on ? "§aВкл" : "§cВыкл"));
    }

    private static class Slider extends AbstractSliderButton {
        private final String name;
        private final Consumer<Float> set;
        private final float max;

        Slider(int x, int y, int w, String name, Supplier<Float> get, Consumer<Float> set, float max) {
            super(x, y, w, 20, Component.empty(), Math.min(1, get.get() / max));
            this.name = name;
            this.set = set;
            this.max = max;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(name + ": " + Math.round(value * max * 100) + "%"));
        }

        @Override
        protected void applyValue() {
            set.accept((float) (value * max));
        }
    }
}
