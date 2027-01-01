# Crosstune for the browser

This extension opens a music link in the service picked in its options, and shows the lyrics of what's playing on a music site in a side panel (Firefox's sidebar), in Chrome, Edge, Brave and Firefox. It's TypeScript, with esbuild and no framework, around the Rust core all of Crosstune's apps share. It needs Node 24 or newer and Rust through [rustup](https://rustup.rs), which installs the version in `core/rust-toolchain.toml` by itself.

```bash
cd extension
npm ci
npm run build       # the core, then dist/chrome and dist/firefox
npm run core        # the core alone, for the checks and tests below
npm run typecheck
npm test            # unit tests on made-up answers, no network
node scripts/try.mjs 'https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT' youtubemusic   # the real logic on live services
COUNTRY=US node scripts/live-check.ts   # check the fixed public links and preview the issue without writing it
node scripts/try-lyrics.mjs 'Africa' 'Toto' 272000   # the lyrics finder on live sites, what it found and where
CHROME=/opt/google/chrome/chrome npm run try:sites [deezer ...]   # the panel on each real music site, logged out: the song it named, the words, and whether they follow
npm run e2e         # headless Chromium with the built extension: a click on a Spotify link ends on YouTube Music
npm run e2e:firefox # the same in headless Firefox, through geckodriver
npm run e2e:panel   # every state of the lyrics panel in Chromium, no network: a page playing silence and recorded answers; screenshots in dist/panel-shots/
npm run package     # the stores' zips in dist/: Chrome and Edge, Firefox, and the source Firefox's reviewers build from
npm run screenshots # the stores' 1280×800 screenshots in each language, in dist/screenshots/
npm run licenses    # the notices of the crates inside, when they change
npm run icons       # the icons again from the app's store icon, when it changes
```

For a signed-in check, close Chrome and set `PROFILE` to a dedicated Chrome user data directory where you already signed in. Keep your normal profile separate. Set `HEADED=1` to open a Chrome window for sites that do not support headless Chrome. The check mutes sound, disables link redirection in that profile and rejects tracking where it recognizes the prompt. It prefers the song's **Play** button on Apple Music and can still use **Preview**. Check the duration in the report. A click alone does not prove playback. The report counts lines in time only when the tested tab supplies the panel's song and two different lines light up as playback advances.

```bash
HEADED=1 PROFILE=/path/to/test-user-data CHROME=/opt/google/chrome/chrome npm run try:sites -- applemusic amazonmusic
```

Amazon Music is optional. Under **Show lyrics on Amazon Music** in the extension settings, select **Allow**, then reload any open Amazon Music tab. This grants access to `music.amazon.com` only. Amazon Music links still open normally. For every Amazon Music test run, set `HEADED=1` and approve the request in the settings tab within one minute. The runner loads a temporary copy of the extension through DevTools. Chrome removes its permissions on restart, even when you reuse the same test profile.

Load it unpacked: in Chrome, Edge or Brave open `chrome://extensions` (`edge://extensions`, `brave://extensions`), turn on **Developer mode**, **Load unpacked**, and pick `dist/chrome`. In Firefox open `about:debugging#/runtime/this-firefox`, **Load Temporary Add-on**, and pick `dist/firefox/manifest.json`. Firefox keeps the sites an extension may read off until you allow them, so open the extension's options and press **Allow**; they're the music sites' pages and the public endpoints the app already asks. The toolbar button opens the lyrics, and the panel's gear the options.

## How it works

What the extension knows of music is [the core every Crosstune app shares](../core), in Rust: how songs are named, how links are read, which result is the song, where its words come from, how they're translated and written in Latin letters, and which line is lit. `core/` here is a thin crate that compiles it to WebAssembly and gives it to TypeScript with its types, through `wasm-bindgen`; `scripts/core.mjs` builds it into `core/pkg/`. `npm run core` also fetches the Japanese dictionary into `../core/dictionaries/` the first time. To change what a song or a link comes to, change the shared core and test it there. `src/browser.ts` is what the core asks the browser for: the web, the clock, a place to keep what was found until the browser closes, and `chrome.i18n.detectLanguage`.

- The background (`src/background.ts`) loads the core when a tab goes to a music site, to send it to the service picked. The browser stops the background when it's idle, and the next link starts it again: the core keeps nothing there that matters.
- `src/content.ts` runs on the music sites. It reads the song from the page's Media Session, as the page writes it, and the position from its `<video>` or `<audio>`, or from the progress bar where the page keeps its audio out of the document (SoundCloud, Deezer and some Amazon Music players).
- The panel (`src/panel.ts`) runs the core itself, so nothing is lost when the browser stops the background. It names the song, looks for its words only while it's open, and draws them. Its three tools, a translation, Latin letters and the readings over Japanese and Chinese words, start off. A song the browser is sure is in your language is never sent to be translated and shows no tool, and neither is a line it's sure of; a line it can't tell is sent, as short lines often can't be told.

It opens what the Android app opens, but for the parts that need the app, such as the ChatGPT pick or Shazam, and it has these limits:

- Spotify shows a browser's own requests an empty player, so songs, albums and artists there are read from the page Spotify has for other sites to embed. That page lists an album's first 100 songs, so a longer one's edition, explicit or clean, is known only when one of those is explicit.
- The panel reads the Japanese dictionary, 35 MB in `japanese/`, only when it shows a Japanese song. It isn't used to find one, so its words can't take the times of a copy written in Latin letters.

`licenses.html` has the notices of everything compiled in. `npm run licenses` makes it again with [`cargo-about`](https://github.com/EmbarkStudios/cargo-about) 0.9.3 after the crates change, and a test fails when it's missing one.

## Tests

CI builds and tests the extension when it or the core changes, and runs `npm run e2e:panel`. The tests in `test/` run the compiled core, so run `npm run core` before them and after each change to it. `npm run e2e` needs the network and a Chromium download (`npx playwright install chromium`), so it runs by hand. So does `npm run e2e:firefox`, with Firefox and geckodriver on the PATH; a snap's geckodriver can't be stopped when it's done, so point `GECKODRIVER` and `FIREFOX` at [geckodriver's release](https://github.com/mozilla/geckodriver/releases) and [Firefox's own build](https://www.mozilla.org/firefox/linux/) instead. Both browser tests show the browser as people's does, since Spotify tells headless browsers what it hides from people's.

Its strings are in `_locales/`, in the app's 16 languages; `test/locales.test.ts` fails when one is missing a message. A new version goes out when `version` in `package.json` changes on main: the **Extension release** workflow sends it to each store whose keys are set and tags it `extension-<version>`. Each store's first version is uploaded by hand; [`store/README.md`](store/README.md) has the listing text, the answers the dashboards ask for, and where each key comes from.

The [**Live matcher** workflow](../.github/workflows/live-matcher.yml) runs the same core on [fixed public links](scripts/live-check-links.json) each week, with the US catalog. It retries links that do not match twice, two minutes apart. It opens or updates one issue for links that still do not match, comments when that set of links changes, and closes the issue when all links match again. The source links are spread across services so one service closing does not look like a widespread outage. If most links fail, the run fails without changing the issue. Pull requests that touch the workflow, the check, its list or the core fail if a link still does not match, but write no issues. Add a link to the list only after it matches exactly in `try.mjs` and on the GitHub runner.
