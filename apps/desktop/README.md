# Crosstune for computers

Opens a music link in the service you pick, finds a song by its name or by what the microphone hears, and shows the lyrics of what plays on the computer, with a translation, in Latin letters and with the readings over Japanese and Chinese words. For Linux, Windows and macOS, in Rust with [GPUI](https://gpui.rs).

## What's where

- [`src/`](src): the app's window. `app.rs` and `app/` are its state and screens, `finder.rs` and `web.rs` are what it lends the core, and `computer.rs` is what it asks of the computer. `pretend.rs` stands in for the web, the players and the microphone in the tests.
- [`../device/`](../device): the computer itself, on each system: the players (MPRIS on Linux, the system's media controls on Windows, Spotify and Music on macOS), the microphone and which language a text is in.
- [`../../core/`](../../core): everything that every Crosstune app shares: links, matches, lyrics, translation and naming a song.
- [`package/`](package): what turns the app into a `.deb` and an AppImage, a Windows installer and a `.dmg`.

The app's texts are the Android app's, read from its `strings.xml` files when it's built (`build.rs`). `texts.txt` names the ones it uses. Its look follows the Android app too (`look.rs`).

## Build and test

It needs [Rust](https://rustup.rs), which installs the version in `rust-toolchain.toml` by itself. On Ubuntu or Debian it also needs the packages in [`desktop-headers`](../../.github/actions/desktop-headers/action.yml), a C compiler and CMake. Windows needs Visual Studio's C++ tools, and macOS needs Xcode's.

```bash
../../core/dictionaries.sh    # once: the dictionary Japanese is read with, which goes inside the app
cargo run
cargo test
cargo clippy --all-targets
```

Run the same in `apps/device` and `core` after a change there. The **Core** workflow ([`core.yml`](../../.github/workflows/core.yml)) runs the core's on Linux. The **Apps** workflow ([`apps.yml`](../../.github/workflows/apps.yml)) runs both apps' on the three systems, builds the packages, installs each one and opens it. A run keeps the packages and a picture of each opened app for a week.

## Pack it

`cargo about generate about.hbs --output-file licenses.html` writes the page that **Settings** links to, with the license of every library in the app. An app built without it has no such link. [`desktop-packages.yml`](../../.github/workflows/desktop-packages.yml) says the versions of the tools and the steps on each system. The scripts take the app from `cargo build --release`. 35 MB of it is the dictionary.

- **Linux.** Runs where glibc is 2.39 or newer: Ubuntu 24.04, Debian 13, Fedora 40.
- **Windows.** 10 (1809) or newer, 64-bit. It installs for one person, with no administrator.
- **macOS.** 14.2 or newer, which the sound library needs, for Apple silicon and Intel.

Neither the Windows nor the macOS package is signed by a developer those systems know, so both warn when it's first opened. `SIGN_AS` in [`package/macos/package.sh`](package/macos/package.sh) names a Developer ID certificate.

## Release it

1. Raise `version` in `Cargo.toml` and build once, so `Cargo.lock` has it too, and merge that.
2. Run **Actions** → **Desktop release** → **Run workflow** on `main`, with what's new.

[`desktop-release.yml`](../../.github/workflows/desktop-release.yml) builds the packages, tags `desktop-<version>` and releases them. It never becomes the repository's latest release, as the Android app looks for its own updates there. When the desktop app opens, it asks GitHub for these tags, at most once a day, and says when there's a newer one.
