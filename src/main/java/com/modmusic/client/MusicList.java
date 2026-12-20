package com.modmusic.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Прокручиваемый список строк (плейлисты / треки). Каждая строка: иконка, заголовок, подпись справа
 * и необязательная маленькая кнопка справа (например «Волна»).
 */
public class MusicList extends ObjectSelectionList<MusicList.Row> {
    public MusicList(Minecraft mc, int x, int y, int width, int height) {
        super(mc, width, height, y, 18);
        setX(x);
        centerListVertically = false;
    }

    public void setRows(List<Row> rows) {
        replaceEntries(rows);
        setScrollAmount(0);
    }

    @Override
    public int getRowWidth() {
        return width - 12;
    }

    @Override
    public int getRowLeft() {
        return getX() + 2;
    }

    @Override
    protected int getScrollbarPosition() {
        return getRight() - 6;
    }

    @Override
    protected void renderListBackground(GuiGraphics g) {
        g.fill(getX(), getY(), getRight(), getBottom(), 0x66000000);
    }

    @Override
    protected void renderListSeparators(GuiGraphics g) {
        g.fill(getX(), getY() - 1, getRight(), getY(), 0x40FFFFFF);
        g.fill(getX(), getBottom(), getRight(), getBottom() + 1, 0x40FFFFFF);
    }

    @Override
    protected void renderSelection(GuiGraphics g, int top, int width, int height, int outer, int inner) {
        // выделение не нужно — клик сразу выполняет действие
    }

    public static class Row extends ObjectSelectionList.Entry<Row> {
        private final String icon;
        private final String title;
        private final String right;
        private final int color;
        private final Runnable onClick;
        private final String actionLabel;
        private final Runnable onAction;
        private final String actionHint;

        public Row(String icon, String title, String right, int color, Runnable onClick,
                   String actionLabel, String actionHint, Runnable onAction) {
            this.icon = icon;
            this.title = title;
            this.right = right == null ? "" : right;
            this.color = color;
            this.onClick = onClick;
            this.actionLabel = actionLabel;
            this.actionHint = actionHint;
            this.onAction = onAction;
        }

        public static Row of(String icon, String title, String right, Runnable onClick) {
            return new Row(icon, title, right, 0xFFFFFFFF, onClick, null, null, null);
        }

        public static Row info(String text) {
            return new Row("", text, "", 0xFFAAAAAA, null, null, null, null);
        }

        private int lastLeft, lastWidth;

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovering, float partialTick) {
            lastLeft = left;
            lastWidth = width;
            Font font = Minecraft.getInstance().font;
            boolean overAction = onAction != null && mouseX >= actionX0() && mouseX < left + width && hovering;
            if (hovering && onClick != null && !overAction) g.fill(left, top - 1, left + width, top + height + 1, 0x30FFFFFF);

            int x = left + 4;
            int ty = top + (height - 8) / 2;
            if (!icon.isEmpty()) {
                g.drawString(font, icon, x, ty, 0xFF55FFFF, false);
                x += 12;
            }
            int rightEdge = left + width - 4;
            if (onAction != null) {
                int bx0 = actionX0();
                g.fill(bx0, top, left + width - 2, top + height, overAction ? 0xFF3A7A8A : 0xFF2A4A55);
                g.drawCenteredString(font, actionLabel, (bx0 + left + width - 2) / 2, ty, 0xFFFFFFFF);
                rightEdge = bx0 - 4;
                if (overAction && actionHint != null) {
                    Minecraft.getInstance().screen.setTooltipForNextRenderPass(Component.literal(actionHint));
                }
            }
            if (!right.isEmpty()) {
                int rw = font.width(right);
                g.drawString(font, right, rightEdge - rw, ty, 0xFF888888, false);
                rightEdge -= rw + 6;
            }
            String t = title;
            if (font.width(t) > rightEdge - x) t = font.plainSubstrByWidth(t, Math.max(0, rightEdge - x - font.width("…"))) + "…";
            g.drawString(font, t, x, ty, color, false);
        }

        private int actionX0() {
            Font font = Minecraft.getInstance().font;
            return lastLeft + lastWidth - 2 - Math.max(40, font.width(actionLabel == null ? "" : actionLabel) + 10);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            if (onAction != null && mouseX >= actionX0()) {
                onAction.run();
                return true;
            }
            if (onClick != null) {
                onClick.run();
                return true;
            }
            return false;
        }

        @Override
        public Component getNarration() {
            return Component.literal(title);
        }
    }
}
