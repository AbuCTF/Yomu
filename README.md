# Yomu

**Offline comics.** Download webtoons and manga while you have a connection. Read them where you have none.

| <img src="docs/pictures/library.png" width="250" alt="The library, with a series to go on with above the covers"> | <img src="docs/pictures/reader.png" width="250" alt="A webtoon with the reader's bars"> | <img src="docs/pictures/downloads.png" width="250" alt="The downloads, with every page of the chapter that is arriving"> |
| :---: | :---: | :---: |
| Go on where you stopped | One strip, no seams | Every page counted |

- **Ready means ready.** Yomu opens every page of a chapter before it says Ready. A missing or broken one is found before you sit down to read, and named.
- **As many chapters as you want.** The next 10, all of them, 12 to 30, or single ones. You see beforehand how much room and time they need.
- **It can stay ahead of you.** Finish a chapter and the next one downloads, while you read or do something else.
- **Made for bad internet.** A cut costs no page that was already here, and you can read the first pages while the rest arrives.
- **Long strips, and pages too.** Webtoons scroll as one piece, also by themselves. Manga turns page by page, right to left, or two side by side.
- **It keeps your place.** To the line, not to the page. It stays when you turn the phone, and when you rename or move a file.
- **Only you remove something.** Nothing goes because it is old or read. And if it was a mistake, there is Undo.
- **It stays on your phone.** No account, no ads, no tracking.

Early version. Android 8 and newer, phones and tablets, in English.

## Use it

1. There is no release yet. [Build it](#build-it), or sign in to GitHub, take `yomu-debug` from the newest green run under [Actions](../../actions) and open the APK on your phone.
2. Tap Free comics and pick one, or open your own files. One folder for each series works best, but loose files are sorted by their names.
3. Tap a cover and read. Tap once for the bars, twice to look closer.

| <img src="docs/pictures/free.png" width="250" alt="Free comics in rows, before anybody has searched"> | <img src="docs/pictures/search.png" width="250" alt="A search, with what can be downloaded and where other titles are officially published"> | <img src="docs/pictures/choose.png" width="250" alt="Choosing how many chapters to download"> |
| :---: | :---: | :---: |
| Something to read from the start | One search for all your places | Take 10, or all of them |

![On a tablet, the library and a series side by side](docs/pictures/tablet.png)

The pictures are the real app. The comics in them don't exist, two scripts drew them: [the pages](scripts/DrawSamples.java) and [the covers](scripts/DrawCovers.java).

## Where the comics come from

| From | |
| --- | --- |
| **Your files** | CBZ, ZIP and folders of pictures. Not CBR or PDF. New chapters in a folder show up by themselves |
| **Your server** | Komga, Kavita, or anything else that speaks OPDS |
| **Free comics** | Seventeen series, about 5,600 pages, there from the start. They download from their makers' own sites, without a sign-in |
| **Everything else** | For more than a hundred well-known manhwa and manga, Yomu shows where they are officially published. It can't download those |

There are no sources for scan sites and no box to paste a link into, and there won't be.

<details>
<summary>The seventeen free comics, who made them, and their licenses</summary>

| Comic | By | License |
| --- | --- | --- |
| [Pepper&amp;Carrot](https://www.peppercarrot.com/) | David Revoy | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [Gaia](https://www.sandraandwoo.com/gaia/) | Oliver Knörzer and Puri Andini | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |
| [The Adventurous Scarlet Carolus](https://www.scarletcomic.com/) | Oliver Knörzer and Elli Puukangas | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [Vattu](https://www.rice-boy.com/vattu/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Rice Boy](https://www.rice-boy.com/rb/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Order of Tales](https://www.rice-boy.com/oot/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [3rd Voice](https://www.rice-boy.com/3rdvoice/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Futuristic Tales of the Here and Now](https://craphound.com/futuristictales/) | Cory Doctorow, Paul Pope, Sam Kieth and Ben Templesmith | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [MiniFantasyTheater](https://www.peppercarrot.com/en/miniFantasyTheater/index.html) | David Revoy | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) |
| [Coded Resistance](https://www.eff.org/deeplinks/2023/02/coded-resistance-comic) | Alexis Hancock and Chelsea Saunders | [CC BY](https://creativecommons.org/licenses/by/4.0/) |
| [Therefore Repent!](https://jimmunroe.net/) | Jim Munroe and Salgood Sam | [CC BY-NC-SA 3.0](https://creativecommons.org/licenses/by-nc-sa/3.0/) |
| [Theft! A History of Music](https://cspd.law.duke.edu/musiccomic) | James Boyle, Jennifer Jenkins and Keith Aoki | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Fleeing into the Unknown](https://positivenegatives.org/story/fleeing-into-the-unknown/) | PositiveNegatives | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [A Perilous Journey](https://positivenegatives.org/story/a-perilous-journey/) | Benjamin Dix and Lindsay Pollock | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [Bonkers World](https://bonkersworld.net/) | Manu Cornet | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |
| [Bound by Law?](https://cspd.law.duke.edu/comics) | Keith Aoki, James Boyle and Jennifer Jenkins | [CC BY-NC-SA 2.5](https://creativecommons.org/licenses/by-nc-sa/2.5/) |
| [Federated Learning](https://federated.withgoogle.com/) | Lucy Bellwood and Scott McCloud | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |

None of them is a manga or a manhwa. The list is in [scripts/shelf](scripts/shelf), and every entry names the page that gives the permission.

</details>

## What leaves your phone

| What | Where it goes |
| --- | --- |
| The words you search for | To your own servers, and to [MangaBaka](https://mangabaka.org), which knows other names and official links. One switch turns MangaBaka off |
| A look for a newer list of free comics | To GitHub, or jsDelivr's copy of it, when you open the search. Twice a day at most |
| Requests for the covers and pages of free comics | To the comics' own sites |

What you read stays with you. It isn't in Google's backup either. A backup file that you make yourself takes your places and settings to another phone.

## How it works

```
your files -> names become series and chapters --+
                                                 +-> every page is opened -> Ready -> strip or pages
a source   -> pages arrive, each one checked   --+
```

Pages are cut into tiles, and only what is near the screen is in memory. So a strip of 30,000 lines scrolls like a short one. The app is Kotlin and Compose. More in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

| Folder | What is in it |
| --- | --- |
| `app/` | The app: library, search, downloads, reader and settings |
| `comic/` | Reading names, ZIP files and pictures, and finding what is broken. Plain Kotlin, no Android |
| `source-api/` | What a place to get comics from has to offer |
| `sources/` | Those places: Komga, Kavita, OPDS and the free comics |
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
