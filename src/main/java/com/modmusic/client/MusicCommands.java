package com.modmusic.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.modmusic.audio.CaptureSource;
import com.modmusic.compat.VoiceChatCompat;
import com.modmusic.config.MusicConfig;
import com.modmusic.lyrics.LyricsService;
import com.modmusic.player.MusicManager;
import com.modmusic.player.TrackInfo;
import com.modmusic.service.spotify.SpotifyAuth;
import com.modmusic.service.yandex.YandexClient;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.util.List;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * Клиентские команды /music ...
 */
public final class MusicCommands {
    private MusicCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        LiteralArgumentBuilder<CommandSourceStack> root = literal("music")
                .executes(c -> help())
                .then(literal("help").executes(c -> help()))
                .then(literal("gui").executes(c -> {
                    MusicManager.runLater(MusicScreen::open, 50);
                    return 1;
                }))
                .then(literal("pause").executes(c -> run(MusicManager::togglePause)))
                .then(literal("next").executes(c -> run(MusicManager::next)))
                .then(literal("prev").executes(c -> run(MusicManager::previous)))
                .then(literal("stop").executes(c -> run(MusicManager::stop)))
                .then(literal("queue").executes(c -> queue()))
                .then(literal("volume").then(argument("percent", IntegerArgumentType.integer(0, 100)).executes(c -> {
                    MusicConfig.get().volume = IntegerArgumentType.getInteger(c, "percent") / 100f;
                    MusicConfig.save();
                    MusicManager.info("Громкость: " + IntegerArgumentType.getInteger(c, "percent") + "%");
                    return 1;
                })))
                .then(literal("hud")
                        .then(literal("on").executes(c -> toggleHud(true)))
                        .then(literal("off").executes(c -> toggleHud(false))))
                .then(literal("pc")
                        .then(literal("on").executes(c -> run(MusicManager::systemConnect)))
                        .then(literal("off").executes(c -> run(MusicManager::systemDisconnect))))
                .then(yandex())
                .then(spotify())
                .then(voice())
                .then(capture())
                .then(lyrics());
        d.register(root);
    }

    // ------------------------------------------------------------------ Яндекс

    private static LiteralArgumentBuilder<CommandSourceStack> yandex() {
        return literal("yandex")
                .then(literal("login").executes(c -> {
                    Util.getPlatform().openUri(YandexClient.oauthUrl());
                    MusicManager.send(Component.literal("[ModMusic] ").withStyle(ChatFormatting.DARK_AQUA)
                            .append(Component.literal("Открыл страницу входа Яндекса. После входа скопируйте адрес страницы "
                                    + "(в нём есть access_token=...) и выполните ").withStyle(ChatFormatting.GRAY))
                            .append(suggest("/music yandex token <токен или URL>", "/music yandex token "))
                            .append(Component.literal(" — или вставьте его в меню (клавиша M).").withStyle(ChatFormatting.GRAY)));
                    MusicManager.send(Component.literal("Ссылка: ").withStyle(ChatFormatting.GRAY).append(link(YandexClient.oauthUrl())));
                    return 1;
                }))
                .then(literal("token").then(argument("token", StringArgumentType.greedyString()).executes(c -> {
                    yandexToken(StringArgumentType.getString(c, "token"));
                    return 1;
                })))
                .then(literal("logout").executes(c -> {
                    YandexClient.logout();
                    MusicManager.info("Выход из Яндекс Музыки выполнен");
                    return 1;
                }))
                .then(literal("play").then(argument("query", StringArgumentType.greedyString()).executes(c -> {
                    MusicManager.yandexSearchAndPlay(StringArgumentType.getString(c, "query"));
                    return 1;
                })))
                .then(literal("search").then(argument("query", StringArgumentType.greedyString()).executes(c -> {
                    yandexSearch(StringArgumentType.getString(c, "query"));
                    return 1;
                })))
                .then(literal("liked").executes(c -> run(MusicManager::yandexLiked)))
                .then(literal("wave").executes(c -> run(MusicManager::yandexWave)));
    }

    public static void yandexToken(String raw) {
        YandexClient.setToken(raw);
        MusicManager.async("Проверяю токен...", () -> {
            String login = YandexClient.account();
            MusicManager.info("Яндекс Музыка подключена: " + login + ". Попробуйте /music yandex wave");
        });
    }

    private static void yandexSearch(String query) {
        MusicManager.async(null, () -> {
            List<TrackInfo> found = YandexClient.search(query);
            if (found.isEmpty()) {
                MusicManager.info("Ничего не найдено");
                return;
            }
            MusicManager.onMain(() -> {
                MusicManager.info("Результаты (нажмите, чтобы включить):");
                for (int i = 0; i < Math.min(8, found.size()); i++) {
                    TrackInfo t = found.get(i);
                    MusicManager.send(Component.literal("  ▶ " + t.display() + "  " + MusicHud.fmt(t.durationMs()))
                            .withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                            "/music yandex play " + t.artist() + " " + t.title()))
                                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Включить")))));
                }
            });
        });
    }

    // ------------------------------------------------------------------ Spotify

    private static LiteralArgumentBuilder<CommandSourceStack> spotify() {
        return literal("spotify")
                .then(literal("clientid").then(argument("id", StringArgumentType.word()).executes(c -> {
                    MusicConfig.get().spotifyClientId = StringArgumentType.getString(c, "id");
                    MusicConfig.save();
                    MusicManager.info("Client ID сохранён. Теперь /music spotify login");
                    return 1;
                })))
                .then(literal("login").executes(c -> {
                    spotifyLogin();
                    return 1;
                }))
                .then(literal("logout").executes(c -> {
                    SpotifyAuth.logout();
                    MusicManager.stop();
                    MusicManager.info("Выход из Spotify выполнен");
                    return 1;
                }))
                .then(literal("sync").executes(c -> run(MusicManager::spotifyConnect)))
                .then(literal("play").then(argument("query", StringArgumentType.greedyString()).executes(c -> {
                    MusicManager.spotifySearchAndPlay(StringArgumentType.getString(c, "query"));
                    return 1;
                })))
                .then(literal("setup").executes(c -> {
                    MusicManager.info("Настройка Spotify:");
                    MusicManager.send(Component.literal("1) ").append(Component.literal("Откройте "))
                            .append(link("https://developer.spotify.com/dashboard"))
                            .append(" и создайте приложение (Web API)."));
                    MusicManager.send(Component.literal("2) В Redirect URIs добавьте: ").append(copy(SpotifyAuth.redirectUri())));
                    MusicManager.send(Component.literal("3) Скопируйте Client ID и выполните ").append(suggest("/music spotify clientid <id>", "/music spotify clientid ")));
                    MusicManager.send(Component.literal("4) ").append(suggest("/music spotify login", "/music spotify login")));
                    return 1;
                }));
    }

    /** Вставлен адрес из браузера (http://127.0.0.1:8888/callback?code=...) */
    public static void spotifyFinishWithUrl(String url) {
        SpotifyAuth.finishWithUrl(url).whenComplete((v, err) -> {
            if (err != null) MusicManager.error(MusicManager.rootMessage(err));
        });
    }

    public static void spotifyLogin() {
        SpotifyAuth.login(MusicManager::info).whenComplete((v, err) -> {
            if (err != null) {
                MusicManager.error(MusicManager.rootMessage(err));
            } else {
                MusicManager.info("Spotify подключён!");
                MusicManager.onMain(() -> {
                    MusicManager.spotifyConnect();
                    MusicScreen.refreshOpen();
                });
            }
        });
    }

    // ------------------------------------------------------------------ Войс-чат

    private static LiteralArgumentBuilder<CommandSourceStack> voice() {
        return literal("voice")
                .then(literal("on").executes(c -> voiceToggle(true)))
                .then(literal("off").executes(c -> voiceToggle(false)))
                .then(literal("echo")
                        .then(literal("on").executes(c -> echo(true)))
                        .then(literal("off").executes(c -> echo(false))))
                .then(literal("test").executes(c -> {
                    if (!MusicConfig.get().voiceEnabled) voiceToggle(true);
                    com.modmusic.audio.TestTone.play(4000);
                    MusicManager.info("Отправляю в войс тестовый сигнал (4 с)." + (MusicConfig.get().voiceEcho
                            ? " Вы должны его услышать." : " Его услышат игроки рядом. Чтобы услышать самому: /music voice echo on"));
                    return 1;
                }))
                .then(literal("volume").then(argument("percent", IntegerArgumentType.integer(0, 200)).executes(c -> {
                    MusicConfig.get().voiceVolume = IntegerArgumentType.getInteger(c, "percent") / 100f;
                    MusicConfig.save();
                    MusicManager.info("Громкость в войсе: " + IntegerArgumentType.getInteger(c, "percent") + "%");
                    return 1;
                })));
    }

    private static int echo(boolean on) {
        MusicConfig.get().voiceEcho = on;
        MusicConfig.save();
        MusicManager.info(on ? "Эхо включено: вы слышите свою музыку через войс-чат (для проверки). Выключить: /music voice echo off"
                : "Эхо выключено");
        return 1;
    }

    public static int voiceToggle(boolean on) {
        MusicConfig.get().voiceEnabled = on;
        MusicConfig.save();
        if (!on) {
            MusicManager.info("Музыка в войс-чат выключена");
        } else if (!VoiceChatCompat.isLoaded()) {
            MusicManager.error("Simple Voice Chat не установлен — музыку в войс отправить некуда.");
        } else if (net.minecraft.client.Minecraft.getInstance().getConnection() != null && !VoiceChatCompat.serverSupports()) {
            MusicManager.error("На этом сервере не установлен ModMusic — без него музыку в войс отправить нельзя. "
                    + "Попросите админа добавить modmusic.jar в mods сервера.");
        } else {
            MusicManager.info("Музыка идёт в войс-чат отдельным звуком (микрофон не трогается). "
                    + "Друзья могут менять её громкость: войс-чат → громкость → «Музыка ModMusic».");
        }
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> capture() {
        return literal("capture")
                .then(literal("list").executes(c -> {
                    List<String> devices = CaptureSource.listDevices();
                    MusicManager.info("Устройства записи (нажмите для выбора). Нужен «Стерео микшер» или «CABLE Output»:");
                    for (String dev : devices) {
                        MusicManager.send(Component.literal("  • " + dev).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/music capture device " + dev))));
                    }
                    return 1;
                }))
                .then(literal("off").executes(c -> {
                    MusicManager.stopCapture();
                    MusicManager.info("Захват звука выключен");
                    return 1;
                }))
                .then(literal("device").then(argument("name", StringArgumentType.greedyString()).executes(c -> {
                    MusicManager.startCapture(StringArgumentType.getString(c, "name"));
                    return 1;
                })));
    }

    // ------------------------------------------------------------------ Текст / караоке

    private static LiteralArgumentBuilder<CommandSourceStack> lyrics() {
        return literal("lyrics")
                .then(literal("on").executes(c -> karaoke(true)))
                .then(literal("off").executes(c -> karaoke(false)))
                .then(literal("reload").executes(c -> {
                    MusicManager.reloadLyrics();
                    MusicManager.info("Текст перезагружается");
                    return 1;
                }))
                .then(literal("offset").then(argument("ms", IntegerArgumentType.integer(-30000, 30000)).executes(c -> {
                    MusicConfig.get().lyricsOffsetMs = IntegerArgumentType.getInteger(c, "ms");
                    MusicConfig.save();
                    MusicManager.info("Сдвиг текста: " + MusicConfig.get().lyricsOffsetMs + " мс");
                    return 1;
                })))
                .then(literal("position")
                        .then(literal("bottom").executes(c -> position(0)))
                        .then(literal("top").executes(c -> position(1)))
                        .then(literal("center").executes(c -> position(2))))
                .then(literal("scale").then(argument("percent", IntegerArgumentType.integer(50, 300)).executes(c -> {
                    MusicConfig.get().karaokeScale = IntegerArgumentType.getInteger(c, "percent") / 100f;
                    MusicConfig.save();
                    return 1;
                })))
                .then(literal("show").then(argument("text", StringArgumentType.greedyString()).executes(c -> {
                    MusicManager.setManualText(StringArgumentType.getString(c, "text"), 0);
                    return 1;
                })))
                .then(literal("clear").executes(c -> {
                    MusicManager.setManualText(null, 0);
                    return 1;
                }))
                .then(literal("set").then(argument("text", StringArgumentType.greedyString()).executes(MusicCommands::setLyrics)))
                .then(literal("file").executes(c -> {
                    TrackInfo t = MusicManager.currentTrack();
                    Util.getPlatform().openFile(LyricsService.lyricsDir().toFile());
                    if (t != null) {
                        MusicManager.send(Component.literal("[ModMusic] Положите файл ").withStyle(ChatFormatting.GRAY)
                                .append(copy(LyricsService.fileBaseName(t) + ".lrc"))
                                .append(Component.literal(" в открытую папку и выполните /music lyrics reload").withStyle(ChatFormatting.GRAY)));
                    } else {
                        MusicManager.info("Файлы .lrc/.txt называются «Исполнитель - Название».");
                    }
                    return 1;
                }));
    }

    /** /music lyrics set строка1 | строка2 | ... — назначить текст текущему треку прямо из чата */
    private static int setLyrics(CommandContext<CommandSourceStack> c) {
        TrackInfo t = MusicManager.currentTrack();
        if (t == null) {
            MusicManager.error("Сейчас ничего не играет");
            return 0;
        }
        String text = StringArgumentType.getString(c, "text").replace(" | ", "\n").replace("|", "\n").replace("\\n", "\n");
        try {
            var p = LyricsService.saveCustom(t, text);
            MusicManager.reloadLyrics();
            MusicManager.info("Текст сохранён: " + p.getFileName());
        } catch (Exception e) {
            MusicManager.error(MusicManager.rootMessage(e));
        }
        return 1;
    }

    // ------------------------------------------------------------------ helpers

    private static int karaoke(boolean on) {
        MusicConfig.get().karaokeEnabled = on;
        MusicConfig.save();
        MusicManager.info(on ? "Караоке включено" : "Караоке выключено");
        return 1;
    }

    private static int position(int p) {
        MusicConfig.get().karaokePosition = p;
        MusicConfig.save();
        return 1;
    }

    private static int toggleHud(boolean on) {
        MusicConfig.get().hudEnabled = on;
        MusicConfig.save();
        return 1;
    }

    private static int queue() {
        List<TrackInfo> q = MusicManager.queueView();
        if (q.isEmpty()) {
            MusicManager.info("Очередь пуста");
            return 1;
        }
        int cur = MusicManager.queueIndex();
        int from = Math.max(0, cur - 2);
        for (int i = from; i < Math.min(q.size(), from + 10); i++) {
            MusicManager.send(Component.literal((i == cur ? " ▶ " : "   ") + (i + 1) + ". " + q.get(i).display())
                    .withStyle(i == cur ? ChatFormatting.AQUA : ChatFormatting.GRAY));
        }
        return 1;
    }

    private static int run(Runnable r) {
        r.run();
        return 1;
    }

    private static int help() {
        String[] lines = {
                "§b/music gui§7 — меню (клавиша M)",
                "§b/music pc on|off§7 — музыка из любого плеера на ПК, без аккаунта",
                "§b/music yandex login | token <токен>§7 — подключить Яндекс Музыку",
                "§b/music yandex wave | liked | play <запрос> | search <запрос>",
                "§b/music spotify setup | login | sync | play <запрос>",
                "§b/music pause | next | prev | stop | queue | volume <0-100>",
                "§b/music voice on|off | volume <0-200>§7 — музыка в Simple Voice Chat",
                "§b/music voice test | echo on|off§7 — проверка войса в одиночку",
                "§b/music capture list | device <имя> | off§7 — захват звука (для Spotify)",
                "§b/music lyrics on|off | offset <мс> | position | scale | reload",
                "§b/music lyrics show <текст> | clear§7 — свой текст на экране",
                "§b/music lyrics set строка1 | строка2 | file§7 — назначить текст треку",
        };
        MusicManager.info("Команды:");
        for (String l : lines) MusicManager.send(Component.literal(l));
        return 1;
    }

    /** Кликабельная ссылка, в чате виден сам адрес */
    public static MutableComponent link(String url) {
        return Component.literal(url).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Открыть в браузере")))
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url)));
    }


    private static MutableComponent suggest(String text, String cmd) {
        return Component.literal(text).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, cmd)));
    }

    private static MutableComponent copy(String text) {
        return Component.literal(text).withStyle(Style.EMPTY.withColor(ChatFormatting.YELLOW)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Нажмите, чтобы скопировать"))));
    }
}
