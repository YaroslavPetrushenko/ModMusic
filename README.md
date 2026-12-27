# ModMusic — Spotify and Yandex Music in Minecraft (NeoForge 1.21.1)

A NeoForge 1.21.1 mod: an in-game player, on-screen karaoke lyrics and (optionally) music streaming to **Simple Voice Chat** on a separate channel.
The player and karaoke run on the client. For voice chat streaming, ModMusic is required on both the server and the streaming player's client; listeners only need Simple Voice Chat.

## Installation

1. Build with `gradlew build` → `build/libs/modmusic-1.0.0.jar`.
2. Place the jar in the client's `mods` folder (NeoForge 1.21.1).
3. For voice chat streaming, install [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) on the server and clients, and place the same jar in the server's `mods` folder as well. Without ModMusic on the server, the player and karaoke still work, but `/music voice on` cannot transmit music.

Open the mod menu with **M**. Help: `/music help`.

## Menu (M key)

* Tabs: **Yandex Music / Spotify / Settings**.
* Until a service is connected, the tab only shows the connection steps (1-2-3).
* Once connected: a search bar and your playlists ("Liked" / "Favorite tracks" first).
  Click a playlist to see its tracks; click a track to play from it.
  Buttons above the list: **▶ Play**, **Shuffle**, **≈ Wave** (Yandex: an endless wave based on the playlist).
  The **Wave** button to the right of a track starts a wave based on that track. **≈ My Wave** is on the Yandex tab's home screen.
* The bottom bar always shows previous / pause / next and what is currently playing.
* The menu adapts to the window size and UI scale.

> Spotify does not provide an API for track-based radio/waves, so Spotify only offers "Play" and "Shuffle".
> If Spotify was connected in an older version of the mod, click "Reconnect" so the mod can see your playlists.

## Yandex Music (plays directly in Minecraft)

1. `/music yandex login` (or the "Sign in to Yandex" button in the menu) opens Yandex's sign-in page.
2. After signing in, the browser redirects to a URL like `https://music.yandex.ru/#access_token=y0_...`.
   Copy the **entire URL** or just the token.
3. Run `/music yandex token <paste>` or paste it into the field in the menu and click "Save".

From there:

| Command | What it does |
|---|---|
| `/music yandex wave` | "My Wave" (endless) |
| `/music yandex liked` | "Liked tracks" |
| `/music yandex play <query>` | find and start playing |
| `/music yandex search <query>` | clickable list of results |

Full tracks require a **Yandex Plus** subscription; without it, only 30-second previews are available.
The mod uses the unofficial Yandex Music API (the same one used by the mobile app); Yandex may change it.

Volume is controlled by the mod's volume slider multiplied by the Master and music sliders in Minecraft's sound settings.

## Spotify

Spotify **does not allow** third-party applications to receive the audio stream itself, so music plays in the Spotify app,
while the mod shows what is playing, syncs karaoke lyrics and controls playback (pause/skipping requires Premium).

1. `/music spotify setup` — step-by-step instructions:
   - create an app at <https://developer.spotify.com/dashboard> (Web API type);
   - Redirect URI: `http://127.0.0.1:8888/callback`;
   - in development mode, add your account under "User Management".
2. `/music spotify clientid <Client ID>`
3. `/music spotify login` — the browser opens; approve access.
4. Start playing music in Spotify: an in-game mini-player and lyrics appear. `/music spotify play <query>` starts a track from the game.

## Music in voice chat

This mode requires ModMusic and Simple Voice Chat on the server; the streaming player's client also needs ModMusic and Simple Voice Chat.

`/music voice on` (or the toggle in the menu) mixes music into your Simple Voice Chat stream; players nearby or in your group can hear it. Volume: `/music voice volume <0-200>`.

* **Yandex Music** — works right away (audio comes from the built-in player).
* **Spotify / any other source** — enable audio capture:
  `/music capture list` → select "Stereo Mix" (enable it in Windows sound settings)
  or install [VB-CABLE](https://vb-audio.com/Cable/), route Spotify to "CABLE Input" and select "CABLE Output".
* **Other voice mods (Plasmo Voice, etc.)** — use VB-CABLE/Voicemeeter: mix your microphone and music
  into a virtual device and select it as the microphone in your voice mod's settings.

## Karaoke and custom lyrics

Lyrics are fetched automatically from [LRCLIB](https://lrclib.net) (synced line by line, with word-level timing where available). The current line highlights progressively, with the previous line above and the next line below.

| Command | Description |
|---|---|
| `/music lyrics on/off` | enable/disable karaoke |
| `/music lyrics offset <ms>` | shift the lyrics (if they are ahead or behind) |
| `/music lyrics position bottom/top/center`, `scale <50-300>` | position and size |
| `/music lyrics show <text>` / `clear` | show any custom text on screen |
| `/music lyrics set line 1 \| line 2 \| ...` | assign custom lyrics to the current track |
| `/music lyrics file` | open the lyrics folder |

Custom lyrics are stored in `config/modmusic/lyrics/` and take priority over LRCLIB.
Filename: `Artist - Title.lrc` (or `.txt` without timestamps). LRC format:

```
[00:12.50]First line
[00:16.20]Second line
[00:20.00]<00:20.00>Word <00:20.40>by <00:20.70>word   ← enhanced LRC, word-by-word highlighting
```

## Key bindings (change in Controls → ModMusic)

M — menu, K — pause, `]` / `[` — next / previous; unbound by default: karaoke, voice.

## Where tokens are stored

`config/modmusic/config.json` — on your computer only. Do not share this file with others.

## Development

`gradlew runClient` — launch Minecraft with the mod. To test voice chat, add Simple Voice Chat to `run/mods`.

## License

All rights reserved — source-available; see [LICENSE](LICENSE). The code is public for viewing only; reuse requires prior written permission. Releases published before this license change remain under MIT for those releases.
