# Crosstune user guide

[Get the app](README.md) · [Supported links](#supported-links) · [Playback](#playback) · [Lyrics](#lyrics-and-chords) · [Practice](#learn-the-words) · [Offline use](#offline-use) · [Troubleshooting](#troubleshooting)

## Set up

Share or paste a music link to try Crosstune. You can also type a song name or tap the microphone. The first app you choose for a song becomes your default.

To open links automatically or follow a song already playing, use the prompts below the link field. You can return to them under **Things to fix**.

| To | Choose | What Android allows |
| --- | --- | --- |
| Open a link you tap in another app | **Allow links in Crosstune** | Open supported web addresses |
| Show lyrics in time with your player | **Let lyrics follow your music** | Read the song and playback position through notification access |
| Show lyrics over your music app | **Floating lyrics** | Display over other apps |

Each prompt opens the Android setting you need. On Android 12 or newer, **Fix all** can handle setup with [Shizuku](https://shizuku.rikka.app) or root. Both are optional.

In **Settings**, choose from 16 languages or follow your device language. You can use light or dark mode, match your wallpaper or choose pure black for an OLED screen.

For quick access, add a home screen widget or a Quick Settings tile, or press and hold the app icon.

For APK updates, add `https://github.com/astrovm/crosstune` to [Obtainium](https://github.com/ImranR98/Obtainium).

## Supported links

Crosstune opens links from Spotify, YouTube Music, Apple Music, Deezer and TIDAL by default. Turn on YouTube in **Settings** → **Open links from**. Share or paste links from SoundCloud, Bandcamp, Audiomack, Presto Music, Invidious and Piped. You can also share songs from Pixel **Now Playing**, Shazam and Google search.

A direct match opens the item in the destination service. A search opens that service’s results for the title and artist.

| Service | Links you can share | Direct matches |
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
| Amazon Music | No incoming links | Search |
| Qobuz | No incoming links | Songs, albums |
| Presto Music | Albums, shop products | Albums, search |

In **Settings**, choose one app for everything or a different app for each service. ReVanced, RVX and Morphe builds appear separately. To add a search site, use a URL like `https://example.com/search?q={query}`.

If a song is missing, choose whether to search or open the original in **Settings** → **When a song isn't found**. When asked from **Recent**, a playlist or a widget, select **Don't ask again** to save your answer.

### How matching works

- **YouTube Music.** When a store lookup fails, Crosstune can check the same result in the artist’s writing system.
- **TIDAL.** Crosstune uses recording codes (ISRCs) and album barcodes from Deezer. A Deezer track’s own code comes first. If it fails, Crosstune checks other releases by name and skips songs marked as the opposite edition. When several recordings match, it favors the most played one.
- **Clean and explicit albums.** Crosstune checks the linked edition when available. If TIDAL lacks that edition, the other one may open. If the source lookup fails, Crosstune waits for edition information before opening the album directly. Spotify’s preview lists up to 100 songs. One explicit song identifies the explicit edition. A clean edition needs a complete, nonempty list of clean songs.
- **Artists with the same name.** For TIDAL, a Deezer artist link identifies the artist. A name alone can favor a namesake with at least 100 times as many fans as every other match. When the evidence conflicts, Crosstune can check the original artist link with MusicBrainz. An uncertain result opens a search.
- **Bandcamp and Presto Music.** Bandcamp’s Android app opens a search. Presto opens an album when one result matches the title, edition and lead artist. Searching for a song lists the albums that contain it.

<details>
<summary>MusicBrainz checks and retry times</summary>

For an artist link from Spotify, Apple Music or YouTube Music, Crosstune checks whether MusicBrainz lists that link as the artist’s current page under the same name. It then checks up to three recordings credited to that artist alone. TIDAL must name the same artist for each.

If Deezer’s artist search fails or finds nobody, Crosstune checks the link and the songs in parallel. A MusicBrainz answer within three seconds takes priority. Otherwise the songs decide. These artist links have a 12-second lookup window instead of the usual five seconds.

Each phone makes at most one MusicBrainz request per second. In a browser, so do the links and the lyrics panel, each on its own. MusicBrainz counts requests by address. Crosstune can retry three times, after 1.1, 2.2 and 4.4 seconds. Without a retry time, the minimum wait is two seconds. A longer requested wait can last up to an hour when given in seconds, or a minute when given as a date. The app identifies itself in its User-Agent. The extension also sends the MusicBrainz `client` parameter.

</details>

## Playback

Tap **Play** to start or resume a song. **Search** lets you choose a different recording. **Open** takes you to the song without starting it. To see **Search** first, set **Settings** → **When I open a link** to **Show it in Crosstune**.

Swipe up on the now-playing bar for the player. Swipe up again for lyrics. The controls depend on your music app and can include seeking, skipping, shuffle, repeat, likes, the queue and a sleep timer. In **Recent**, search for a song or swipe it away to remove it.

Open an album or playlist to choose one song, play in order or shuffle in YouTube Music, YouTube, TIDAL or Spotify.

- **Spotify** pauses between songs while the phone is locked. On phones without a screen lock, **Settings** → **Wake for Spotify's next song** keeps the queue moving.
- **TIDAL** plays each match by track ID. A search by name can play another version if the lookup finds no track.
- **Android TV and Google TV** work with the remote. **Play** opens YouTube with lyrics over the video.
- **On a computer**, KDE Connect can share playback with Android. The [browser extension](extension) opens links in your preferred service and shows translated or romanized lyrics in Chrome, Edge, Brave and Firefox.

<details>
<summary>Why a player stays on screen, returns or resumes</summary>

Some apps must open in front to start playback. Crosstune returns when the song starts if it can display over other apps. An app waiting for sign-in stays in front. If a player stops in the background, Crosstune can bring it back while the same session still has the song. It stops trying when the phone locks or the song disappears.

A pause before Crosstune returns stays paused. A pause in the first three seconds after it returns can look like the app stopped playback, so Crosstune may resume it. If Spotify pauses in the first half-second, Crosstune waits up to 12 seconds from opening the song for playback to resume, or waits for an intervening ad to finish.

Crosstune skips ads the player identifies. YouTube and YouTube Music can show the next title during an ad. With no known song length, lyrics can start early. When Crosstune detects the transition, it resets its own clock and leaves playback alone. Crosstune recognizes Spotify’s sponsored-session credits in English, Spanish and Japanese.

If an app reports an error on the same song within three seconds of enabling repeat-one, Crosstune asks it to turn repeat off and resumes a previously playing song. It avoids repeat-one in that app until Crosstune restarts.

</details>

## Identify a song

Tap the microphone to listen for up to 12 seconds. Shazam identifies the song from a fingerprint. Crosstune can also listen when the player shows only a title, station or filename, or when the music app cannot find the reported song.

With microphone permission, Crosstune can identify music while the app is open and the player bar is visible. It tries device audio first. If Android won’t share that audio, it uses the microphone. A room microphone can pick up another source, so Crosstune won’t automatically open a song heard only that way.

**Radio Garden** checks the station’s title and artist with Apple Music. Crosstune checks a stale title by ear after the song length plus ten seconds. A matching listen delays the next check by one song length. Without fresh evidence the title expires after two song lengths. For unknown lengths, the first check is at 90 seconds and expiry at 180. **Simple Radio** can show the station even when it reports no playback state.

## Lyrics and chords

- Tap a timed line to jump to it. Chords appear above the words, with the capo setting where available.
- To change when lines light up, open **Readings and translation** → **More** → **Show lines early**.
- If the words drift, open **Fix the timing** and tap the line you hear. Corrections stay with that recording. A live version or radio edit with a different duration can prompt you to adjust it.
- Float lyrics over another app, or choose visual effects in **Settings** → **Visuals**. On a narrow screen, long words shrink down to half size before they wrap.
- To report missing or incorrect lyrics, chords or timing, use **Report a problem**. Automatic reports are optional. You can turn them off in **Settings**.

On phones with at least 3 GB of memory, [whisper.cpp](https://github.com/ggml-org/whisper.cpp) can align lyrics to the singing, even when the lyrics have no timestamps. The 32 MB model downloads once on an unmetered connection unless you choose to use mobile data.

<details>
<summary>When the music changes</summary>

While listening along, Crosstune waits for a second consistent hearing before switching to a remix or another version early. A song marked as instrumental can show lyrics once Crosstune hears singing.

When the next item has no song information, the player replaces the lyrics. If the same app names a song within five minutes, lyrics reopen while the player is open or when you return within that window. Floating lyrics wait for the next song.

Timing corrections survive spelling changes when line times stay the same, except when another site supplied the timing. On Radio Garden, Crosstune listens for the position and follows the next song the station names and Apple Music confirms.

</details>

## Learn the words

Show a translation or pronunciation below each line. Tap a word for its meaning. For Japanese, the 46 MB UniDic dictionary downloads once on an unmetered network. Crosstune can use the singing to choose a reading unless the lyrics or UtaTen already supply one. Flag an incorrect reading on the word.

Save a line as a practice card. Play it in your music app or the small YouTube player, then rate it **Again**, **Hard**, **Good** or **Easy**. Tap the bell for a daily reminder.

If a chorus repeats and an older card has no audio, press and hold the occurrence you want in the timed lyrics. Choose **Use this timing**.

Optional ChatGPT features translate whole songs, explain lines, suggest words to learn and find songs from a description.

## Offline use

**Download** saves lyrics, translations, chords and cover art on an unmetered connection. It also likes the songs in Spotify, YouTube Music or TIDAL so that app can download the audio. To disable this, turn off **Settings** → **Offline** → **Download in your music app too**. The same page limits storage.

## Troubleshooting

| Problem | What to try |
| --- | --- |
| Links open in another app | Enable the service under **Open links from**. In Android, go to **Settings** → **Apps** → **Crosstune** → **Open by default** → **Add link**. |
| I get search results | No confident match was found. Check **Settings** → **When a song isn't found**. |
| A model or dictionary download stopped | Reconnect within seven days to resume. The dictionary needs an unmetered connection. You can choose to download the speech model on mobile data. |
| A Japanese line still shows an old reading | Reopen the song to refresh readings. Manual edits stay in place. |
| Practice reminders arrive late | Enable **Allow exact time** in **Settings** → **Practice**. Android can delay other reminders. |
| Some labels use the phone’s language | On Android 8 to 12, Android controls the widget picker, Quick Settings editor, notification access label and **Open copied link** shortcut. Reopen Quick Settings to refresh the tile. An existing notification may keep its language until it is posted again. |

For a local file with a title ending in “Official Video” or “Lyric Video”, Crosstune checks LRCLIB using the artist and song in the filename. For an untimed “Artist - Word X Word” track of known length, it can search YouTube Music using the initials. It borrows timing only for matching lines on a release of the same length.

## What services receive

The [privacy policy](https://crosstune.cc/privacy/) lists every service and the contents of each report.

| Feature | Data sent |
| --- | --- |
| Open a song | Music, lyrics and chord services get the title and artist. Deezer and MusicBrainz can receive the artist’s name alone. Apple can receive another service’s result to check it. Radio Garden’s title and artist fields go to Apple Music even if the station puts other text there. |
| Match a TIDAL release | Deezer gets the search terms. TIDAL gets recording codes or album barcodes. For uncertain artist matches, MusicBrainz can receive the artist link and MusicBrainz ID. TIDAL can receive up to three recording codes. |
| Match an Apple album | For tied Deezer or TIDAL releases, the app and extension can send Apple each candidate’s Deezer barcode and the storefront country code. |
| Find a Spotify song | ListenBrainz gets the title and artist. Android can request the full credit from Deezer by track ID and send both artist names to ListenBrainz. The app and extension read public Spotify pages. |
| Find a Spotify song, artist or album | MusicBrainz can receive an artist name, artist ID, title and artist, or recording ID. Recording codes are compared on the phone or in the browser. |
| Check a YouTube title or artist | Apple can receive a song ID and a store code (JP, KR, TW, HK, CN or US). For a name in another script it can receive an artist ID and the corresponding Asian store code. |
| Check for an instrumental | During a lyrics search, the app can send the artist’s name to Apple’s US store. If lyrics are missing and artists with the same name tie across genres, it can request up to ten albums by Apple artist ID and US store code. |
| Translate or look up words | Google Translate or MyMemory receives the lines. Word lookups can also use Wiktionary. With ChatGPT, OpenAI receives the word and line. If an offline Japanese meaning is available, the app can translate that English meaning instead, or show it locally for English. A Japanese target keeps the original word. |
| Show browser lyrics | Only while the panel is open, LRCLIB, YouTube Music, NetEase Cloud Music, Letras, Genius, Apple and Deezer can receive the title and artist, and MusicBrainz the artist. YouTube Music can also receive the ID of the video playing on YouTube or YouTube Music. For translation, lines go to Google Translate or MyMemory unless the browser recognizes your language. Romanization happens in the browser. The extension sends the developer nothing. |

**Cover art.** About once a week over Wi-Fi, the app or widget checks the original source using the server’s date for the image. It sends no ETag. Without a date, it downloads the image again to compare it.

**Reports.** The app keeps at most 20 recent problems on the device. A large timing discrepancy waits there until you decide about automatic reports. A report can contain a reading selected from the singing and its source. Audio and model scores stay on the device.
