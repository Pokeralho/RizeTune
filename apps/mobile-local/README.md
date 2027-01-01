**English** · [Português (Brasil)](README.pt-BR.md)

# RizeTune Local edition (Android)

A fork of the Android app (`apps/mobile`) **with no server**: the library is the music already on the phone (MediaStore).
It shows up on the phone as **RizeTune** and installs side by side with the server app (`applicationId = com.rizetune.local`).

- `data/Api.kt` keeps the interface the UI uses, but answers everything locally: catalogue from MediaStore; likes, playlists and
  history as JSON in the app's private storage; Smart Radio, Smart Shuffle and Rize Recap computed on the device.
- **Google account (optional).** `ui/YtLogin.kt` opens Google's own login page; the app never sees the password. The session stays in
  the web view's private storage on the phone and is sent only to `www.youtube.com`, to read the account's history, likes and playlists
  (`data/YouTubeAccount.kt`) for Home. It is not used to play songs. Signing out in Settings deletes it.
- Songs whose files name no real album ("Download", "Músicas") are listed as single songs, by title or artist, instead of fake albums.
- Lyrics: LRCLIB straight from the phone (optional, can be turned off in Ajustes) with a local cache. A small neural net on the phone
  (`data/Hear.kt`, `data/Ear.kt`, `assets/voice.bin`) finds where the singer starts each line and moves the lyrics there; when it is not
  sure, they stay as they came. The next song is prepared while the current one plays. Internet songs are downloaded once more for this
  (about 3 to 4 MB each), so it waits for a connection that is not metered.
- **Frequência** (search) looks in the library and on the internet straight from the phone: Deezer catalogue (metadata and covers) plus
  YouTube Music audio through [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0). Play listens right away
  without saving; download saves to `Music/RizeTune` (clean metadata is kept in the app's `downloads.json`, because YouTube files have no tags).
- When YouTube refuses the network ("confirm you're not a bot"), the app does not try to get past the check. It stops asking for audio for
  15 minutes, and for twice as long after each new refusal, up to 2 hours (`data/Blocked.kt`; another network starts over at once).
  Meanwhile the song plays in YouTube's official player (`playback/OfficialDeck.kt`, `ui/OfficialVideo.kt`, `assets/official.html`), the
  way YouTube asks: visible, at least 200 × 200, nothing in front of it, and only with the app on the screen. So the equalizer, the
  visualizers and the A-B loop do not apply to it, and some videos do not play because their owner does not allow it. Refused downloads
  are kept in `waiting-downloads.json` and tried again by themselves, also with the app closed (`data/WaitingDownloads.kt`); the clock in
  place of ⇩ takes a song out of the queue.
- WhatsApp audio (voice notes and received audio) is hidden; this can be turned off in Ajustes.
- Auto-update: reads only `https://github.com/Pokeralho/RizeTune/releases/latest/download/android-local.json` (a static file on GitHub Releases).
- Removed compared to the server app: login, chat, Jam, Connect, Blends and file upload.
- Playlist import with no server (`data/Links.kt`): paste or share a Spotify, Deezer, Apple Music or YouTube playlist / album link. Songs already on the phone link to the file; the rest stream on demand and ⇩ keeps them. Spotify playlists over 100 songs are read in full by an off-screen WebView (`data/SpotifyReader.kt`).
- Gestures (`ui/GestureLogic.kt`, `ui/Gestures.kt`): draw with two fingers on any screen. The L likes or unlikes the song that is
  playing (in the server app it sends to the chat); Settings > Gestures creates new drawings, picks what each one does, and changes
  the taps and swipes of the cover and the mini player. Strokes are compared by shape and direction, whatever their size.
- Artist and album pages (`ui/Web.kt`, `data/WebArtists.kt`): what is on the phone first, then popular songs, albums and similar artists
  from Deezer's public catalogue, played from the internet.
- Video (`ui/Watch.kt`, `ui/WatchControls.kt`, `playback/Picture.kt`): podcasts and songs that come from a video can be watched, with
  chapters, subtitles, speed and quality. Full screen adds a lock, a fill mode, double tap to skip, hold for 2×, and brightness and
  volume by sliding. Closing the player leaves a mini player; leaving the app leaves a floating window. The picture is fetched only
  while it is on the screen (up to 720p, 480p on mobile data, unless you pick another). Settings > Video turns off the mini player, the
  window or all video.
- Podcasts (`ui/Podcasts.kt`): files Android marks as podcasts and long talk episodes of the account have their own shelf and Library
  tab, stay out of the music, and go on from where they stopped. Account playlists that do not look like music are left out of Home
  (`listKind` in `data/YouTubePages.kt`); Settings can show them.
- Play when headphones connect (`playback/Headset.kt`), off by default: wired while the app is alive (Android stops the service about
  10 minutes after a pause); Bluetooth also with the app closed, which needs the "nearby devices" permission on Android 12+. The queue
  is kept in `last-queue.json` (`playback/SavedQueue.kt`) and also comes back with the play button of the headphones.
- Backup and restore of likes, playlists and history as JSON (Ajustes).
- Search radio: playing a song from Frequência continues with similar songs (that song's YouTube "Mix", resolved on the phone; offline it
  falls back to the library's Smart Radio). YouTube playlists get their own search section and play right away.
- Same look and sound layer as the server app: beat synced to what leaves the speaker (`SyncedSink` + `Spectrum`), Kagune / Espectro /
  Vinil / Warp visualizers, themed lyrics, line-by-line fill for wrapped verses, "• • •" in instrumentals with a LIVE button, landscape mode,
  mini player with swipe/flick and visualizer shortcuts. Visual language "20区 · Ink & Kakugan" ([docs/DESIGN.md](../../docs/DESIGN.md)):
  Ghoul and Human sides (Ajustes), uppercase Rajdhani for titles and labels, Inter for text.

The app's interface is in Brazilian Portuguese.

## Build

```powershell
cd apps/mobile-local; $env:JAVA_HOME="<path to JDK 17>"; ./gradlew.bat :app:assembleRelease
```

APK: `app/build/outputs/apk/release/app-release.apk`. Without the `RIZETUNE_KEYSTORE*` variables (see `app/build.gradle.kts`) the build
uses the debug key. Published versions are built by GitHub Actions (`.github/workflows/release.yml`) as `rizetune-local.apk`.
