# sources

The places Yomu can download chapters from. Plain Kotlin on the JVM, version 17, and nothing newer than Android 8 has. Built on [source-api](../source-api).

| Package | What it does |
| --- | --- |
| `yomu.sources` | `SavedServer.open()` makes a source from what the user typed |
| `yomu.sources.shelf` | The comics that are there from the first start, with genres, covers and texts |
| `yomu.sources.open` | Pepper&Carrot, CC BY 4.0, and Thunderscans EN, Mgeko, Asura Scans, Comix and MangaFire, used with permission, no account |
| `yomu.sources.catalog` | The whole lists of Thunderscans EN, Mgeko and Asura Scans on the phone, with filters, orders and similar comics |
| `yomu.sources.komga`, `.kavita`, `.opds` | A server the user signs in to |
| `yomu.sources.cbz` | Opens CBZ and ZIP files and folders of pictures, damaged and hostile ones included |
| `yomu.sources.search` | One title search over all sources, with official links for what none of them has |
| `yomu.sources.net` | Sends the requests: pace, sign-in, redirects, errors |

## Using it

```kotlin
val http = OkHttpClient()                                 // one for the whole app
val server = SavedServer(newServerId(), ServerKind.KOMGA, "Komga at home", "192.168.1.20:25600")
val komga = server.open(http, Credential.ApiKey(key))
komga.check().warnings                                    // show these when the server is added

val search = TitleSearch(listOf(komga, PepperCarrotSource(http)), MangaBakaLookup(http))
search.search("solo leveling").collect { show(it) }

openComic(file).use { comic -> comic.unpack(folder) { page -> check(page) } }
```

The comics that come with the app:

```kotlin
val inside = Inside()                                     // covers and chapters that are in the app
val http = OkHttpClient.Builder().addInterceptor(inside).build()
val folder = File(filesDir, "shelf")
val shelf = Shelf(http, folder, live = listOf(PepperCarrotSource(http, inside = inside, folder = folder), ThunderscansSource(http), MgekoSource(http), AsuraScansSource(http), ComixSource(http, keys = keys), MangaFireSource(http, keys = keys)))
shelf.items                                               // StateFlow<List<ShelfItem>>, in the order to show them
shelf.genres()                                            // the most common one first
shelf.elsewhere                                           // well-known titles, with official links for search and title pages
shelf.sources                                             // give these to the downloader and to TitleSearch
shelf.refresh()                                           // when the screen opens. Looks for a newer list twice a day at most
```

## What the app has to do

- Allow plain `http` for servers the user adds. Most home servers have no certificate.
- Keep page addresses, headers and the address of an OPDS catalog out of logs, crash reports and backups. They can hold a password or key. Every page address of a Kavita server does.
- Offer Komga and Kavita by name when a server is added. Their catalogs work as OPDS too, but without single pages, page sizes or a search as good.
- Send the headers of a page as they are, `Accept-Encoding` included. Without it Kavita hides how long a picture is.
- Keep the title a list gave a series. Some catalogs do not repeat it when the series itself is opened.
- Say that `MangaBakaLookup` sends the typed words to an outside service, show its `credit`, and offer a switch. Off means passing null. It leaves out pornographic titles unless `adult` is set.
- Show `Rights.credit` with every open comic. The license asks for it. `authors` is empty where nobody says who made it. A partner site, in `PARTNERS`, is never its author.
- Copy a file picked with Android's file picker to a real file before `openComic`.
- Expect a `SourceException` from `openComic`. It is an `OtherFile` if the file is whole and no comic that can be opened, such as a RAR file or one with a password. Then it makes no sense to download it again.
- Give `unpack` a folder without pages in it. It refuses one that has some, so a failed second try cannot spoil a finished chapter.
- Run `openComic` and everything on its result off the main thread.

## The shelf

The list is a set of files in `src/main/resources/yomu/shelf`, made by [scripts/shelf](../scripts/shelf) from `picks.json`, which is written by hand. There is one source for each site, so a site that is down does not stop the others. A newer list can come from the branch `shelf` of the repository, without a new version of the app.

