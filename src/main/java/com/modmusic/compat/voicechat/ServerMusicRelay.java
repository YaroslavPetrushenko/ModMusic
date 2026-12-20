package com.modmusic.compat.voicechat;

import com.modmusic.ModMusic;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VolumeCategory;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Сервер: музыку каждого игрока проигрывает в Simple Voice Chat отдельным каналом,
 * «привязанным» к игроку (слышно рядом с ним, как голос, но независимо от микрофона).
 * У слушателей своя громкость «Музыка ModMusic» в настройках громкости войс-чата.
 */
public final class ServerMusicRelay {
    public static final String CATEGORY = "modmusic";
    private static final int START_BUFFER = 4;   // кадров (80 мс) до начала — сглаживает сетевые задержки
    private static final int MAX_BUFFER = 25;    // больше 0.5с — выбрасываем старое

    private static volatile VoicechatServerApi api;
    private static final Map<UUID, Stream> streams = new ConcurrentHashMap<>();
    private static ScheduledExecutorService exec;
    private static ScheduledFuture<?> task;

    private static final class Stream {
        EntityAudioChannel channel;
        final ArrayDeque<byte[]> queue = new ArrayDeque<>();
        boolean started;
        long lastReceived;
        volatile boolean echo;
        String name = "";
        int sentSinceLog;
        long lastLog;
    }

    private ServerMusicRelay() {
    }

    static synchronized void start(VoicechatServerApi serverApi) {
        api = serverApi;
        VolumeCategory cat = serverApi.volumeCategoryBuilder()
                .setId(CATEGORY)
                .setName("Музыка ModMusic")
                .setDescription("Музыка, которую игроки включают через ModMusic")
                .build();
        serverApi.registerVolumeCategory(cat);
        if (exec == null) {
            exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ModMusic-VoiceRelay");
                t.setDaemon(true);
                return t;
            });
        }
        if (task == null) task = exec.scheduleAtFixedRate(ServerMusicRelay::tick, 20, 20, TimeUnit.MILLISECONDS);
        ModMusic.LOGGER.info("ModMusic voice relay started");
    }

    static synchronized void stop() {
        if (task != null) {
            task.cancel(false);
            task = null;
        }
        streams.clear();
        api = null;
    }

    static void remove(UUID player) {
        Stream s = streams.remove(player);
        if (s != null && s.channel != null) s.channel.flush();
    }

    public static void handle(Player player, boolean echo, List<byte[]> frames) {
        VoicechatServerApi a = api;
        if (a == null || player == null || frames.isEmpty()) return;
        Stream s = streams.computeIfAbsent(player.getUUID(), id -> new Stream());
        synchronized (s) {
            if (s.channel == null || s.channel.isClosed()) {
                s.channel = a.createEntityAudioChannel(UUID.randomUUID(), a.fromEntity(player));
                if (s.channel == null) return;
                s.channel.setCategory(CATEGORY);
                // сам игрок музыку уже слышит из своего плеера — не отправляем ему копию
                UUID owner = player.getUUID();
                s.channel.setFilter(listener -> s.echo || !owner.equals(listener.getUuid()));
                s.name = player.getName().getString();
                ModMusic.LOGGER.info("Music stream from {} started (voice channel {})", player.getName().getString(), s.channel.getId());
            } else {
                // после смерти/смены измерения объект игрока новый
                s.channel.updateEntity(a.fromEntity(player));
            }
            for (byte[] f : frames) {
                if (f.length > 0) s.queue.addLast(f);
            }
            while (s.queue.size() > MAX_BUFFER) s.queue.pollFirst();
            s.lastReceived = System.currentTimeMillis();
            s.echo = echo;
        }
    }

    private static void logStats(Stream s) {
        try {
            var entity = s.channel.getEntity();
            var level = api.fromServerLevel(((net.minecraft.world.entity.Entity) entity.getEntity()).level());
            int listeners = api.getPlayersInRange(level, entity.getPosition(), s.channel.getDistance(),
                    p -> s.echo || !p.getUuid().equals(entity.getUuid())).size();
            ModMusic.LOGGER.info("Music from {}: sent {} frames in 10s, listeners in range: {}, distance {}, echo {}",
                    s.name, s.sentSinceLog, listeners, s.channel.getDistance(), s.echo);
        } catch (Throwable t) {
            ModMusic.LOGGER.info("Music from {}: sent {} frames in 10s", s.name, s.sentSinceLog);
        }
    }

    private static void tick() {
        try {
            long now = System.currentTimeMillis();
            for (Map.Entry<UUID, Stream> e : streams.entrySet()) {
                Stream s = e.getValue();
                synchronized (s) {
                    if (!s.started && s.queue.size() >= START_BUFFER) s.started = true;
                    if (s.started) {
                        byte[] f = s.queue.pollFirst();
                        if (f != null) {
                            s.channel.send(f);
                            s.sentSinceLog++;
                        } else if (now - s.lastReceived > 300) {
                            s.channel.flush();
                            s.started = false;
                        }
                    }
                    if (now - s.lastLog > 10_000 && s.sentSinceLog > 0) {
                        logStats(s);
                        s.sentSinceLog = 0;
                        s.lastLog = now;
                    }
                    if (now - s.lastReceived > 60_000) streams.remove(e.getKey());
                }
            }
        } catch (Throwable t) {
            ModMusic.LOGGER.warn("Voice relay tick failed", t);
        }
    }
}
