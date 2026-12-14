# Crosstune

Open a link from any service in the app you listen on, name the song playing nearby, and follow its lyrics and chords. Learn the words, and practice them with the music.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Dreams Come True by S.E.S. resolved from Apple Music, ready to open in YouTube Music" width="200">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="The City Pop playlist from Deezer, with every song, ready to play in YouTube Music" width="200">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Choosing which app opens the song, with app icons" width="200">
</p>

## ⬇️ Install

Needs Android 8.0 or newer.

- [Google Play](https://play.google.com/store/apps/details?id=com.astrovm.crosstune).
- Or the APK from [Releases](https://github.com/astrovm/crosstune/releases). Add `https://github.com/astrovm/crosstune` to [Obtainium](https://github.com/ImranR98/Obtainium) for updates.

## 🚀 Set up

Pasting or sharing a link to Crosstune works with no setup. Under the link field, Crosstune lists what Android has to allow:

1. **Allow links in Crosstune**, so music links you tap in any app open here.
2. **Let lyrics follow your music**, so the words of what's playing show in time.
3. Tap one to open Android's settings, with a small guide to each step. With [Shizuku](https://shizuku.rikka.app) or root on Android 12 or newer, **Fix all** does it in one tap.

Links from Spotify, YouTube Music, Apple Music, Deezer and TIDAL open here from the start. Turn on YouTube in **Settings** → **Open links from**. SoundCloud, Bandcamp, Audiomack, Presto Music, Invidious and Piped links open here when shared or pasted.

The first app you pick on a song is where songs play from then on. Change it in **Settings**. Anything left to allow later shows as **Things to fix** on the main screen.

## Features

- **Tap and go.** A link from one service opens in another, at the exact song, album or artist when the app supports it: Spotify to YouTube Music, Apple Music to Deezer, TIDAL to Apple Music. If a store that names a song fails, Crosstune can check the same YouTube Music song in the artist's script.
- **Choose where.** Pick your music app once, or one per service. Patched builds of YouTube and YouTube Music, as ReVanced, RVX, Morphe and others, count as apps of their own. Or add any site with a search URL like `https://example.com/search?q={query}`.
- **Not in the app you picked?** Crosstune says so, then opens the song where it's from or searches anyway. Choose in **Settings** → **When a song isn't found**. A song from Recent, a playlist or a widget asks which; tick **Don't ask again** to keep the answer.
- **Playlists and albums.** See their songs and open any one, or play them all, in order or shuffled, in YouTube Music, YouTube, TIDAL or Spotify. For TIDAL, Crosstune looks up each recording and plays it by its TIDAL track ID. If the lookup finds no track, TIDAL searches by name and can play another version. Spotify pauses between songs while the phone is locked. On a phone with no screen lock, **Wake for Spotify's next song** in **Settings** keeps it going.
- **Recent.** Search your recent songs, and swipe one away to remove it.
- **Play and stay.** **Play** a song in your music app, or **Search** for it there, for another version or to start it yourself. With **When I open a link** set to **Show it in Crosstune** in **Settings**, **Search** comes first. The icons beside it search for it, or open it there without playing it. If the app already has it paused partway through, **Play** resumes it there. An app that can't start it in the background, as Spotify or Audiomack, opens on the song, and Crosstune comes back once it plays, when it may show over other apps. An app that stops once left, as YouTube Music and YouTube without Premium, is brought back in front if it still has the song in the same playback session. If the app drops the song or the phone locks, Crosstune leaves it alone. A song paused in the app before Crosstune comes back stays paused; a pause in the first 3 seconds after is taken as the app's own stop and played again. Spotify can say an ad is playing a moment before it marks it as one, so a song paused in its first half second of play there is come back to if it plays again within 12 seconds of being opened, or once it plays after an ad that comes next; otherwise Spotify is left in front. When Crosstune may show over other apps, it covers it with the words instead. An app that plays an ad first stays in front until the song starts. YouTube Music without Premium plays its ads under the next song's name, and YouTube without Premium under the video's. When the song's length is unknown, Crosstune can follow those ads as the song. When it sees playback reach the ad's length and the next item start, it re-times its own clock to that start. It doesn't restart anything in YouTube Music. An ad an app marks as one, as Spotify's free plan does, is no song: Crosstune doesn't show it, look it up or name it, and follows the song after it. In a Spotify sponsored session, where Spotify thanks the sponsor in place of the artist, Crosstune takes the song and its artists from the title. Only Spotify's English wording is read so far. An app that plays nothing, as one that asks you to sign in, stays in front. Amazon Music and Bandcamp only open a search. Presto Music opens a search for songs. Control what's playing from Crosstune's own player: pause, skip, seek, shuffle, repeat, like, what's up next and a sleep timer. If an app reports an error on the same song within 3 seconds of Crosstune asking it to repeat one song, as Spotify without Premium does, Crosstune asks it to turn repeat off and doesn't ask it to repeat one song again until Crosstune restarts. If the song was playing, Crosstune then presses play, once the request to turn repeat off has been sent; the app may not have taken it yet. What's playing waits in a bar on the home screen. Swipe up for the player, up again for the words. When a song is marked as instrumental, the player previews its lyrics after Crosstune hears singing while the lyrics are open.
- **Name that song.** Crosstune listens for up to 12 seconds and shows the song Shazam finds. It also does this by itself when your music app's search can't find what a player says it plays, or the player gives only a title, like a browser tab's. Or type a song's name.
- **Names what the radio plays.** When an app shows only a station's name, a file's or a video's, Crosstune names the song by ear while it's open with that app's bar showing, once you allowed the microphone. For Radio Garden, it checks the station's text with Apple Music and keeps a confirmed title through gaps in that text. If the text stays the same and the microphone is allowed, Crosstune listens to check the title after the song's length plus 10 seconds from when it first saw the text. A matching listen puts the next check one track length later. Without fresh evidence, the title expires after twice the song's length, even while the bar is hidden. When the length is unknown, Crosstune uses 90 seconds as the track length. It checks at 90 seconds and expires the title after 180 seconds without fresh evidence. It hears the phone's own sound, more cleanly with Shizuku or root, and uses the microphone only when the phone won't share its sound, on any speaker, car or headphones. Tap the bar to open the song while it's still playing. A song heard only through the microphone isn't opened, as it may be another one in the room, as through headphones. Simple Radio's stations show, and are named by ear, even when it doesn't report playback state.
- **Lyrics in time.** The words follow your music app, even one on your computer through KDE Connect, or Crosstune listens along. Listening along, it follows the next song it hears. If it hears a remix or another version before the song should be over, it waits to hear that version again at the expected place before changing the words. When your app goes on to something that names no song, as a video with no artist, the words close to the player, which shows it by its title. If the same app names a song within five minutes of the words closing, as after an ad or a station's talk, and the player is still open, the new words open. If Crosstune is out of sight, the words open only if you return within those same five minutes. Words floating over other apps stay until the next song instead. On Radio Garden, Crosstune listens for the position in the song and follows the next song the station names and Apple Music confirms. Each line lights a moment before it's sung. Set how early with **Show lines early**, under **More** in the **Readings and translation** menu over the words. Tap a line to jump there, resize the words, and fix the timing by tapping the line you hear. Timing you fix stays with that recording. It stays when the words come back spelled another way, as long as each line has the same time, unless the words borrowed their times from another site. When the words were timed for a recording of another length, as a live take or a radio edit, the timing opens by itself, once for each song. In big type on a narrow screen, a line with a word too wide for it is made smaller, down to half its size, so the word stays whole. A word too long even then breaks where it runs out of room, with a hyphen where Android finds one.
- **Chords.** Chord sheets over the words, with the capo, lined up letter by letter.
- **Offline.** **Download** on a song, album or playlist keeps its lyrics, translation, chords and cover, on an unmetered network. It also likes each song in Spotify, YouTube Music or TIDAL, so that app can download it too. **Download in your music app too** in **Settings** → **Offline** turns that off, and the same page sets how much room offline songs may take.
- **Timing that fits the recording.** Lyrics listen briefly to line up with a live take, a video or another release. On phones with 3 GB of memory or more, they hear the singing and move each line to where it's sung, and time lyrics that came with no timing. This runs on your phone with [whisper.cpp](https://github.com/ggml-org/whisper.cpp), whose 32 MB model downloads once, on an unmetered network, or on a metered one if you ask.
- **Report a problem.** Wrong words or timing? One tap in the lyrics sends it to the developer. Say yes once, and Crosstune reports songs with missing lyrics, timing or chords by itself. It listens for singing first, so an instrumental isn't reported, and lyrics found for what looks like an instrumental show once someone sings. Turn it off in **Settings**.
- **Floating lyrics.** Float them over any app.
- **MilkDrop visuals.** 150 [projectM](https://github.com/projectM-visualizer/projectm) visuals behind the lyrics, moving to what your phone plays. Pick which show in **Settings** → **Visuals**.
- **Learn the words.** Kana, pinyin, romaji and any other script in Latin letters under each line, translations, and the meaning of any word. For Japanese, a 46 MB UniDic dictionary downloads once, on an unmetered network, for rarer kanji. While Crosstune lines timed Japanese lyrics up with the singing, it can also pick between readings of the same word. Readings supplied by the lyrics or UtaTen take priority. A reading looks wrong? Flag it on the word.
- **Practice with the music.** Save lines and they come back as cards: rate each **Again**, **Hard**, **Good** or **Easy**. A card plays its line in the music app that has the song open, or in a small YouTube player, and you stay in Crosstune. If an older card has no audio because a line repeats, hold the line you want in the timed lyrics and tap **Use this timing**. Tap the bell for a daily reminder of the cards due.
- **ChatGPT, if you have it.** Sign in to translate whole songs, explain a line or a song, find the words worth learning, and find songs by describing them.
- **On your TV.** Runs on Android TV and Google TV too: what's playing, its lyrics and visuals on the big screen, all with the remote. **Play** opens a song in YouTube with its lyrics over it.
- **Your colors.** Light or dark, your wallpaper's colors, and pure black for OLED screens.
- **Shortcuts.** One-tap paste, home screen widgets, Quick Settings tiles and a long-press shortcut on the app icon.
- **No tracking.** Drops tracking bits like `?si=` from links.
- **16 languages.** Follows your phone, or pick one in Settings. On Android 8 to 12, the widget picker, the Quick Settings editor, the name under **Notification access** and the **Open copied link** shortcut use the phone’s language. The tile updates when you open Quick Settings. Notification channels follow your choice, but a notice already on screen can keep its old language until it’s posted again.
- **On your computer.** The [browser extension](extension), for Chrome, Edge, Brave and Firefox, opens music links in the service you pick, and shows the lyrics of what's playing on a music site in its side panel, translated or in Latin letters if you like.

## Supported links

| Service | Reads | Exact match |
| --- | --- | --- |
| Spotify | Songs, albums, artists, playlists, `spotify.link`, `spotify:` URIs, track IDs | Songs |
| YouTube Music | Songs, videos and playlists | Songs, albums, artists |
| YouTube | Videos, Shorts, live streams, playlists, `youtu.be` | Songs |
| Apple Music | Songs, albums, artists, playlists | Songs, albums, artists |
| Deezer | Songs, albums, artists, playlists, `link.deezer.com` | Songs, albums, artists |
| TIDAL | Songs, albums, artists, playlists | Songs, albums, artists |
| SoundCloud | Tracks, artists, sets, `on.soundcloud.com` | Songs, albums, verified artists |
| Bandcamp | Tracks, albums | Songs, albums |
| Audiomack | Songs, albums, playlists | Songs, albums, verified artists |
| Amazon Music | Can't read its links | Search |
| Qobuz | Can't read its links | Songs, albums |
| Presto Music | Albums, shop products | Albums, search |

Songs shared from Pixel **Now Playing**, **Shazam** links and songs shared from Google's search work too. "Search" means Crosstune opens a search for the title and artist. TIDAL's own search needs an account, so Crosstune finds a song there by the ISRC Deezer gives for it, an album by its barcode, and an artist by one of their songs. For a Deezer song link, Crosstune tries the link's own ISRC first. If that recording is missing, it looks for other releases by name. It skips songs marked as the opposite edition, clean or explicit. An album opens in the link's own edition, explicit or clean, when the link says which, as Deezer, Apple Music and Spotify links do. A Spotify album says it's explicit when a song its embed page lists is, and clean only when that page lists as many songs as the album's page says it has, at least one, and each says it's clean. The embed page lists 100 songs at most, so a clean album of more than 100 songs says no edition, as does one whose page doesn't say how many it has. When TIDAL doesn't have the link's edition, Crosstune can open the other one. When the link's service fails to say which edition it is, Crosstune doesn't open the album itself on TIDAL until it can. Of the matching releases on TIDAL, Crosstune opens the most played one, usually the song's own album, not a compilation. What Deezer doesn't have, or TIDAL doesn't have under Deezer's code, opens TIDAL's search. So does an artist who shares their name with another artist on Deezer, unless the link comes from Deezer. But when one artist of the name has at least 100 times the fans of each other one on Deezer, Crosstune opens that artist. So a link from another app to a far less known artist of the same name opens the famous one. When Deezer doesn't settle the artist, or its song search and artist search point at different artists, an artist link from Spotify, Apple Music or YouTube Music is looked up on MusicBrainz, which links an artist to their pages on other services. When Deezer's artist search fails or finds no one, so its song search alone would say who, the link and the songs are looked up at once. MusicBrainz's artist wins when it comes within 3 seconds, counted from the lookup's start, and else the songs decide in the time left. A TIDAL artist with such a link has 12 seconds, not the usual 5, as a busy MusicBrainz is asked again. Crosstune takes that link only when MusicBrainz keeps it as the artist's own current page and gives the same name. It then asks TIDAL by the ISRCs of up to three recordings credited to that artist alone, and opens the artist only when TIDAL names the same one for each. Without that link on MusicBrainz, with TIDAL naming someone else, or with MusicBrainz still busy, TIDAL's search opens. Crosstune asks MusicBrainz at most once a second. When MusicBrainz says it's busy, Crosstune asks again up to three more times, after 1.1, 2.2 and then 4.4 seconds, or after longer when MusicBrainz asks for longer: up to an hour when it gives seconds, and up to a minute when it gives a date, as a date is read against the device's clock. When it gives no time, Crosstune waits at least 2 seconds. That limit holds for each phone and for each browser with the extension, not across them; MusicBrainz counts by address. The app names itself in its User-Agent. Chrome doesn't let an extension set one, so the extension also names itself in each request, with MusicBrainz's `client` parameter. Bandcamp's app can only search, so there it opens a search for the song, with no **Play**. Presto Music opens an album directly when it can check all the results and find one release with the same title, edition and lead artist. Otherwise it opens a search. For a song, that search lists the albums the song is on.

## 🛠️ Troubleshooting

**Links still open in another app.**
Turn the service on in **Settings** → **Open links from**. Then in Android, go to **Settings** → **Apps** → **Crosstune** → **Open by default** → **Add link** and turn on its links.

**I got a search, not the song.**
Crosstune found no confident match. Choose what happens then in **Settings** → **When a song isn't found**.

**Lyrics are missing for a local music file.**
Crosstune tries two more lookups for a local file:

- When the file's title ends in a video tag, such as (Lyric Video) or (Official Video), it looks up the artist credit and song named in that title on LRCLIB, even if the player shows a different credit.
- When the title reads "Artist - Word X Word", with the artist the player shows, the words found have no times, and the song's length is known, it searches YouTube Music for a release listed under the initials, such as "W X T". When that release is as long, it times the lines that match. Other lines stay untimed.

**The speech model or Japanese dictionary download stopped.**
If the connection drops, Crosstune can resume the download for up to seven days, even after you close the app. If the server sends the whole file again, Crosstune starts over. It checks the complete file before using it.

**An older Japanese line still shows its old reading.**
Open the song to refresh its readings. Lines you edited by hand are left alone.

**Practice reminders arrive late.**
In **Settings** → **Practice**, use **Allow exact time**. Without it, Android can hold a reminder.

## Privacy

- No account, analytics or ads. Your history stays on your phone.
- Naming a song sends Shazam a fingerprint of the sound, never the audio. Lining lyrics up with the singing and picking Japanese readings by ear happen on your phone.
- Covers kept on your phone are asked for again from where they came from about once a week, on Wi-Fi only, in case the picture changed. The ask carries only the date the server gave the cover, never an ETag, which a server can make different for each phone. A server that gives no date, as YouTube's thumbnails don't, sends the whole cover again, 10 to 30 KB, and Crosstune compares it with the one it has. The widget asks too, when it updates, so a changed cover shows there without opening the app.
- A song's title and artist go to the music services that find and open it, and to lyrics, chords and translation sites. Deezer can also receive the artist's name alone to identify the artist. For TIDAL, the title and artist go to Deezer's search instead, and TIDAL gets the song's ISRC or the album's barcode. For a TIDAL artist that Deezer doesn't settle, MusicBrainz gets the artist link's address, then that artist's MusicBrainz ID to find their recordings, and TIDAL gets up to three of those recordings' ISRCs. MusicBrainz may receive the artist’s name to check the artist’s other names. Apple may also receive a search result’s title and artist to check whether it is the same recording. To find an album in Presto Music, the Android app sends the album's title and artist to Presto Music's search API. When Apple's regional search finds no match or fails, Crosstune can send the title and artist to Apple's US store. For Radio Garden, Crosstune splits the station's now-playing text into a title and an artist and sends those parts to Apple Music. The text usually describes a song. The station can supply other text in those fields.
- When an Apple Music album could match several editions on Deezer or TIDAL, the app and browser extension may send Apple each edition’s barcode from Deezer and the Apple store’s country code.
- To find a song on Spotify, the Android app sends the title and artist to ListenBrainz. For a Deezer track, the app can send the original track ID to Deezer for the full list of artists. It can then send the title and both names to ListenBrainz. To find an artist's Spotify page, it can send MusicBrainz the artist's name, then their MusicBrainz ID. It can do this for a second lead artist too. To find the album, it can send MusicBrainz the song title and artist. It compares recording codes (ISRCs) on your phone and sends the matching MusicBrainz recording ID back to MusicBrainz for release links. The app reads public Spotify pages for songs, artists and albums.
- To match a song on YouTube or YouTube Music, the Android app can check how Apple lists the title and artist in other regions. It sends Apple the song's Apple Music ID and the store's country code (JP, KR, TW, HK, CN or US). If it still can't confirm the artist's name, it can send the artist's Apple Music ID with the code of a store that uses the same writing system as the name (JP, KR, TW, HK or CN).
- While looking for lyrics, the Android app may send the artist's name to Apple's US store to check whether the song is likely instrumental. If no lyrics turn up and artists with the same name tie across genres, it may send Apple the artist's Apple Music ID and the US store code to check the genres of up to ten albums.
- For local music files, lyrics lookup can send LRCLIB the song and artist named in a file title ending in a video tag like (Lyric Video). For a file title like "Artist - Word X Word", it can send YouTube Music the song title's initials and the artist.
- Lines you translate go to Google Translate, or to MyMemory, and a word you look up goes to them or to Wiktionary. Signed in with ChatGPT, a word you look up goes to OpenAI with its line. Without ChatGPT, or when its answer is empty or fails, a Japanese word the app's dictionary has with the reading shown goes to the translator as that reading's English meaning instead, and other words go as before. This follows the language you translate into, not the app's: into English, nothing goes to a translator for that word, and into Japanese, it goes as before.
- Signed in with ChatGPT, the AI features send OpenAI the song, its lyrics and what you ask.
- The [browser extension](extension) sends the developer nothing. For Spotify, it sends the song title and artist to ListenBrainz and reads public Spotify song pages. For other destinations, it sends the title and artist to the same services as the app. It also sends them to LRCLIB, YouTube Music, NetEase Cloud Music, Letras and Genius, but only while the lyrics panel is open. Like the app, for a TIDAL artist that Deezer doesn't settle, it sends the artist link's address and the artist's MusicBrainz ID to MusicBrainz, and up to three recording ISRCs to TIDAL. With translation turned on in the panel, the lines go to Google Translate, or to MyMemory. A line your browser is sure is in your language isn't sent. A line it can't tell is sent, even if it's in your language. Latin letters are worked out in your browser.
- Crosstune's only server gets the problem reports you send or turn on. If you mark a reading wrong and tap **Send**, the report can include the kana picked from the singing and its `whisper` source. It never includes the audio or model scores. Until you decide about automatic reports, a report for singing heard far from the lyrics waits on your phone. Only the latest 20 problems found are kept. The server keeps no IP address and deletes each report after 180 days.

The full [privacy policy](https://crosstune.cc/privacy/) names every service and what each report carries.

<details>
<summary><b>Verify your download</b></summary>

Release APKs are signed with this certificate. Its SHA-256 fingerprint is also listed on each release:

```text
64:EC:D5:52:E3:4B:B4:15:8A:04:6B:DE:1B:BD:BC:C9:04:23:9D:59:33:CF:74:C4:62:B6:FD:02:A7:B0:F6:FA
```

</details>

## Building

Crosstune builds with the Android SDK and JDK 17 or newer, from a clone with its submodules.
The commands are in [AGENTS.md](AGENTS.md#commands), and how to build, test and release it is in [CONTRIBUTING.md](CONTRIBUTING.md).

Crosstune is licensed under the [GNU General Public License v3.0 only](LICENSE) (GPL-3.0-only).

Crosstune includes, or downloads when it's needed, these works by others. The app lists them in its language, with each license's full text as published, in **Settings** → **About** → **Licenses**, from [`notices.txt`](app/src/main/resources/com/astrovm/crosstune/notices/notices.txt). Rebuild the app from the cloned source to replace projectM with a changed copy.

| Work | By | License |
| --- | --- | --- |
| [JMdict](https://www.edrdg.org/dokuwiki/doku.php?id=wiki_index.php_jmdict-edict_dictionary_project) | Electronic Dictionary Research and Development Group | CC BY-SA 4.0 |
| [Kuromoji](https://github.com/atilika/kuromoji) | Atilika Inc. and contributors | Apache License 2.0 |
| [IPADIC](https://github.com/atilika/kuromoji) | Nara Institute of Science and Technology (NAIST), with entries from ICOT Free Software | NAIST and ICOT licence |
| [UniDic](https://repo1.maven.org/maven2/com/atilika/kuromoji/kuromoji-unidic/0.9.0/) | The UniDic Consortium | BSD 3-Clause License |
| [projectM](https://github.com/projectM-visualizer/projectm) | The projectM Team | GNU LGPL 2.1 or later |
| [MilkDrop's FFT](https://github.com/projectM-visualizer/projectm/blob/v4.1.8/src/libprojectM/Audio/MilkdropFFT.cpp) | Nullsoft, Inc. | BSD 3-Clause License |
| [projectM's expression parser](https://github.com/projectM-visualizer/projectm-eval) | The projectM Team | MIT License |
| [HLSLParser](https://github.com/projectM-visualizer/projectm/tree/v4.1.8/vendor/hlslparser) | Unknown Worlds Entertainment, Inc. | MIT License |
| [OpenGL Mathematics (GLM)](https://github.com/g-truc/glm) | G-Truc Creation | MIT License |
| [SOIL2](https://github.com/SpartanJ/SOIL2) | Martín Lucas Golini and Jonathan Dummer | Public domain, and MIT License |
| [stb_image and stb_image_write](https://github.com/nothings/stb) | Sean Barrett and contributors | Public domain |
| [Independent JPEG Group's JPEG software](https://www.ijg.org/) | Thomas G. Lane and the Independent JPEG Group | IJG License |
| [ETC1 texture code](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/main/opengl/libs/ETC1/etc1.cpp) | Google Inc. | Apache License 2.0 |
| [PowerVR SDK texture decompressor](https://github.com/powervr-graphics/Native_SDK) | Imagination Technologies Ltd. | MIT License |
| [SDL](https://github.com/libsdl-org/SDL) | Sam Lantinga | zlib License |
| [MilkDrop presets](https://github.com/projectM-visualizer/presets-cream-of-the-crop) | Their authors, named in each preset's name | None stated |
| [MilkDrop textures](https://github.com/projectM-visualizer/presets-milkdrop-texture-pack) | Their authors, from MilkDrop and its presets | None stated |
| [whisper.cpp and ggml](https://github.com/ggml-org/whisper.cpp) | The ggml authors | MIT License |
| [YaRN](https://github.com/jquesnelle/yarn) | Jeffrey Quesnelle and Bowen Peng | MIT License |
| [Arm Optimized Routines](https://github.com/ARM-software/optimized-routines) | Arm Limited | MIT License |
| [Whisper](https://github.com/openai/whisper) | OpenAI | MIT License |
| [LLVM libc++, libc++abi, libunwind, compiler-rt and clang's headers](https://github.com/llvm/llvm-project) | The LLVM Project | Apache License 2.0 with LLVM Exceptions |
| [Android's C library headers](https://android.googlesource.com/platform/bionic) | The Android Open Source Project and others | BSD and Apache License 2.0 |
| [Material Symbols and Material Icons](https://github.com/google/material-design-icons) | Google | Apache License 2.0 |
| [Simple Icons](https://github.com/simple-icons/simple-icons) | Simple Icons contributors | CC0 1.0 |
| [Roboto](https://github.com/googlefonts/roboto-classic) | The Roboto Project Authors | SIL Open Font License 1.1 |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) | RikkaW | MIT License |
| [OkHttp and Okio](https://github.com/square/okhttp) | Square, Inc. | Apache License 2.0 |
| [Guava](https://github.com/google/guava) | The Guava Authors | Apache License 2.0 |
| [Error Prone and J2ObjC annotations](https://github.com/google/error-prone) | Google | Apache License 2.0 |
| [JSpecify](https://github.com/jspecify/jspecify) | The JSpecify Authors | Apache License 2.0 |
| [AndroidX, Jetpack Compose and Media3](https://android.googlesource.com/platform/frameworks/support) | The Android Open Source Project | Apache License 2.0 |
| [Protocol Buffers](https://github.com/protocolbuffers/protobuf) | Google Inc. | BSD 3-Clause License |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | JetBrains s.r.o. and the Android Open Source Project | Apache License 2.0 |
| [Kotlin and kotlinx.coroutines](https://github.com/JetBrains/kotlin) | JetBrains s.r.o. and Kotlin Programming Language contributors | Apache License 2.0 |
| [Reorderable](https://github.com/Calvin-LL/Reorderable) | Calvin Liang | Apache License 2.0 |

The Japanese word readings in [`jmdict-readings.txt`](app/src/main/resources/com/astrovm/crosstune/jmdict-readings.txt), the words in kana in [`old-kana.txt`](app/src/main/resources/com/astrovm/crosstune/old-kana.txt), the shifted words in [`shifted-words.txt`](app/src/main/resources/com/astrovm/crosstune/shifted-words.txt), the common words in [`common-split-words.txt`](app/src/main/resources/com/astrovm/crosstune/common-split-words.txt), and the meanings in [`jmdict-meanings.txt`](app/src/main/resources/com/astrovm/crosstune/jmdict-meanings.txt) are made from [JMdict](https://www.edrdg.org/dokuwiki/doku.php?id=wiki_index.php_jmdict-edict_dictionary_project) by the Electronic Dictionary Research and Development Group, under the [Group's licence](https://www.edrdg.org/edrdg/licence.html), and changed. The readings: words of two or more kanji, and words with one kanji followed by る or るる, that JMdict reads one way where Crosstune reads them otherwise. The words in kana: common words with い, う or お after their first kana, words with ひ, ふ or ほ there that are no old spelling, and common words with small kana for word searches. The shifted words: common nouns in -ae and colloquial い adjectives in kana, to know おめえ as お前 and うぜえ as うざい. The common words: nouns and verbs for comparing word boundaries. The meanings include the first English glosses of common words whose readings are different words, and of 上手 and 一枚上手. All are under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) too.

[`ambiguous-readings.txt`](app/src/main/resources/com/astrovm/crosstune/ambiguous-readings.txt) is also made from JMdict and licensed under CC BY-SA 4.0. It groups common readings of words with the same kanji and different kana endings, for comparing them against the singing.
