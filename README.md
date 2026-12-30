# NaviMuse

An Android music player for **Navidrome** with **AudioMuse-AI** mixes, built so it **can't delete anything** on your server by mistake. Songs you delete go to a Trash folder on your NAS: put them back any time within 30 days.

## What it does

- **Your library:** home shelves (recently played, recently added, most played, discover), albums, artists, playlists, favourites, genres and search.
- **Looks:** a black, Tidal-style layout where album art supplies the colour: album, playlist and now-playing pages are washed in the colour of their cover. Type is Instrument Sans. A light look is in Settings.
- **Symfonium colour themes:** import colour themes made for Symfonium (from [Symfonium Styles](https://styles.symfonium.app/styles?type=color_theme), the Symfonium forum or Catppuccin) or exported from Material Theme Builder. Import the .json file, paste a Symfonium Styles link, or open a downloaded theme with NaviMuse. Symfonium's layout styles, now-playing styles and icon packs describe Symfonium's own screens, so they don't carry over.
- **Hi-Fi mode with a USB DAC** (Settings → Playback): while a DAC is plugged in, songs play as their original files with their full bit depth, and crossfade and volume matching are off. Unplugged, everything is as usual.
- **Earbud tuning** (Settings → Playback, off until you turn it on): a correction for the Sony WF-1000XM5 from [AutoEq](https://github.com/jaakkopasanen/AutoEq) (MIT licence, © Jaakko Pasanen), with three people's measurements to pick from, plus your own 10-band equalizer. It only works while the earbuds play, and changes are heard while a song plays. The sound is turned down by as much as the biggest boost, so nothing clips. While it's on, equalizer apps such as Wavelet aren't told about NaviMuse's music, so it isn't corrected twice (Wavelet's Legacy mode ignores that: leave one of them off). It's not used in Hi-Fi mode. The page, and the playing screen's audio details, also show the Bluetooth codec (LDAC, AAC…) on Android 13 or newer, once Android announces it.
- **Dolby Atmos:** Atmos and surround songs stream and download as the original file, so the phone's own Dolby decoder plays them. Atmos is mastered quieter than other music and some devices play it quieter still, so with "Same volume for every song" on, NaviMuse measures each one through the device's own decoder and turns it up to match; "Dolby Atmos volume" adds more if it's needed. "Play Dolby Atmos on this device" off plays a stereo copy instead. These are set on each device (Settings → Playback). Atmos albums are found by reading a little of one track (Navidrome can't tell an Atmos .m4a from AAC) and get a Dolby Atmos badge. A Sound effects shortcut opens the phone's equalizer and effects (Dolby Atmos on Samsung).
- **Now playing:** synced lyrics (when your files have them), the audio quality you're actually hearing, queue, song radio and similar songs.
- **Offline downloads:** download albums and playlists to play without a connection. Downloaded playlists stay in sync, and favourites can download automatically. Wi-Fi only by default. Removing a download only deletes the phone's copy.
- **Automatic updates:** the app checks this repo's Releases twice a day, downloads new versions and installs them with one tap.
- **AudioMuse-AI**, through Navidrome's AudioMuse-AI plugin:
  - **Daily Mixes** on the home screen, made the way Spotify makes them: your artists that sound alike share a mix (1 to 6 mixes, depending on how varied your listening is), with songs you know and new ones that fit them. They're made early each morning and kept on the phone, so they open at once, stay the same all day and still open offline. Each day's mixes (songs and covers) are also cached on Wi-Fi as soon as they're made, so they start instantly and play without a connection (Settings → Downloads → Cache Daily Mixes; they use up to half the cache). An album's page makes a Daily Mix from that album, kept for the day too. There's also a "Surprise mix".
  - **What you listen to:** right after signing in on a phone (a new account, or a new phone), NaviMuse asks which artists you like (and genres, if you want). Your favourites are already ticked, and the artists from your most played albums come first. The artists become your favourites on Navidrome, so every phone knows them. Daily Mixes start from them: a new account's mixes come from what it picked, and once there are plays, two of the six still do. Skip it, or change it any time in Settings → Playback → Artists and genres you like.
  - **Mixes learn from skips:** skip a song in a Daily Mix or a playlist's mix (before it would count as a play) and that mix is less likely to pick it again. Each skip counts more: about 50% less likely after one, 75% after two, 88% after three (Settings → Playback: Gentle, Normal or Strong). Letting it play takes one skip back. Each mix remembers its own skips, per account, from day to day. Skips from the app, the car, the notification and the watch all count. Forget them any time in Settings.
  - **Song radio** from any song: **Song radio** (in a song's menu, or the playing screen's menu) starts playing it at once; when it's the song playing, it keeps playing and songs like it follow. **Go to song radio** opens it as a page first, without playing.
  - **Playlist mix:** the mix button on a playlist's page makes a mix of songs that fit the whole playlist and aren't in it. It starts from 8 of its songs spread across its kinds of music and artists, and adds up how close each match is to all of them (60% of a song's score), how much you like it (favourites and plays, 25%) and how long since you heard it (15%). Each kind of music gets its share, with at most 3 songs per artist and at least 4 others between them, unless there aren't enough others. Skips and "Hide in this mix" are remembered for each playlist.
  - **Suggested songs** at the bottom of your own playlists: songs picked the same way, each with a + to add it. Refresh brings others.
  - **Similar songs**, with a match percentage for each one.
  - **Artist radio** and "sounds like" artists.
  - **Song path:** pick a start song and an end song, and get a smooth journey between them.
  - **Mood search** (optional, talks to AudioMuse-AI directly): type "calm piano for a rainy night" and get matching songs.
- **Delete playlists:** the Delete button on a playlist's page, or hold it in Playlists. Its songs stay in your library, Undo is right there, and Playlists → Recently deleted restores it for 30 days (same name, same songs in order). Only your own playlists.
- **Keep AudioMuse playlists:** AudioMuse-AI deletes every playlist ending in `_automatic` each time it runs clustering. NaviMuse marks those playlists and can save a normal copy, one at a time or all at once, so the next run leaves them alone.
- **Playback** keeps going in the background, with notification, lock-screen and Bluetooth controls. Songs start after about a second of audio, the next song is pre-loaded so skips are instant, and every song reuses one connection to your server. Songs you play, and the next ones in the queue, are cached on the phone (2 GB by default; Settings → Downloads). A song cached in full plays from the phone even on mobile data, at whatever quality it was cached. Album art is kept on the phone too (up to 512 MB), and a mix's or playlist's covers are fetched in the background when it opens, so they're there when you scroll. The queue comes back after a restart, and plays are reported to Navidrome.
- **Playlist from a title:** tap New playlist (in Playlists or the Mixes tab), name it in plain words like "Gym", "Rainy Sunday" or "Skillet and friends", and NaviMuse fills it from your library, like Tidal. With AudioMuse-AI connected it picks by how songs sound; without it, from the genres, moods and artists the title names. Take songs out, ask for new picks, then save.
- **Import from TIDAL:** in Playlists, tap Import and paste a TIDAL link (a playlist, a mix, an album, or a song or artist for its radio; or share it to NaviMuse straight from TIDAL), paste the songs one per line ("Artist - Title"), or pick a CSV a transfer service (TuneMyMusic, Soundiiz) exported from TIDAL. NaviMuse finds each song in your library and tries its file, so only songs that play get in. It shows what's missing (and what's there but won't play), and saves the rest as a new playlist. Links need your own free TIDAL developer app (Settings → TIDAL); it reads public playlists only. TIDAL only allows a few requests in a row, so when it says too many requests, NaviMuse waits as long as TIDAL asks and carries on by itself.
- **Playlists that update from TIDAL:** leave "Keep updated from TIDAL" on when saving an imported TIDAL playlist or mix, or tap the sync button on a playlist you have and paste its TIDAL link. About every four hours, and when you open the app, NaviMuse adds the songs TIDAL added: from your library, or downloaded with Tidarr first. It only adds: songs TIDAL removes stay, and songs you take out don't come back.
- **New releases by genre:** in Playlists or Mixes, pick a genre (or type one) to see TIDAL's playlists of new music, its own first. Pick one and save it, and your playlist keeps getting the new songs.
- **Download from TIDAL with Tidarr:** Search also looks on TIDAL (needs your TIDAL app, Settings → TIDAL) and lists its artists, songs and albums under your library's, with Hi-Res and Atmos marked. Tap an artist for their albums, EPs and singles on TIDAL (newest first, each downloadable), and a button for all the ones you don't have. Nothing in your library is ever sent to Tidarr (the app checks every album of that artist you have), and nothing is sent twice, so downloads don't make duplicates. Things you have already say "In library"; the rest have a download button that sends them to your [Tidarr](https://github.com/cstaelen/tidarr) (Settings → Tidarr: its address, plus its password or API key if it has a password; the key is in Tidarr's Settings → Authentication, or the file `.tidarr-api-key` in Tidarr's config folder). The button shows when it's waiting, downloading and done. When a download finishes the app asks Navidrome for a quick scan (if you're an admin) so it shows up; you can also set `NAVIDROME_URL`, `NAVIDROME_USER` and `NAVIDROME_PASSWORD` on Tidarr so it does that itself. Importing a TIDAL playlist does the same by itself: songs that aren't in your library (or whose copy won't play) go to Tidarr straight away, the import page shows how each is doing, and once Navidrome has a song it's added to the playlist you saved from that import (to the end). This keeps going after you leave the page or close the app. The app only adds downloads to Tidarr and reads its queue.
- **AI-made music:** NaviMuse doesn't check for it any more. TIDAL itself has been removing wholly AI-generated tracks since 9 December 2026 (and dropped its AI label), so there's nothing left to check and nothing to wait on before a download.
- **When Tidarr can't download something:** NaviMuse reads why from Tidarr's console and says it in plain words (TIDAL only had it in Dolby Atmos, a protected stream, TIDAL's own error…). A song Tidarr skipped because TIDAL only had it in Dolby Atmos is sent again asking for that version by itself, and one that failed because Tidarr's TIDAL sign-in stopped working waits while NaviMuse offers to sign it in again. It also asks for Tidarr's whole queue (Tidarr 1.2.10 otherwise answers with only the newest download, so the rest never looked finished).
- **Tidarr's TIDAL sign-in:** when a download fails because Tidarr's TIDAL sign-in stopped working, NaviMuse offers to sign Tidarr in to TIDAL again from the phone. TIDAL's approval page opens, you approve Tidarr like a TV, and the downloads that waited go. It's also in Settings → Tidarr. If the wait is cut off (something in front of Tidarr closing quiet connections), it says so and suggests Tidarr's home address.
- **Autoplay radio:** when the queue runs out (its last song, a single, or a one-song album), songs like it are added so the music keeps going, with no gap. They show under "Autoplay" in the queue, and "Add to queue" puts your songs before them. Off while repeat is on; turn it off in Settings → Playback.
- **Crossfade and soft pause:** the end of each song fades into the next (Settings → Playback, off to 12 seconds, 5 to start). Songs from the same album follow each other without a gap or a fade unless you turn on "Crossfade within an album", and Dolby Atmos and surround songs never crossfade. A second player carries the ending song from the cache while the main one moves on, so the queue, play reports, the car and the notification work as usual. Pausing, playing and skipping fade too (off to 2 seconds, 0.3 to start); calls and unplugged headphones still pause at once.
- **Duplicates:** Settings → Playback → Duplicates reads your library and groups the same song found more than once: an old entry and its moved copy, two copies of the same file, a single and its album version, or maybe-different versions (different lengths). The copy worth keeping is marked (lossless first, then bit rate, then album over single); play each to compare, move the others to the Trash, or mark a group "Not duplicates".
- **Delete songs (to a Trash you can undo for 30 days):** Navidrome can't delete files, so NaviMuse uses your music share on the NAS (Settings → General → Music folder (SMB); Test checks it finds your songs). "Move to Trash" in any song's menu moves the file into a `_Trash` folder in the music folder, at the same place inside it, with an empty `.ndignore` so Navidrome doesn't list it, then asks Navidrome for a quick scan. Settings → Playback → Trash shows each song with the days it has left, and puts songs back. After 30 days in the Trash a song is deleted for good (when the app next opens; turn that off under Music folder to keep everything until you empty `_Trash` yourself). Your share is only reachable at home, so a song you delete while away is hidden at once and waits under "Waiting for home Wi-Fi" on the Trash page (Keep cancels it); its file moves the next time the phone reaches the NAS: as soon as it joins Wi-Fi while NaviMuse is running (playing in the background counts), when you open the app at home, or by a check that runs on Wi-Fi every 15 minutes or so with the app closed. A notification says when it's done.
- **Songs that won't play:** when a song stops, the app first looks at what your server is sending. If Navidrome can't open the song's file (moved, renamed or deleted since its last scan), you get a note saying so and the queue moves on. If the phone can't play the format, the song switches by itself to one that plays (the original file, MP3, a lower bitrate), and the app remembers what worked.
- **Android Auto:** tabs for Mixes (today's Daily Mixes and song radio from what's playing), Recently added, Playlists and Favourites, and voice search ("play … on NaviMuse").
- **Another device in two scans:** Settings → Set up another device shows a QR code for NaviMuse's download page, and one with this phone's whole setup: the Navidrome login (or, switched off, just the server's address so the other device signs in with its own account), and whichever you tick of AudioMuse-AI, TIDAL, Tidarr, the NAS Trash folder and the settings. On the new device, tap Copy from another device on the sign-in screen (or in Settings) and scan it. The code holds passwords, so it's only shown when you ask and can't be screenshotted.
- **Several accounts:** Settings lists every Navidrome account signed in to on the phone; tap one to switch (playback stops, so plays count for the right person), add another, or remove one. Downloads and the cache are shared (same music); Daily Mixes are made for whoever is signed in.
- **Create accounts (admins):** signed in as a Navidrome admin, Settings → Create an account makes one for someone else: username, password (or Make one up), admin or not, and which libraries they see. Keep it on this phone too if you like, and show a sign-in code their phone scans (Copy from another device) to sign straight in as them, with your settings and whichever of your other logins you tick (none unless you do). Only that one create is let through, right after you tap Create; NaviMuse never changes or deletes an account.
- **Copy logins to accounts (admins):** Settings → Copy logins to accounts puts your logins on other people's phones: tick what to copy (AudioMuse-AI, TIDAL, Tidarr, the music folder, the settings), tick the accounts, and each gets its own code to scan. Every account on your Navidrome is listed. For one kept on your phone, the code signs their phone in too; the others share one code that adds the logins and leaves them signed in as themselves. Your own Navidrome login is never in these codes. Accounts on the same phone share its logins already.
- **Admin-only settings:** when the account in use isn't a Navidrome admin, Settings shows only its own account: no switching or adding accounts, no setting up or copying from other devices, and no AudioMuse-AI, TIDAL, Tidarr, music folder, Duplicates or Trash. Songs can't be moved to the Trash either. Everything about playing, downloads and looks stays. An admin can show it all on that phone with their Navidrome username and password (Settings → Admin settings); nothing is saved, and it hides again after 10 minutes or when they tap Hide. Whether an account is an admin is asked when it signs in and remembered, so it holds offline.
- **Smartwatch (Wear OS):** a NaviMuse app for the watch that works as a remote for the phone. It shows what's playing with its cover and a progress ring around the edge; it has play/pause, skip, favourite and "radio from this song" buttons, and the crown turns the volume. From the watch's Library you can shuffle your favourites, play or shuffle a playlist, or play an album you played or added lately. The music plays on the phone (and its headphones or speaker). The watch needs to be paired with the phone and NaviMuse installed on both.
- **Streaming quality** can be set separately for Wi-Fi and mobile data (original, 320, 192 or 128 kbps).
- **Home-screen icon** switches to its dark version when the app is in dark mode.

## Why it can't delete your files by mistake

Every request passes through one gate, [`SafetyGuard`](app/src/main/java/app/navimuse/net/SafetyGuard.kt), before it leaves the phone. Anything not on its short list of safe requests is refused on the phone and never reaches your server:

| Never sent | Allowed |
| --- | --- |
| `deleteShare`, `deleteUser` and every other delete, and `deletePlaylist` without your confirmation | Browsing, searching, streaming, album art |
| Deleting someone else's playlist | `deletePlaylist` for one of your own playlists, once, right after you confirm it (NaviMuse keeps its songs for 30 days to restore) |
| `createPlaylist` with a `playlistId` (this replaces an existing playlist's songs) | `createPlaylist` that makes a **new** playlist |
| `updatePlaylist` with `songIndexToRemove`, a rename or a visibility change | `updatePlaylist` that only **adds** songs |
| Playlist names ending in `_automatic` (AudioMuse-AI deletes those) | Favourites (star/unstar) and play reports (scrobble) |
| A full `startScan`, play-queue saves, user, share and radio changes | A quick `startScan`, after you move a song to the Trash or put it back |
| Anything on Navidrome's own API but signing in and reading a song | `GET /api/song/{id}`, to learn where a song's file is |
| Changing or deleting any account, or creating one you didn't confirm | `POST /api/user`, once, right after you tap Create (admins only), then giving that new account its libraries (`PUT /api/user/{id}/library`, for its id only) and reading the lists of libraries and accounts (`GET /api/library`, `GET /api/user`) |
| Deleting, overwriting or moving files anywhere else on your music share | Moving a song into `_Trash` at the same place inside it, and back out |
| Deleting anything outside `_Trash`, or a song less than 30 days in it | Deleting a song that has been in `_Trash` 30 days (by the Trash's own log), if that's on |
| Any AudioMuse-AI call except searching. Its API token is admin-level, so cleaning, clustering, analysis, delete and restore calls are all blocked | AudioMuse-AI mood search (`POST /api/clap/search`) |

On the music share ([`MusicShare`](app/src/main/java/app/navimuse/net/MusicShare.kt)), [`SafetyGuard.checkMove`](app/src/main/java/app/navimuse/net/SafetyGuard.kt) checks every move (only into the Trash and back, never onto an existing file), and `SafetyGuard.checkPurge` checks the one kind of deletion: a song inside `_Trash` whose logged time in it is at least 30 days ago. The only files the app writes are the Trash's `.ndignore` and its log of when songs went in.

Downloads are stored in the app's own storage on the phone. "Remove download" deletes that copy only. The one request that doesn't go to your server is the update check, which reads this repo's public Releases page on GitHub (turn it off under Settings → Updates).

The unit tests in [`SafetyGuardTest`](app/src/test/java/app/navimuse/SafetyGuardTest.kt) check every one of these, and they run on every build. The Safety screen in the app lists anything it blocked during the session.

## Keeping AudioMuse-AI away from your music folder

An app on your phone can't control what AudioMuse-AI does on the server, so check this part of your setup too:

- AudioMuse-AI streams each song from Navidrome into its temp folder (`TEMP_DIR`, default `/app/temp_audio`), analyses it, and deletes the copy. **At the start and end of every analysis run it empties that whole folder.** If your music is mounted at `/app/temp_audio`, or `TEMP_DIR` points at your music, it will delete your songs.
- With Navidrome, AudioMuse-AI **doesn't need your music mounted at all**. Give `/app/temp_audio` its own volume in both the flask and worker services:

  ```yaml
  environment:
    TEMP_DIR: "/app/temp_audio"
  volumes:
    - temp-audio-worker:/app/temp_audio
  ```

- If you do mount music into a container, make it read-only: `/mnt/tank/music:/music:ro`. Navidrome only needs read-only access too.

## Install

1. Open **Releases** on this repo and download the newest `navimuse-1.0.N.apk` on your phone.
2. Open it and allow installs from your browser or file manager if asked. New versions install over old ones and keep your login.
3. After that the app updates itself: when a new version is ready you get a notification and a banner on Home; tap **Install**. The first time, Android asks you to allow installs from NaviMuse.

For **Android Auto** with a sideloaded app: in the Android Auto settings on your phone, tap *Version* about ten times to turn on developer mode. Then, from the ⋮ menu, open *Developer settings* and turn on **Unknown sources**.

### On your watch

The watch app is `navimuse-watch-1.0.N.apk` on the same release. Install it on the watch with `adb`, once; it doesn't update itself, so install it again only when the release notes mention a watch change. Use the phone app from the same release or newer (the two apps share one signing key, which is what lets them talk).

1. On the watch: open Settings → System → About (the build number may be under Versions or Software info), then tap **Build number** seven times to turn on developer options.
2. Settings → Developer options: turn on **ADB debugging** and **Wireless debugging** (the watch and the computer need the same Wi-Fi). Tap **Pair new device**; it shows an address and a pairing code.
3. On the computer:

   ```sh
   adb pair 192.168.1.50:41234        # the pairing address and code from the watch
   adb connect 192.168.1.50:5555      # the address shown under Wireless debugging
   adb install navimuse-watch-1.0.N.apk
   ```

4. Open NaviMuse from the watch's app list. Turn Wireless debugging off again afterwards; it drains the battery.

Without a computer, a phone app that installs over wireless debugging (for example Bugjaeger or Wear Installer 2) does the same thing.

## Connecting

- **Navidrome:** use the address you open Navidrome with in a browser (for example `http://192.168.1.10:4533`), plus your username and password. Only `md5(password + random salt)` is sent; your password never is. It's stored encrypted with the phone's hardware keystore.
- **AudioMuse features through Navidrome** need the [AudioMuse-AI Navidrome plugin](https://github.com/NeptuneHub/AudioMuse-AI-NV-plugin), with `audiomuseai` first in `ND_AGENTS` (for example `ND_AGENTS=audiomuseai,lastfm,deezer`).
- **Mood search (optional):** under Settings → AudioMuse-AI, enter its address (for example `http://192.168.1.10:8000`) and its API token, if its login is on.
- **Away from home:** connect with a VPN such as Tailscale and use the server's VPN address.

## Building

Every push to `main` runs the tests, builds a signed release APK, and publishes it as a GitHub Release.

**Smoke test:** Actions → *Smoke test* → *Run workflow*. It starts a throwaway Navidrome with generated songs and an `_automatic` playlist, installs the app on an Android emulator, and clicks through login, library, playlists, keeping a copy, playback, search, settings and dark mode. It also checks that the server never received a delete request, except deleting the one playlist the test deletes on purpose. Screenshots and results are saved to a draft release.

To build it yourself, you need the JDK 17 and the Android SDK:

```sh
./gradlew testDebugUnitTest assembleRelease
```

That builds both apps: the phone app in `app/` and the watch app in `wear/`. The file `WatchProtocol.kt` (what the two say to each other) is in both; a test checks the copies match.

Built with Kotlin, Jetpack Compose (Material 3), Media3 (ExoPlayer, MediaLibraryService and offline downloads), OkHttp, Coil and WorkManager. Requires Android 8.0 or newer.

The typeface is [Instrument Sans](https://github.com/Instrument/instrument-sans), under the SIL Open Font License ([`licenses/InstrumentSans-OFL.txt`](licenses/InstrumentSans-OFL.txt)).
