# Yomu

**Offline comics.** Webtoons and manga that are already on your phone, page for page, with no connection needed.

- **Ready means ready.** Yomu opens every page of a chapter before it says Ready. A missing page, a cut download or an error page saved as a picture is found before you read, and named.
- **Long strips, one smooth scroll.** Webtoon pages join without a gap, however many files they were cut into, and the next chapter follows with one pull.
- **Pages too.** Manga opens page by page, from right to left if that is how it was drawn. Yomu sees which kind a series is, and you can change it.
- **It keeps your place.** To the line, not to the page, also when you turn the phone or change how you read. Only you mark a chapter as not read.
- **Bring your own files.** CBZ, ZIP and folders of pictures. Pick a folder once, and new chapters in it show up by themselves.
- **Nothing leaves the phone.** No account, no ads, no tracking, and what you read stays out of Google's backup. This version doesn't even ask Android for the internet.

Early version, Android 8 and newer, phones and tablets, in English. It doesn't read CBR or PDF, and it doesn't download anything yet.

| | | |
| --- | --- | --- |
| ![The library, with a series to go on with and three covers](docs/pictures/library.png) | ![A series with its chapters](docs/pictures/series.png) | ![A webtoon with the reader's bars](docs/pictures/reader.png) |

The comics in the pictures were drawn for this repo, by [a script](scripts/DrawSamples.java).

## Use it

1. There is no release yet. [Build it](#build-it), or take `yomu-debug` from the newest green run under [Actions](../../actions), and open the APK on your phone.
2. Tap Pick a folder and choose where your comics are. One folder for each series works best, but loose files are sorted by their names.
3. Tap a cover and read. Tap once for the bars, twice to look closer.

## How it works

```
folder -> names become series and chapters -> every page is read once -> Ready -> strip or pages
```

Pages are cut into tiles and only what is near the screen is in memory, so a strip of 30,000 lines scrolls like a short one. More in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

| Folder | What is in it |
| --- | --- |
| `app/` | The Android app: library, reader and settings |
| `comic/` | Reading names, ZIP files and pictures, and finding what is broken. Plain Kotlin, no Android |
| `source-api/` | What a place to get comics from has to offer |
| `sources/` | Those places: your own Komga, Kavita or OPDS server, and comics that may be copied. The app doesn't use it yet |
| `engine/` | Downloads chapters on a bad line and keeps them whole. The app doesn't use it yet either |
| `samples/` | Comics for tests and pictures |

## Build it

JDK 21 and the Android SDK with platform 37.1:

```
./gradlew testDebugUnitTest :comic:test
./gradlew assembleDebug
```

The app is in `app/build/outputs/apk/debug/`. How to work on it is in [CONTRIBUTING.md](CONTRIBUTING.md).

## License

MIT. The typeface is Archivo, under the SIL Open Font License. The libraries and their licenses are in [licences](licences/README.md).

Two other projects are also called Yomu, a manga reader for the iPhone and [an older app for Android](https://github.com/HugoFMiranda/yomu). This one has nothing to do with them.
