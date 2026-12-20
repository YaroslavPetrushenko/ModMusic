package com.modmusic.client;

import com.modmusic.config.MusicConfig;
import com.modmusic.lyrics.Lyrics;
import com.modmusic.player.MusicManager;
import com.modmusic.player.TrackInfo;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/**
 * Оверлей: мини-плеер в правом верхнем углу и караоке-текст.
 */
public final class MusicHud {
    private MusicHud() {
    }

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui) return;
        MusicConfig cfg = MusicConfig.get();
        TrackInfo track = MusicManager.currentTrack();
        long pos = MusicManager.positionMs();

        if (cfg.hudEnabled && track != null) renderNowPlaying(g, mc.font, track, pos);

        String manual = MusicManager.manualText();
        if (manual != null) {
            renderKaraoke(g, mc.font, null, manual, 1f, null, cfg, 0xFFFFD34D);
            return;
        }
        if (!cfg.karaokeEnabled || track == null) return;

        Lyrics lyrics = MusicManager.lyrics();
        if (lyrics == null || lyrics.lines.isEmpty()) return;
        long lp = pos - cfg.lyricsOffsetMs;
        int idx = lyrics.indexAt(lp);
        String prev = idx - 1 >= 0 ? lyrics.lines.get(idx - 1).text() : null;
        String cur = idx >= 0 ? lyrics.lines.get(idx).text() : "";
        String next = idx + 1 < lyrics.lines.size() ? lyrics.lines.get(idx + 1).text() : null;
        float progress = lyrics.progress(idx, lp, track.durationMs());
        if (idx < 0) {
            // до первой строки — показываем, что будет
            cur = "";
            next = lyrics.lines.get(0).text();
        }
        renderKaraoke(g, font(mc), prev, cur, progress, next, cfg, cfg.karaokeColor);
    }

    private static Font font(Minecraft mc) {
        return mc.font;
    }

    private static void renderNowPlaying(GuiGraphics g, Font font, TrackInfo t, long pos) {
        int sw = g.guiWidth();
        String src = switch (t.source()) {
            case "spotify" -> "Spotify";
            case "yandex" -> "Яндекс Музыка";
            case "system" -> MusicManager.systemApp() != null ? MusicManager.systemApp() + " (ПК)" : "Компьютер";
            default -> t.source();
        };
        String title = t.title();
        String artist = t.artist();
        String status = (MusicManager.isPlaying() ? "▶ " : "❚❚ ") + src;
        if (MusicConfig.get().voiceEnabled && com.modmusic.compat.VoiceChatCompat.clientSending()) status += "  §c●§8 в войсе";

        int w = Math.max(120, Math.min(220, Math.max(font.width(title), font.width(artist)) + 12));
        title = ellipsize(font, title, w - 12);
        artist = ellipsize(font, artist, w - 12);
        int x = sw - w - 4;
        int y = 4;
        int h = 46;
        g.fill(x, y, x + w, y + h, 0xA0000000);
        g.fill(x, y, x + 2, y + h, t.source().equals("spotify") ? 0xFF1DB954 : t.source().equals("system") ? 0xFF4FA3FF : 0xFFFFCC00);

        g.drawString(font, title, x + 6, y + 4, 0xFFFFFFFF, false);
        g.drawString(font, artist, x + 6, y + 14, 0xFFAAAAAA, false);
        g.drawString(font, status, x + 6, y + 24, 0xFF888888, false);

        long dur = t.durationMs();
        int barX = x + 6, barY = y + 37, barW = w - 12;
        g.fill(barX, barY, barX + barW, barY + 2, 0xFF404040);
        if (dur > 0) {
            int filled = (int) (barW * Mth.clamp((double) pos / dur, 0, 1));
            g.fill(barX, barY, barX + filled, barY + 2, 0xFF55FFFF);
        }
        String time = fmt(pos) + " / " + fmt(dur);
        g.pose().pushPose();
        g.pose().translate(x + w - 6 - font.width(time) * 0.75f, y + 26.5f, 0);
        g.pose().scale(0.75f, 0.75f, 1);
        g.drawString(font, time, 0, 0, 0xFF888888, false);
        g.pose().popPose();
    }

    private static void renderKaraoke(GuiGraphics g, Font font, String prev, String cur, float progress, String next,
                                      MusicConfig cfg, int highlight) {
        int sw = g.guiWidth();
        int sh = g.guiHeight();
        float scale = cfg.karaokeScale;
        int curW = font.width(cur);
        if (curW * scale > sw - 20) scale = Math.max(0.5f, (sw - 20f) / Math.max(1, curW));

        float lineH = 9 * scale;
        float smallH = 9 * 0.85f;
        float blockH = lineH + (prev != null ? smallH + 3 : 0) + (next != null ? smallH + 3 : 0);
        float top = switch (cfg.karaokePosition) {
            case 1 -> 56;
            case 2 -> sh / 2f - blockH / 2f;
            default -> sh - 62 - blockH;
        };

        float y = top;
        if (prev != null && !prev.isEmpty()) {
            drawCentered(g, font, prev, sw / 2f, y, 0.85f, 0x80FFFFFF);
        }
        if (prev != null) y += smallH + 3;

        if (!cur.isEmpty()) {
            float x = sw / 2f - curW * scale / 2f;
            int bgPad = 4;
            g.fill((int) (x - bgPad), (int) (y - bgPad / 2f), (int) (x + curW * scale + bgPad), (int) (y + lineH + bgPad / 2f), 0x70000000);

            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            g.pose().scale(scale, scale, 1);
            // базовый цвет
            g.drawString(font, cur, 0, 0, cfg.karaokeBaseColor, true);
            // подсветка: та же строка, обрезанная по прогрессу
            float hw = highlightWidth(font, cur, progress);
            if (hw > 0) {
                int sx0 = (int) Math.floor(x);
                int sx1 = (int) Math.ceil(x + hw * scale);
                g.enableScissor(sx0, (int) (y - 2), sx1, (int) (y + lineH + 2));
                g.drawString(font, cur, 0, 0, highlight, true);
                g.disableScissor();
            }
            g.pose().popPose();
        }
        y += lineH + 3;

        if (next != null && !next.isEmpty()) {
            drawCentered(g, font, next, sw / 2f, y, 0.85f, 0x90FFFFFF);
        }
    }

    private static float highlightWidth(Font font, String text, float progress) {
        if (progress <= 0) return 0;
        if (progress >= 1) return font.width(text);
        float chars = progress * text.length();
        int whole = (int) chars;
        float w = font.width(text.substring(0, whole));
        if (whole < text.length()) {
            w += (chars - whole) * font.width(text.substring(whole, whole + 1));
        }
        return w;
    }

    private static void drawCentered(GuiGraphics g, Font font, String text, float cx, float y, float scale, int color) {
        int sw = g.guiWidth();
        int w = font.width(text);
        if (w * scale > sw - 20) scale = Math.max(0.4f, (sw - 20f) / w);
        g.pose().pushPose();
        g.pose().translate(cx - w * scale / 2f, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, text, 0, 0, color, true);
        g.pose().popPose();
    }

    private static String ellipsize(Font font, String s, int maxW) {
        if (font.width(s) <= maxW) return s;
        return font.plainSubstrByWidth(s, maxW - font.width("…")) + "…";
    }

    public static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }
}
