# Store listings

What the Chrome Web Store, Firefox Add-ons and Edge Add-ons ask for, ready to paste.

- `listing.json`: each language's summary and description. The release sends Firefox Add-ons its copy each time; Chrome's and Edge's are pasted into their dashboards.
- Screenshots: `npm run screenshots` draws two 1280×800 ones per language in `dist/screenshots/`: opening a link, and the lyrics panel.
- Icon: `icons/icon-128.png`. Small promo tile (440×280) and others are optional.
- Privacy policy: https://crosstune.cc/privacy/
- Homepage and support: https://github.com/astrovm/crosstune
- Category: Chrome **Entertainment**, Firefox **Photos, Music & Videos**, Edge **Entertainment**.

## Chrome's privacy tab

**Single purpose:** A companion for listening to music on the web: a click on a Spotify, YouTube Music, YouTube, Apple Music, Deezer, TIDAL or SoundCloud link opens the same song, album or artist in the chosen service, and a side panel shows the lyrics of what's playing on those sites and Amazon Music, with a translation or Latin letters under each line, or readings over its Japanese and Chinese words, when asked.

**Permission justifications:**

- `webNavigation`: sees when a tab is about to open a music link, so it can open the same item in the chosen service instead, and when that tab goes elsewhere meanwhile, so it's left alone. No other address is kept or sent.
- `storage`: keeps the settings, on or off, the chosen service, and whether the lyrics panel shows Latin letters, readings and a translation, in the browser, and for the session only, what each music tab says it plays, what was found for it, and the music pages a tab was sent on from, so that going Back to one stays there.
- `sidePanel`: shows the lyrics in the browser's side panel. Chrome and Edge only; Firefox has its sidebar.
- `scripting`: reaches the music tabs already open when the extension is installed or updated, so the lyrics work without reloading them. It runs only the extension's own script, on the music sites. It also registers the optional Amazon Music player on Chrome, Edge and Firefox.
- `declarativeNetRequestWithHostAccess`: YouTube Music's and YouTube's search answers only requests that come from their own site, so the extension's searches to them say they come from it. Nothing else is changed.
- Optional host permission: Amazon Music (`music.amazon.com`) for playback metadata and position only, after the user opts in.
- Host permissions: the music sites whose links it opens and whose pages say what's playing, and their public endpoints it asks for a link's title and artist and to find the same item elsewhere. ListenBrainz and MusicBrainz find a song on Spotify, whose search needs an account. When YouTube or YouTube Music has nothing by the song's own names, Apple's and Deezer's searches say what else it's called. TIDAL's search needs an account too, so Deezer's search finds the item there, and TIDAL is asked by the song's ISRC or the album's barcode Deezer gives. When several releases match an Apple Music album, the extension checks their barcodes with Apple. For a TIDAL artist Deezer doesn't settle, MusicBrainz is asked for the artist by the link's address, then for their recordings by the artist's MusicBrainz ID, and TIDAL by up to three of those recordings' ISRCs; MusicBrainz needs no permission. YouTube Music, NetEase Cloud Music, Letras and Genius give a song's lyrics; LRCLIB does too and needs no permission. Apple's search says how the song is named in other countries and whether it has words, and Deezer's stands in when that fails. Google Translate, or MyMemory when it fails, translates the lines once translation is turned on, and needs no permission either.

**Remote code:** No. All code is in the package, `core.wasm` too, which is compiled from the Rust in the repository. The `'wasm-unsafe-eval'` in its content security policy is what lets an extension run WebAssembly of its own.

**Data usage:** It handles **Website content** only: the title and artist of the link opened, sent to the music services named above to find the same item (for TIDAL, to Deezer's search instead, and TIDAL gets the song's ISRC or the album's barcode; for a TIDAL artist Deezer doesn't settle, MusicBrainz gets the artist link's address and the artist's MusicBrainz ID, and TIDAL gets up to three recording ISRCs; to match a song on Spotify, YouTube or YouTube Music, Deezer may get its Deezer track ID, MusicBrainz the MusicBrainz IDs of the artist and the matching recording, and Apple the song's or the artist's Apple Music ID with a store's country code), and the title and artist of the song playing, sent while the lyrics panel is open to LRCLIB, YouTube Music, NetEase Cloud Music, Letras, Genius, Apple, Deezer and, by the artist's name alone, MusicBrainz to find its lyrics, with the ID of the video playing on YouTube or YouTube Music, sent to YouTube Music for that video's own lyrics, and, only once translation is turned on in the panel, the lyrics' lines, sent to Google Translate, or to MyMemory when it fails. When several releases match an Apple Music album on Deezer or TIDAL, Apple may receive their Deezer barcodes and the country code of the Apple storefront. A line the browser is sure is in its own language isn't sent; a line it can't tell is. Nothing is sold, used for anything else, or sent to the developer. Tick the three disclosures.

## The first version, by hand

Each store's first version, and its listing, can only be made in its dashboard. `npm run package` writes the zips to `dist/`.

1. **Chrome Web Store** ($5 once): https://chrome.google.com/webstore/devconsole. Upload `crosstune-<version>-chrome.zip`, fill the listing from `listing.json` (English first, then **Add language** for each), the privacy tab from above, and submit.
2. **Firefox Add-ons**: https://addons.mozilla.org/developers/addon/submit/. **On this site**, upload `crosstune-<version>-firefox.zip`, then `crosstune-<version>-source.zip` when it asks for source code, with the note: Build with Node 26 and Rust from rustup, which reads the exact version: `cd extension && npm ci && npm run build`. The add-on is `extension/dist/firefox`. `core.wasm` is compiled from `core/` and `extension/core/`. The Japanese dictionary in `japanese/` is IPADIC, which `core/dictionaries.sh` fetches from Maven Central and checks.
3. **Edge Add-ons**: https://partner.microsoft.com/dashboard/microsoftedge. Upload the Chrome zip, fill the listing the same way, and submit.

## Keys for the release workflow

After that, `.github/workflows/extension-release.yml` sends each new version, when `version` in `package.json` changes on main. A store without its keys is skipped. Set them under **Settings** → **Secrets and variables** → **Actions**.

| Store | Secrets | Where |
| --- | --- | --- |
| Chrome | `CHROME_CLIENT_ID`, `CHROME_CLIENT_SECRET`, `CHROME_REFRESH_TOKEN` | An OAuth client of type **Desktop app** in a Google Cloud project with the **Chrome Web Store API** on, and a refresh token for the scope `https://www.googleapis.com/auth/chromewebstore`: https://developer.chrome.com/docs/webstore/using-api |
| | `CHROME_PUBLISHER_ID`, `CHROME_EXTENSION_ID` | The dashboard's **Publisher** → **Settings**, and the item's ID |
| Firefox | `AMO_API_KEY`, `AMO_API_SECRET` | https://addons.mozilla.org/developers/addon/api/key/ |
| Edge | `EDGE_CLIENT_ID`, `EDGE_API_KEY`, `EDGE_PRODUCT_ID` | Partner Center → **Microsoft Edge** → **Publish API**, and the extension's **Product ID** |

The Edge API key expires; renew it in **Publish API** when the release says it was turned away.
