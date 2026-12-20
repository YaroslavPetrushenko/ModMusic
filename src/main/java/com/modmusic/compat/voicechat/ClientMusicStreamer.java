package com.modmusic.compat.voicechat;

import com.modmusic.ModMusic;
import com.modmusic.audio.AudioBus;
import com.modmusic.config.MusicConfig;
import com.modmusic.network.MusicAudioPayload;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Клиент: каждые 20 мс берёт кадр музыки из {@link AudioBus}, сжимает в Opus и пачками по 100 мс
 * отправляет на сервер. Микрофон не трогается — это отдельный поток.
 */
public final class ClientMusicStreamer {
    private static final int BATCH = 5;
    private static ScheduledExecutorService exec;
    private static OpusEncoder encoder;
    private static final List<byte[]> batch = new ArrayList<>();
    private static volatile boolean sending;
    private static int silentFrames;
    private static int sentFrames;
    private static int peak;
    private static long lastLog;

    private ClientMusicStreamer() {
    }

    public static synchronized void start() {
        if (exec != null) return;
        exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ModMusic-VoiceStream");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleAtFixedRate(ClientMusicStreamer::tick, 20, 20, TimeUnit.MILLISECONDS);
    }

    /** Реально ли сейчас уходит музыка на сервер */
    public static boolean isSending() {
        return sending;
    }

    /** На сервере установлен ModMusic (иначе отдельный канал невозможен) */
    public static boolean serverSupports() {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        return c != null && c.hasChannel(MusicAudioPayload.TYPE);
    }

    private static void tick() {
        try {
            MusicConfig cfg = MusicConfig.get();
            VoicechatApi api = ModMusicVoicechatPlugin.api;
            short[] frame = AudioBus.readFrame(cfg.voiceVolume);
            if (!cfg.voiceEnabled || api == null || !serverSupports()) {
                sending = false;
                batch.clear();
                return;
            }
            if (frame == null) {
                if (++silentFrames > 10) {
                    sending = false;
                    flushBatch();
                    if (encoder != null) encoder.resetState();
                }
                return;
            }
            silentFrames = 0;
            for (short v : frame) peak = Math.max(peak, Math.abs((int) v));
            if (System.currentTimeMillis() - lastLog > 10_000) {
                ModMusic.LOGGER.info("Voice music: {} frames sent in 10s, peak level {}% (0% = тишина)",
                        sentFrames, Math.round(peak * 100f / 32767));
                sentFrames = 0;
                peak = 0;
                lastLog = System.currentTimeMillis();
            }
            if (encoder == null || encoder.isClosed()) encoder = api.createEncoder(OpusEncoderMode.AUDIO);
            byte[] opus = encoder.encode(frame);
            if (opus == null || opus.length == 0) return;
            batch.add(opus);
            sentFrames++;
            sending = true;
            if (batch.size() >= BATCH) flushBatch();
        } catch (Throwable t) {
            ModMusic.LOGGER.warn("Music stream tick failed", t);
        }
    }

    private static void flushBatch() {
        if (batch.isEmpty()) return;
        MusicAudioPayload p = new MusicAudioPayload(MusicConfig.get().voiceEcho, List.copyOf(batch));
        batch.clear();
        Minecraft.getInstance().execute(() -> {
            if (Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(p);
        });
    }
}