- Touch `items` or `sources` for the first time off the main thread. It reads the list.
- `light` has the four numbers of a comic's light and the number of the rule that made them. Where that isn't the app's own `ComicLight.RULE`, work them out from `scene`, or from the cover of a comic without one. It is null for a comic without a small cover.
- `scene` is the large picture, higher than wide. It is up to 1080 wide and narrower where the comic's own pages are. `focusX` and `focusY` say what to keep in sight.
- Covers in the app need no connection. While `Picture.page.url` is an address at the comic's own site, ask for it only when it comes into sight.
- `mayCrop` is false for licenses that allow no changes. Show its cover and its scene whole, with the color around them. Such a scene has the title in it.
- `mature` is true for comics with hard subjects. Say so before the first chapter.
- `chapterBytes` is null while nobody has measured the pages. Leave the size out then, do not guess.
- `ChapterSource.isInside(chapter)` is true for a chapter whose pages are in the app. Take it without a connection and do not count it as mobile data. `ShelfItem.inside` says how many a series has.
- `elsewhere` has no pictures on purpose. The covers belong to the publishers.

`MangaBakaLookup` is also a `TitleCharts`: `chart(Chart.POPULAR, TitleKind.MANHWA)` gives popular titles with covers, live from MangaBaka. The same switch, the same credit and the same pace as for the search. Never save or ship those covers. Its parameter names come from the service's documentation and have not been tried live.

## The partners' lists

```kotlin
val catalog = Catalog(File(filesDir, "catalog"), shelf.sources.filterIsInstance<Listed>())
catalog.open()                                            // what is on the phone already
while (catalog.isDue("mgeko")) { catalog.step("mgeko"); delay(3_000) }
val entries = catalog.state.value!!.entries               // StateFlow, a new one after each step
entries.fitting(Wanted(with = setOf("Fantasy"), without = setOf("Romance"), order = Order.BEST))
entries.similarTo("Solo Leveling", setOf("Action", "Fantasy"))
```

- A partner whose list can be kept is `Listed`: `listed` gives a page of it, the newest chapters first. What the list leaves out can come from `ofGenre` and `lately`, as for Thunderscans EN, whose list has neither genres nor dates.
- `step` asks for one page, the one that is needed most. Who calls it chooses the pause after it.
- Call `learn` with whatever a site says about one comic, its page or only its chapters. That is more than the list says.
- `State.isBarred` is true for a comic that has no place in the app, and for a new one as long as nobody knows whether it has. Leave it out, wherever it comes from. `State.isMature` knows of those for adults, also of one that the list hasn't come to yet.
- `State.prepare` does what the first search would have to wait for. Call it off the main thread when the search opens.
- Entries with `mature` are only in the result if `Wanted.showsMature` says so.

## What it cannot see

- The lists of Mgeko and Thunderscans EN say how long ago a chapter came, and no exact date. "3 weeks" is only close to it, and the catalog keeps the first answer for each chapter, because that is the closest. The page of a comic says the day. Once somebody has opened it, that counts if it is later.
- Komga leaves out a page without saying so when the file holds an empty or senseless picture. A chapter from there can then be complete by all Komga says and still miss a page. Kavita lists such a page, and it is refused.
- Komga and Kavita put chapter folders with full-width numbers in an old Japanese alphabet in the wrong order (1, 10, 2). The same file opened from the phone is in order.

## Adding a source

A source records its permission and the page that states it in `Rights`. Nothing gets around a lock on a file.

A comic whose creator only has a website does not need a source of its own. It goes into `scripts/shelf/picks.json`: who made it, the license, the page that says so, a text in our own words, and the recipe that finds the pages. Nothing is shown without all of that.

If one page of a site has both what it says about a series and all of its chapters, make the source a `WholeSource`, so that the page is loaded once.

A new source gets a test class that runs `checkContract` against a fake server, plus the ways its real server can go wrong.

## Tests

`./gradlew :sources:test`. They need no internet: the fake server runs on the same computer, and the answers are written by hand after the servers' own code.

`LiveServerTest` reads a real server from end to end. It is skipped unless you name one:

```
YOMU_KOMGA="http://127.0.0.1:25600 <key>" YOMU_KAVITA="http://127.0.0.1:5000 <key>" ./gradlew :sources:test --tests '*LiveServerTest'
```

It passes with Komga 1.30.3 and Kavita 0.9.2, and with the OPDS catalogs of both. `LiveShelfTest` in the app downloads a chapter of every free comic from its real site, and all of them arrived, except for two books that are too large for a test. MangaBaka has not been tried live yet.

## Libraries

Kotlin, OkHttp, kotlinx-coroutines and kotlinx-serialization-json, all Apache-2.0. Only for tests: JUnit, MockWebServer and kotlinx-coroutines-test. Their versions are in [libs.versions.toml](../gradle/libs.versions.toml).
