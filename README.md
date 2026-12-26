offline comic reader for android.

webtoons, manga and any other comic. downloads chapters while there is a connection, opens and
checks every page of them, and reads them where there is none.
your own files, your own servers, and twenty free comics from the start.
no account, no ads, no tracking.

![demo](docs/demo.png)

### Architecture

![architecture](docs/architecture.png)

### Install

Take the APK from the [newest release](../../releases/latest) and open it on your phone. Android asks once whether your browser may
install apps. Later releases install over it and keep everything.

runs on Android 8 and newer, phones and tablets, in English.

or build it:

```bash
git clone https://github.com/AbuCTF/Yomu.git
cd Yomu
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

needs JDK 21 and the Android SDK with platform 37.1.

A build of your own is called Yomu Trial and has its own library. Android puts it beside a release, not over it.

### Quick start

1. Pick one of the free comics, or open your own files. One folder for each series works best, but loose files are sorted by their names.
2. Choose how many chapters: the next 10, all of them, 12 to 30, or single ones.
3. Tap the cover and read. Tap once for the bars, twice to look closer.

The screens above are the real app with comics that come with it: [Pepper&Carrot](https://www.peppercarrot.com/) (CC BY 4.0)
and [MiniFantasyTheater](https://www.peppercarrot.com/en/miniFantasyTheater/index.html) (CC BY-SA 4.0) by David Revoy, and
[Coded Resistance](https://www.eff.org/deeplinks/2023/02/coded-resistance-comic) (CC BY) by Alexis Hancock and Chelsea Saunders,
EFF and The Nib. That makes the picture itself CC BY-SA 4.0.

### Features

| Feature | Description |
|---------|-------------|
| **Ready means ready** | Every page of a chapter is opened before it says Ready. A missing or broken one is found before you sit down to read, and named |
| **Any number of chapters** | The next 10, all, 12 to 30, or single ones, with the room and time they need shown before you start |
| **Stay ahead** | Finish a chapter and the next one downloads, while you read or do something else |
| **Bad internet** | A cut costs no page that was already here. The first pages can be read while the rest arrives |
| **Background downloads** | They go on when the app is closed. If the phone stopped them, the app says so and what helps |
| **Long strips** | A webtoon scrolls as one piece without seams, also by itself |
| **Pages** | One by one, right to left, or two side by side |
| **Lit by the comic** | Every screen takes its colors from the comic on it, and can be dimmed for the night |
| **Your place** | Kept to the line, not to the page. It stays when you turn the phone, and when you rename or move a file |
| **Search** | One search over all your sources, by any of a title's names |
| **Storage** | Nothing is removed unless you ask, and there is Undo. One switch lets Yomu make room when the phone is nearly full, only with chapters you have read |
| **Backup file** | Takes your places, your settings and the list of your free comics to another phone, and stays up to date by itself after the first save. Pages, your own files and servers are not in it |

### Sources

| Source | What you get |
|--------|--------------|
| **Your files** | CBZ, ZIP and folders of pictures. Not CBR or PDF. New chapters in a folder show up by themselves |
| **Your server** | Komga, Kavita, or anything else that speaks OPDS |
| **Free comics** | Twenty series, about 10,500 pages. They download from their makers' own sites, without a sign-in |
| **Official links** | For more than a hundred well-known manhwa and manga, where they are officially published. Yomu can't download those |

no sources for scan sites and no box to paste a link into, and there won't be.

### Free comics

| Comic | By | License |
|-------|----|---------|
| [Pepper&amp;Carrot](https://www.peppercarrot.com/) | David Revoy | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) |
| [MiniFantasyTheater](https://www.peppercarrot.com/en/miniFantasyTheater/index.html) | David Revoy | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) |
| [Gaia](https://www.sandraandwoo.com/gaia/) | Oliver Knörzer and Puri Andini | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |
| [The Adventurous Scarlet Carolus](https://www.scarletcomic.com/) | Oliver Knörzer and Elli Puukangas | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [Vattu](https://www.rice-boy.com/vattu/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [3rd Voice](https://www.rice-boy.com/3rdvoice/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Rice Boy](https://www.rice-boy.com/rb/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Order of Tales](https://www.rice-boy.com/oot/) | Evan Dahm | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Wolf's Head](https://wolfs-head.vonallan.com/) | Von Allan | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [Futuristic Tales of the Here and Now](https://craphound.com/futuristictales/) | Cory Doctorow, Paul Pope, Sam Kieth and Ben Templesmith | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [xkcd](https://xkcd.com/) | Randall Munroe | [CC BY-NC 2.5](https://creativecommons.org/licenses/by-nc/2.5/) |
| [turnoff.us](https://turnoff.us/) | Daniel Stori | [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) |
| [Coded Resistance](https://www.eff.org/deeplinks/2023/02/coded-resistance-comic) | Alexis Hancock and Chelsea Saunders | [CC BY](https://creativecommons.org/licenses/by/4.0/) |
| [Therefore Repent!](https://jimmunroe.net/) | Jim Munroe and Salgood Sam | [CC BY-NC-SA 3.0](https://creativecommons.org/licenses/by-nc-sa/3.0/) |
| [Theft! A History of Music](https://cspd.law.duke.edu/musiccomic) | James Boyle, Jennifer Jenkins and Keith Aoki | [CC BY-NC-SA 3.0 US](https://creativecommons.org/licenses/by-nc-sa/3.0/us/) |
| [Fleeing into the Unknown](https://positivenegatives.org/story/fleeing-into-the-unknown/) | PositiveNegatives | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [A Perilous Journey](https://positivenegatives.org/story/a-perilous-journey/) | Benjamin Dix and Lindsay Pollock | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
| [Bonkers World](https://bonkersworld.net/) | Manu Cornet | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |
| [Bound by Law?](https://cspd.law.duke.edu/comics) | Keith Aoki, James Boyle and Jennifer Jenkins | [CC BY-NC-SA 2.5](https://creativecommons.org/licenses/by-nc-sa/2.5/) |
| [Federated Learning](https://federated.withgoogle.com/) | Lucy Bellwood and Scott McCloud | [CC BY-NC-ND 3.0](https://creativecommons.org/licenses/by-nc-nd/3.0/) |

none of them is a manga or a manhwa. The list is in [scripts/shelf](scripts/shelf), and every entry
names the page that gives the permission.

Partner comics from [Thunderscans EN](https://en-thunderscans.com/) are there too, with permission, among them
*The Chaebol Family’s Genius Monster*, *Demonic Emperor*, *Tales of Demons and Gods* and *Shangri-La Frontier*.
Their chapters come live from that site.

### What leaves your phone

| What | Where it goes |
|------|---------------|
| The words you search for | To your own servers, and to [MangaBaka](https://mangabaka.org), which knows other names and official links. One switch turns MangaBaka off |
| A look for a newer list of free comics | To GitHub, or jsDelivr's copy of it, when you open the search. Twice a day at most |
| Requests for the pages of free comics | To the comics' own sites. The first chapters of three comics are in the app |
| Requests for their covers | To GitHub, or to jsDelivr's copy of it. Three comics have theirs in the app |

what you read stays with you. It isn't in Google's backup either.

### Modules

| Folder | What is in it |
|--------|---------------|
| `app/` | The app: library, discover and search, downloads, reader and settings |
| `comic/` | Reads names, ZIP files and pictures, and finds what is broken. Plain Kotlin, no Android |
| `source-api/` | What a place to get comics from has to offer |
| `sources/` | Those places: Komga, Kavita, OPDS and the free comics |
| `engine/` | Downloads chapters on a bad line and keeps them whole |
| `samples/` | Comics for tests and pictures |

```bash
./gradlew testDebugUnitTest test    # no phone and no internet needed
```

See [How Yomu works](docs/ARCHITECTURE.md) for the whole way from a source to the screen,
and [CONTRIBUTING.md](CONTRIBUTING.md) for how to work on it.

### License

`MIT`

The typeface is Archivo, under the SIL Open Font License. The libraries and their licenses are in
[licences](licences/README.md).

Two other projects are also called Yomu, a manga reader for the iPhone and
[an older app for Android](https://github.com/HugoFMiranda/yomu). This one has nothing to do with them.
