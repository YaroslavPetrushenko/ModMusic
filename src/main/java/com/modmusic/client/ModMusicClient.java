package com.modmusic.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.modmusic.ModMusic;
import com.modmusic.compat.VoiceChatCompat;
import com.modmusic.config.MusicConfig;
import com.modmusic.player.MusicManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/** Клиентская часть: плеер, меню, караоке, клавиши, отправка музыки в войс-чат. */
@Mod(value = ModMusic.MODID, dist = Dist.CLIENT)
public class ModMusicClient {
    private static final String CATEGORY = "key.categories.modmusic";
    public static final KeyMapping KEY_MENU = new KeyMapping("key.modmusic.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_M, CATEGORY);
    public static final KeyMapping KEY_PAUSE = new KeyMapping("key.modmusic.pause", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, CATEGORY);
    public static final KeyMapping KEY_NEXT = new KeyMapping("key.modmusic.next", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_BRACKET, CATEGORY);
    public static final KeyMapping KEY_PREV = new KeyMapping("key.modmusic.prev", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_BRACKET, CATEGORY);
    public static final KeyMapping KEY_KARAOKE = new KeyMapping("key.modmusic.karaoke", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, CATEGORY);
    public static final KeyMapping KEY_VOICE = new KeyMapping("key.modmusic.voice", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, CATEGORY);

    public ModMusicClient(IEventBus modBus, ModContainer container) {
        MusicConfig.load();

        modBus.addListener(RegisterKeyMappingsEvent.class, e -> {
            e.register(KEY_MENU);
            e.register(KEY_PAUSE);
            e.register(KEY_NEXT);
            e.register(KEY_PREV);
            e.register(KEY_KARAOKE);
            e.register(KEY_VOICE);
        });
        modBus.addListener(RegisterGuiLayersEvent.class, e ->
                e.registerAboveAll(ResourceLocation.fromNamespaceAndPath(ModMusic.MODID, "music_hud"), MusicHud::render));

        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, e -> MusicCommands.register(e.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> onTick());

        if (VoiceChatCompat.isLoaded()) VoiceChatCompat.clientStart();

        Runtime.getRuntime().addShutdownHook(new Thread(MusicManager::shutdown, "ModMusic-Shutdown"));
    }

    private static boolean restored = false;

    private static void onTick() {
        if (!restored) {
            restored = true;
            if (MusicConfig.get().systemMode) MusicManager.systemConnect();
        }
        MusicManager.tick();
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return;
        while (KEY_MENU.consumeClick()) MusicScreen.open();
        while (KEY_PAUSE.consumeClick()) MusicManager.togglePause();
        while (KEY_NEXT.consumeClick()) MusicManager.next();
        while (KEY_PREV.consumeClick()) MusicManager.previous();
        while (KEY_KARAOKE.consumeClick()) {
            MusicConfig.get().karaokeEnabled = !MusicConfig.get().karaokeEnabled;
            MusicConfig.save();
        }
        while (KEY_VOICE.consumeClick()) MusicCommands.voiceToggle(!MusicConfig.get().voiceEnabled);
    }
}
