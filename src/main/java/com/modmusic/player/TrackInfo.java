package com.modmusic.player;

/**
 * Описание трека независимо от сервиса.
 *
 * @param id       идентификатор в сервисе (для Яндекса — "trackId" или "trackId:albumId")
 * @param title    название
 * @param artist   исполнители через запятую
 * @param album    альбом (может быть пустым)
 * @param durationMs длительность
 */
public record TrackInfo(String source, String id, String title, String artist, String album, long durationMs) {
    public String display() {
        return artist.isEmpty() ? title : artist + " — " + title;
    }

    public String key() {
        return source + ":" + id;
    }
}
