package com.modmusic.player;

/**
 * Плейлист сервиса.
 *
 * @param id      для Яндекса — kind плейлиста ("liked" для «Мне нравится»), для Spotify — id ("liked" для любимых)
 * @param ownerId для Яндекса — uid владельца
 * @param count   число треков (-1 если неизвестно)
 */
public record PlaylistInfo(String source, String id, String ownerId, String title, int count) {
    public static final String LIKED = "liked";

    public boolean isLiked() {
        return LIKED.equals(id);
    }
}
