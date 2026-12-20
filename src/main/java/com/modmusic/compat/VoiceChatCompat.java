package com.modmusic.compat;

import com.modmusic.compat.voicechat.ServerMusicRelay;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.ModList;

import java.util.List;

/**
 * Безопасная точка входа в интеграцию с Simple Voice Chat: классы с API войс-чата
 * загружаются только если он установлен.
 */
public final class VoiceChatCompat {
    private VoiceChatCompat() {
    }

    public static boolean isLoaded() {
        return ModList.get().isLoaded("voicechat");
    }

    /** Клиент: запустить отправку музыки на сервер */
    public static void clientStart() {
        com.modmusic.compat.voicechat.ClientMusicStreamer.start();
    }

    /** Клиент: музыка сейчас уходит в войс-чат */
    public static boolean clientSending() {
        return isLoaded() && com.modmusic.compat.voicechat.ClientMusicStreamer.isSending();
    }

    /** Клиент: на сервере стоит ModMusic (нужен для отдельного канала) */
    public static boolean serverSupports() {
        return isLoaded() && com.modmusic.compat.voicechat.ClientMusicStreamer.serverSupports();
    }

    /** Сервер: принять кадры музыки от игрока */
    public static void relay(Player player, boolean echo, List<byte[]> frames) {
        ServerMusicRelay.handle(player, echo, frames);
    }
}
