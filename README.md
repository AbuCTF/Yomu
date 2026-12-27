# Yomu

offline comic reader for android.

webtoons, manga and any other comic. downloads chapters while there is a connection, opens and
checks every page of them, and reads them where there is none.
your own files, your own servers, twenty free comics, and partner manga and manhwa from
Thunderscans EN, Mgeko, Asura Scans, Comix and MangaFire — with their authors and licenses credited.
no account, no ads, no tracking.

![Yomu screens](docs/demo.png)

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

1. Open Discover for partner manga and manhwa, the free comics, or your own files. One folder for each series works best, but loose files are sorted by their names.
2. Choose how many chapters: the next 10, all of them, 12 to 30, or single ones.
3. Tap the cover and read. Tap once for the bars, twice to look closer.

The screens above are the real app. The Chaebol Family’s Genius Monster © Thunderscans EN is shown with permission.
The free comics are [Pepper&Carrot](https://www.peppercarrot.com/) (CC BY 4.0) and
[MiniFantasyTheater](https://www.peppercarrot.com/en/miniFantasyTheater/index.html) (CC BY-SA 4.0) by David Revoy, and
[Coded Resistance](https://www.eff.org/deeplinks/2023/02/coded-resistance-comic) (CC BY) by Alexis Hancock and Chelsea Saunders,
EFF and The Nib. The free-comic screens are CC BY-SA 4.0; partner covers remain their publishers’ and are shown with permission.

### Features

| Feature | Description |
|---------|-------------|
| **Partner catalogs** | Live manga and manhwa from Thunderscans EN, Mgeko, Asura Scans, Comix and MangaFire, with browse, search and a row for each partner on Discover |
| **Filters and sorting** | The comics of Thunderscans EN, Mgeko and Asura Scans in one list on your phone: with or without a genre, by partner, type, length, finished or not, and in four orders. It also works without internet |
| **New chapters** | A comic in your library that got new ones is at the top of Discover, until you read in it |
| **Told before it costs** | Away from Wi-Fi, a message says that a chapter is out and how large it is. One press gets it over mobile data, or it waits for Wi-Fi |
| **Continue reading** | What else you already started comes right after, with the next chapter and your progress |
| **Every title has a page** | Author, artist, publisher, status, the date of the newest chapter, alternative titles, license, credit, description and chapters — for curated and source-only titles alike. A tap on a genre shows more of it, and similar comics are below the chapters |
| **More like this** | The genres of a comic lead to others, and comics close to it are one tap away. The date of the newest chapter says whether it still goes on |
| **Free comics** | Twenty openly licensed comics with their own page, separate from the partner catalog |
| **Ready means ready** | Every page of a chapter is opened before it says Ready. A missing or broken one is found before you sit down to read, and named |
| **Any number of chapters** | The next 10, all, 12 to 30, or single ones, with the room and time they need shown before you start |
| **Stay ahead** | Finish a chapter and the next one downloads, while you read or do something else |
| **Later, Paused, Dropped** | One tap says what you mean to do with a comic, and the downloads follow. Or let ten new chapters come at once, over Wi-Fi. What is on the phone stays |
| **Bad internet** | A page that was cut goes on where it stopped, and a tall one shows from its top while it loads. The first pages can be read while the rest arrives, and whoever jumps ahead gets that page next |
| **Read without keeping** | Read a chapter now, and it goes again a few minutes after you close it. Or keep it after all |
| **Background downloads** | They go on when the app is closed. If the phone stopped them, the app says so and what helps |
| **Long strips** | A webtoon scrolls as one piece without seams |
| **Auto-scroll** | One tap and the strip moves by itself, in five speeds. At the end it counts to five and goes on in the next chapter, unless you touch the screen |
| **Save or share a page** | Hold a finger on a page. All of it or what is on the screen goes to your photos or to somebody else, and the name of who made it goes along |
| **One endless strip** | If you like, chapters follow each other without a stop, down and back up, also one that is still downloading. A look back up doesn’t lose your place |
| **Pages** | One by one, right to left, or two side by side |
| **Lit by the comic** | Every screen takes its colors from the comic on it, and can be dimmed for the night |
| **Your place** | Kept to the line, not to the page. It stays when you turn the phone, and when you rename or move a file |
| **Your own lists** | Put any comic on lists of your own, such as "For the train". A list never downloads or removes anything |
| **History** | What you read on each day, and for how long. It never leaves your phone, and you can turn it off or delete it |
| **Search** | One search over your own sources and partner catalogs, by any of a title's names. The comics in that list are found while you type, also without internet and with a spelling mistake |
| **Storage** | Nothing is removed unless you ask, and there is Undo. One switch lets Yomu make room when the phone is nearly full, only with chapters you have read |
| **Backup file** | Takes your places, your statuses, your lists, your history, your settings and the list of your free comics to another phone, and stays up to date by itself after the first save. Pages, your own files and servers are not in it |
| **Moving in** | Bring your library from Mihon or Tachiyomi with the backup file it makes. Yomu looks for your comics at the partners, keeps your place in each, and lists those it couldn't find. Your categories and your history come along, and so does what you have paused, dropped or planned on a tracker such as AniList |
| **New versions** | Yomu says once when a new one is out, what is different and how large it is. One switch turns that off |
| **Home screen** | One widget goes on where you left off, one has your last five comics, and one shows what arrives. A long press on Yomu's icon has your last comics too |

### Sources

| Source | What you get |
|--------|--------------|
| **Your files** | CBZ, ZIP and folders of pictures. Not CBR or PDF. New chapters in a folder show up by themselves |
| **Your server** | Komga, Kavita, or anything else that speaks OPDS |
| **Free comics** | Twenty series, about 10,500 pages. They download from their makers' own sites, without a sign-in |
| **Thunderscans EN** | Live chapters, metadata, search and full-catalog browse, with permission. 15 curated titles |
| **Mgeko** | Live chapters, metadata, search and full-catalog browse, with permission. 10 curated titles |
| **Asura Scans** | Live chapters, metadata, search and full-catalog browse, with permission. 11 curated titles, including Solo Leveling and Solo Leveling: Ragnarok |
| **Comix** | Live chapters, metadata, search and full-catalog browse, with permission. 6 curated titles |
| **MangaFire** | Live chapters, metadata, search and full-catalog browse, with permission. 6 curated titles |
| **Official links** | For well-known manhwa and manga that Yomu does not host, a tap opens where the publisher has them |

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

These twenty comics are the free shelf: openly licensed, with no sign-in. The list is in
[scripts/shelf](scripts/shelf), and every entry names the page that gives the permission. A few first chapters are
inside the app so it works before the first download.

### Partner comics

Yomu includes live sources for five partner sites, each used with permission and credited in the app and in
[CREDITS.md](sources/src/main/resources/yomu/shelf/CREDITS.md):

| Partner | What is in Yomu |
|---------|-----------------|
| [Thunderscans EN](https://en-thunderscans.com/) | 15 curated titles, plus search and browse across the whole catalog |
| [Mgeko](https://www.mgeko.cc/) | 10 curated titles, plus search and browse across the whole catalog |
| [Asura Scans](https://asurascans.com/) | 11 curated titles, including Solo Leveling and Solo Leveling: Ragnarok, plus search and browse across the whole catalog |
| [Comix](https://comix.li/) | 6 curated titles, plus search and browse across the whole catalog |
| [MangaFire](https://mangafire.to/) | 6 curated titles, plus search and browse across the whole catalog |

Every partner title opens a page with its author, artist, publisher, status, genres, alternative titles, license,
credit, description and chapters. Covers and pages belong to their publishers and are shown with permission; Yomu's
own license does not cover them.

### What leaves your phone

| What | Where it goes |
|------|---------------|
| The words you search for | To your own servers, the partner catalogs, and [MangaBaka](https://mangabaka.org) when it is on. MangaBaka knows other names and official links, and one switch turns it off |
| The titles in a backup file of Mihon or Tachiyomi | To the partner catalogs and your own servers, when you pick such a file. The file itself stays on your phone |
| The question whether there is a newer Yomu | To GitHub, once a day at most while the app is open. It is the same question from every phone, and doesn't say which version you have. One switch turns it off |
| A look for a newer list of free comics | To GitHub, or jsDelivr's copy of it, when you open the search. Twice a day at most |
| Requests for the pages of free comics and partner titles, and looks for their new chapters | To the comics' own sites and to the partner sites. The first chapters of three comics are in the app |
| A look for the partners' lists of comics | To the partner sites, one page at a time, while Yomu is open and nobody reads. All of it once a month, the genres of Thunderscans EN once a week, and what is new twice a day at most |
| Requests for covers | To GitHub, jsDelivr's copy of it, or the partner sites. Some covers are in the app |

what you read stays with you. It isn't in Google's backup either.

### Modules

| Folder | What is in it |
|--------|---------------|
| `app/` | The app: library, discover and search, downloads, reader and settings |
| `comic/` | Reads names, ZIP files and pictures, and finds what is broken. Plain Kotlin, no Android |
| `source-api/` | What a place to get comics from has to offer |
| `sources/` | Those places: Komga, Kavita, OPDS, the free comics and the Thunderscans, Mgeko, Asura Scans, Comix and MangaFire sources |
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
