package com.modmusic;

import com.modmusic.compat.VoiceChatCompat;
import com.modmusic.network.MusicAudioPayload;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Общая часть мода (клиент + сервер): сетевой пакет со звуком музыки.
 * На сервере ModMusic пересылает музыку игрока в Simple Voice Chat отдельным каналом
 * (а не через микрофон). Клиентская часть — {@link com.modmusic.client.ModMusicClient}.
 */
@Mod(ModMusic.MODID)
public class ModMusic {
    public static final String MODID = "modmusic";
    public static final Logger LOGGER = LoggerFactory.getLogger("ModMusic");

    public ModMusic(IEventBus modBus, ModContainer container) {
        modBus.addListener(RegisterPayloadHandlersEvent.class, e -> e.registrar("2")
                .optional() // можно заходить на серверы без ModMusic и наоборот
                .executesOn(HandlerThread.NETWORK)
                .playToServer(MusicAudioPayload.TYPE, MusicAudioPayload.CODEC, (payload, ctx) -> {
                    if (VoiceChatCompat.isLoaded()) VoiceChatCompat.relay(ctx.player(), payload.echo(), payload.frames());
                }));
    }
}
