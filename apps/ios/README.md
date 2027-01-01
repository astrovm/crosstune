# Crosstune for iPhone and iPad

Opens a music link in the service you pick, finds a song by its name or by what the microphone hears, and shows the lyrics of what plays in Apple Music, with a translation, in Latin letters and with the readings over Japanese and Chinese words. For iOS 16.4 and newer, in SwiftUI.

## What's where

- [`App/`](App): the app. `Model/` is its state and what each button does, `Screens/` is what's seen, and `Device/` is what it asks of iOS. `Pretend/` stands in for the web, the Music app and the microphone in the tests, and isn't in a release build.
- [`Share/`](Share): Crosstune in the share sheet of other apps. [`Shared/`](Shared) is what both use.
- [`../../bridge/`](../../bridge): what the app calls of [`../../core/`](../../core), which every Crosstune app shares: links, matches, lyrics, translation and naming a song.
- [`Tests/`](Tests) and [`UITests/`](UITests): the logic, and the app as a person uses it.

The app's texts are the Android app's, read from its `strings.xml` files by [`scripts/ios/texts.py`](../../scripts/ios/texts.py). `texts.txt` names the ones it uses. The language is chosen in the iPhone's own settings.

## Build and test

It needs a Mac with an Apple processor, Xcode 26, [Rust](https://rustup.rs) with the targets `aarch64-apple-ios` and `aarch64-apple-ios-sim`, [XcodeGen](https://github.com/yonaskolb/XcodeGen) and [cargo-about](https://github.com/EmbarkStudios/cargo-about).

```bash
bridge/ios.sh          # the core with its Japanese dictionary, again only when bridge/ or core/ change
apps/ios/prepare.sh    # the texts, the licenses and Crosstune.xcodeproj
open apps/ios/Crosstune.xcodeproj
```

`prepare.sh` writes the project from `project.yml`, so change that and not the project. Run it again after adding a file or a text.

The **iOS app** workflow ([`apps-ios.yml`](../../.github/workflows/apps-ios.yml)) does the same, runs the tests in the simulator of an iPhone and an iPad, and fails when a line of the app isn't tested, but for the few files that only call iOS for what no test can do, such as the microphone (`ONLY_IOS` in [`coverage.py`](../../scripts/ios/coverage.py)). A run keeps pictures of the screens and an app for iPhones for a week. That app isn't signed, so no iPhone installs it as it is.
