package com.modmusic.compat.voicechat;

import com.modmusic.ModMusic;
import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;

/**
 * Плагин Simple Voice Chat (загружается самим войс-чатом, без него — никогда).
 * <ul>
 *   <li>клиент: даёт Opus-кодировщик, чтобы сжимать музыку перед отправкой на сервер;</li>
 *   <li>сервер: запускает {@link ServerMusicRelay}, который играет музыку отдельным каналом.</li>
 * </ul>
 * Микрофон игрока не используется и не изменяется.
 */
@ForgeVoicechatPlugin
public class ModMusicVoicechatPlugin implements VoicechatPlugin {
    public static volatile VoicechatApi api;

    @Override
    public String getPluginId() {
        return ModMusic.MODID;
    }

    @Override
    public void initialize(VoicechatApi voicechatApi) {
        api = voicechatApi;
        ModMusic.LOGGER.info("Simple Voice Chat integration enabled");
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, e -> ServerMusicRelay.start(e.getVoicechat()));
        registration.registerEvent(VoicechatServerStoppedEvent.class, e -> ServerMusicRelay.stop());
        registration.registerEvent(PlayerDisconnectedEvent.class, e -> ServerMusicRelay.remove(e.getPlayerUuid()));
    }
}
