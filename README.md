# Yomu

**Offline comics.** Webtoons and manga that are on your phone, page for page, before you sit down to read. No connection needed then.

| | | |
| --- | --- | --- |
| ![The library, with a series to go on with above the covers](docs/pictures/library.png) | ![A webtoon with the reader's bars](docs/pictures/reader.png) | ![The downloads, with every page of the chapter that is arriving](docs/pictures/downloads.png) |

- **Ready means ready.** Yomu opens every page of a chapter before it says Ready. A missing page, a cut download or an error page saved as a picture is found before you read, and named.
- **As many as you want.** The next 10 chapters, all of them, 12 to 30, or single ones. Yomu says how much room and time they need. It can stay that far ahead: finish a chapter, and the next one downloads. All of it also goes on while you do something else. A slow or broken line costs no page that was already here, and the first pages can be read while the rest arrives.
- **Long strips, one smooth scroll.** Webtoon pages join without a gap, however many files they were cut into, and the next chapter follows with one pull. It can also scroll by itself.
- **Pages too.** Manga opens page by page, from right to left if that is how it was drawn, or two side by side. Yomu sees which kind a series is, and you can change it.
- **It keeps your place.** To the line, not to the page, also when you turn the phone or change how you read. Only you mark a chapter as not read.
- **Something to read from the start.** Seventeen series, about 5,600 pages, whose makers let everybody download and share them. No sign-in and no search needed.
- **Bring your own.** CBZ, ZIP and folders of pictures, or your own Komga, Kavita or OPDS server. New chapters show up by themselves.
- **Only you remove something.** Take away what you have read, all but the next 10, or everything, and undo it if you didn't mean it. Nothing goes because it is old or read. A backup file takes your places and settings to another phone.
- **What you read stays on the phone.** No account, no ads, no tracking, and nothing of it in Google's backup. The words you search for go to your servers, to the open comics below and to [MangaBaka](https://mangabaka.org), which knows other names and official links. One switch turns that last one off. When you open the search, Yomu looks for a newer list of free comics, twice a day at most, on its own page on GitHub or on jsDelivr's copy of it. The covers there come from the comics' own sites.

Early version, Android 8 and newer, phones and tablets, in English. It doesn't read CBR or PDF.

| | | |
| --- | --- | --- |
| ![Free comics in rows, before anybody has searched](docs/pictures/free.png) | ![A search, with what can be downloaded and where other titles are officially published](docs/pictures/search.png) | ![Choosing how many chapters to download](docs/pictures/choose.png) |

![On a tablet, the library and a series side by side](docs/pictures/tablet.png)

The pictures are the real app. The comics in them don't exist, two scripts drew them: [the pages](scripts/DrawSamples.java) and [the covers](scripts/DrawCovers.java).

## Use it

1. There is no release yet. [Build it](#build-it), or take `yomu-debug` from the newest green run under [Actions](../../actions), and open the APK on your phone.
2. Tap Free comics and pick one, or open your own files. One folder for each series works best, but loose files are sorted by their names.
3. Tap a cover and read. Tap once for the bars, twice to look closer.

## Where the comics come from

From you, and from people who allow it. Yomu finds what is on your own servers and what is free to copy: [Pepper&Carrot](https://www.peppercarrot.com), [Gaia](https://www.sandraandwoo.com/gaia/), [Vattu](https://www.rice-boy.com/vattu/), [Rice Boy](https://www.rice-boy.com), [Theft!](https://cspd.law.duke.edu/musiccomic) and twelve more, each with its license next to it. The list is in [scripts/shelf](scripts/shelf), and every entry names the page that gives the permission. For everything else, among it more than a hundred well-known manhwa and manga, Yomu shows where the title is officially published. It has no sources for scan sites and no box to paste a link into, and it won't get them.

## How it works

```
folder -> names become series and chapters -> every page is read once -> Ready -> strip or pages
source -> pages arrive one by one, each one checked -> chapter is whole ----^
```

Pages are cut into tiles and only what is near the screen is in memory, so a strip of 30,000 lines scrolls like a short one. More in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

| Folder | What is in it |
| --- | --- |
| `app/` | The Android app: library, search, downloads, reader and settings |
| `comic/` | Reading names, ZIP files and pictures, and finding what is broken. Plain Kotlin, no Android |
| `source-api/` | What a place to get comics from has to offer |
| `sources/` | Those places: your own Komga, Kavita or OPDS server, and comics that may be copied |
| `engine/` | Downloads chapters on a bad line and keeps them whole |
| `samples/` | Comics for tests and pictures |

## Build it

JDK 21 and the Android SDK with platform 37.1:

```
./gradlew testDebugUnitTest test
./gradlew assembleDebug
```

The app is in `app/build/outputs/apk/debug/`. How to work on it is in [CONTRIBUTING.md](CONTRIBUTING.md).

## License

MIT. The typeface is Archivo, under the SIL Open Font License. The libraries and their licenses are in [licences](licences/README.md).

Two other projects are also called Yomu, a manga reader for the iPhone and [an older app for Android](https://github.com/HugoFMiranda/yomu). This one has nothing to do with them.
