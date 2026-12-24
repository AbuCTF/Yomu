# sources

The places Yomu can download chapters from. Plain Kotlin on the JVM, version 17, and nothing newer than Android 8 has. Built on [source-api](../source-api).

| Package | What it does |
| --- | --- |
| `yomu.sources` | `SavedServer.open()` makes a source from what the user typed |
| `yomu.sources.open` | Pepper&Carrot, CC BY 4.0, no account |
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

## What the app has to do

- Allow plain `http` for servers the user adds. Most home servers have no certificate.
- Keep page addresses, headers and the address of an OPDS catalog out of logs, crash reports and backups. They can hold a password or key. Every page address of a Kavita server does.
- Offer Komga and Kavita by name when a server is added. Their catalogs work as OPDS too, but without single pages, page sizes or a search as good.
- Send the headers of a page as they are, `Accept-Encoding` included. Without it Kavita hides how long a picture is.
- Keep the title a list gave a series. Some catalogs do not repeat it when the series itself is opened.
- Say that `MangaBakaLookup` sends the typed words to an outside service, show its `credit`, and offer a switch. Off means passing null. It leaves out pornographic titles unless `adult` is set.
- Show `Rights.credit` with every open comic. The license asks for it.
- Copy a file picked with Android's file picker to a real file before `openComic`.
- Give `unpack` a folder without pages in it. It refuses one that has some, so a failed second try cannot spoil a finished chapter.
- Run `openComic` and everything on its result off the main thread.

## What it cannot see

- Komga leaves out a page without saying so when the file holds an empty or senseless picture. A chapter from there can then be complete by all Komga says and still miss a page. Kavita lists such a page, and it is refused.
- Komga and Kavita put chapter folders with full-width numbers in an old Japanese alphabet in the wrong order (1, 10, 2). The same file opened from the phone is in order.

## Adding a source

Only two kinds belong here: a server the user signs in to, and a comic whose rights holder says in public that it may be copied. The second kind records the license and the page that states it in `Rights`. No scan sites, no box for any link, nothing that gets around a lock on a file.

A new source gets a test class that runs `checkContract` against a fake server, plus the ways its real server can go wrong.

## Tests

`./gradlew :sources:test`. They need no internet: the fake server runs on the same computer, and the answers are written by hand after the servers' own code.

`LiveServerTest` reads a real server from end to end. It is skipped unless you name one:

```
YOMU_KOMGA="http://127.0.0.1:25600 <key>" YOMU_KAVITA="http://127.0.0.1:5000 <key>" ./gradlew :sources:test --tests '*LiveServerTest'
```

It passes with Komga 1.30.3 and Kavita 0.9.2, and with the OPDS catalogs of both. Pepper&Carrot and MangaBaka have not been tried live yet.

## Libraries

Kotlin, OkHttp, kotlinx-coroutines and kotlinx-serialization-json, all Apache-2.0. Only for tests: JUnit, MockWebServer and kotlinx-coroutines-test. Their versions are in [libs.versions.toml](../gradle/libs.versions.toml).
