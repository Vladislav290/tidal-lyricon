# Tidal Lyricon

A Lyricon provider for TIDAL. It reads TIDAL's media session, fetches synced lyrics from
[LRCLIB](https://lrclib.net) and sends the song, lyric lines and playback position to Lyricon's
central service, where HyperLyric (super island / AOD) and Lyricon (status bar) display them.
It does not hook TIDAL, so TIDAL updates don't break it.

## Install (phone)

1. Copy `TidalLyricon-1.1.0.apk` to the phone and install it from Files. adb install is blocked
   by Xiaomi's "Install via USB" setting.
2. If Android 16 greys out the notification access switch for a sideloaded app:
   Settings → Apps → Tidal Lyricon → ⋮ → **Allow restricted settings**.
3. Open Tidal Lyricon → **Выдать доступ к уведомлениям** → enable it.
   With adb and temp root it can also be granted from a PC:
   `adb shell cmd notification allow_listener io.github.tidallyricon/io.github.tidallyricon.TidalLyricsService`
4. HyperLyric (or Lyricon) must be active in Vector with the **System UI** scope. The Lyricon
   central service runs inside SystemUI.
5. Play something in TIDAL. The app screen shows the status: service, Lyricon connection, track and lyrics.

Needs the temporary root session (Vector + HyperLyric). After a full reboot, re-enable temp root and
soft-reboot as usual.

## Build (PC)

Toolchain: JDK 21, Android SDK 37, Gradle 9.6.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`. It is signed with the local debug key
(`%USERPROFILE%\.android\debug.keystore`), so new builds install over the old one.

## How it works

- `TidalLyricsService` is a NotificationListenerService, which is the only way a regular app may
  read other apps' media sessions. It follows the `com.aspiro.tidal` session.
- `Lrclib`: tries `/api/get` with the exact title, artist, album and duration first, then
  `/api/search` with the cleaned title and the primary artist, and takes the best match within ±3 s.
- `LyricsCache` stores lyrics in `files/lyrics/`. A track with no lyrics is retried after 24 h.
- Position is sent every 200 ms while playing (every 1 s with the screen off). Seeks are detected
  and sent as `seekTo`. The offset setting shifts lyrics for Bluetooth latency.

## Install and update

Get the APK from [Releases](https://github.com/Vladislav290/tidal-lyricon/releases/latest). The app finds new versions by itself and offers to update. To check by hand, long-press the icon and pick Updates. The hash and the signature of the file are checked before it is installed.

## Who made it

[Vladislav](https://github.com/Vladislav290): idea, design decisions, testing. The code and the texts were written together with Claude.

## License

Apache-2.0
