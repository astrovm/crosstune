# Crosstune

Open music links in your favorite app. If a friend sends you a Spotify link, you can play it in YouTube Music. Follow the lyrics and chords, translate a line or save it to practice later.

**[Google Play](https://play.google.com/store/apps/details?id=com.astrovm.crosstune)** · **[Download APK](https://github.com/astrovm/crosstune/releases)** · [Browser extension](extension) · [User guide](GUIDE.md)

Free and open source for Android 8.0+, Android TV and Google TV.

There's a [desktop app](apps/desktop) for Linux, Windows and macOS, and an [app for iPhone and iPad](apps/ios). Both are new, and have no download yet: build them from source.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/img/en/home-dark.jpg">
    <img src="docs/img/en/home-light.jpg" alt="An Apple Music link ready to play in YouTube Music" width="30%">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/img/en/lyrics-dark.jpg">
    <img src="docs/img/en/lyrics-light.jpg" alt="Korean lyrics with pronunciation and an English translation" width="30%">
  </picture>
</p>

## Get started

1. Share a link with Crosstune, paste it into the app or tap the microphone to identify a song.
2. Pick where to play it. Change your default app in **Settings**.
3. Tap **Lyrics** to follow along.

Already playing music? Choose **Let lyrics follow your music** and allow notification access.

**MilkDrop visuals.** 150 [projectM](https://github.com/projectM-visualizer/projectm) presets move to the music behind the lyrics.

[Supported links](GUIDE.md#supported-links) · [Practice and translations](GUIDE.md#learn-the-words) · [Offline use](GUIDE.md#offline-use) · [Troubleshooting](GUIDE.md#troubleshooting)

## Privacy

No account required. No ads or analytics. Your history and audio stay on your device. Shazam receives an audio fingerprint to identify a song.

Crosstune’s only server receives reports you send or enable. It keeps no IP address and deletes reports after 180 days. [Full privacy policy](https://crosstune.cc/privacy/)

<details>
<summary>What do other services receive?</summary>

- Music and lyrics services receive the title and artist. When Apple's regional search finds no match or fails, Crosstune can send the title and artist to Apple's US store. To find an album in Presto Music, the Android app sends the album's title and artist to Presto Music's search API.
- To distinguish releases, Apple can receive Deezer album barcodes and the storefront country. For a possible instrumental, Crosstune can check an artist’s name and Apple Music ID in the US store.
- Translation services receive the lines you translate. If you sign in to ChatGPT, AI features send OpenAI the song, lyrics and your question.
- The [browser extension](extension) looks up lyrics through LRCLIB, YouTube Music, NetEase Cloud Music, Letras, Genius, Apple, Deezer and MusicBrainz while the lyrics panel is open. On YouTube and YouTube Music, it also sends YouTube Music the ID of the video playing. To find a song on Spotify, it asks ListenBrainz and MusicBrainz. Translation uses Google Translate or MyMemory.
- The [desktop app](apps/desktop) and the [iPhone and iPad app](apps/ios) use the same services for links, lyrics, translation and song names. When a browser or a media player plays a YouTube or YouTube Music video, the desktop app can also send YouTube Music its ID. When it opens, at most once a day, the desktop app asks GitHub whether there's a newer version.
- A Japanese reading report can include the kana picked from the singing and its `whisper` source. Reports never include audio.

[How lookups work](GUIDE.md#what-services-receive)

</details>

<details>
<summary>Verify the APK</summary>

Compare the signing certificate’s SHA-256 fingerprint with the one on the [release](https://github.com/astrovm/crosstune/releases).

```text
64:EC:D5:52:E3:4B:B4:15:8A:04:6B:DE:1B:BD:BC:C9:04:23:9D:59:33:CF:74:C4:62:B6:FD:02:A7:B0:F6:FA
```

</details>

## Development

[Build, test and contribute](CONTRIBUTING.md#building) · [GPL-3.0-only](LICENSE) · [Third-party credits](CREDITS.md)
