# engine

Downloads chapters on a bad line and keeps them whole. Plain Kotlin, JVM 17, no Android code.

## What it promises

- **A chapter marked READY is whole.** Every page was walked to the end of its file, matched the size and checksum if the source gave them, and was flushed to disk before the chapter moved into the library in one step. The few exceptions below are marked and counted, as `flawed` or `gaps`.
- **A dropped, cut or stalled page is never held against the server.** It is asked for again. Only a bad answer uses up one of six tries. A chapter that is cut twenty times in a row lets others go first for ten minutes, later for an hour. If only a few pages are left and they are cut at the same place each time, it is not the line, and the waits grow up to a day. One that hears nothing at all lets others go first after five tries, or after two that waited to the end.
- **What has come of a page isn't fetched twice.** If the line is cut or the page is called back, the next request asks only for the rest. The server's mark says that it is still the same page, or else the last 4 KB come once more and have to be the same, and in the end the picture has to be whole. If a server can't do that, all of the page comes again. The beginnings of up to six pages are kept, in memory only.
- **What somebody waits for comes next.** `open` puts a chapter before all others, and `want` a page of it: then those after it follow, and what lies before it comes last. A page that is on its way for something else and would take long makes room, if its server has said that it can send the rest later.
- **A page is only given up if the source says it is gone, and says so again an hour later.** Up to three such pages become gaps in a READY chapter. More than that, and the chapter waits. Only new pages of a saved chapter can become gaps for another reason, as told below.
- **One bad page costs one page.** A repair fetches that page and leaves the rest alone, and the old version stays readable until the new one is there.
- **One bad chapter does not hold up the queue.** If all of its pages are refused it steps aside for five minutes, then a little longer each time, up to an hour, and so does the source if the next chapter fares no better. When it is back, the other chapters of that source go first until one of its own pages has arrived. If only a few pages are refused, it is five minutes, an hour, two hours, up to a day, and the source goes on. A time the server asks for is always kept.
- **One source in trouble does not hold up the others.** While it waits for its next try, or has sent nothing for twelve seconds, they go ahead. The request itself is not given up, because on a slow line a late answer is still an answer. Only if three later pages of the same chapter came first is a page asked for once more. A source that always starts slowly gets up to 48 seconds.
- **A chapter that comes as one CBZ is fetched in pieces of 1 MB,** and a piece that was cut goes on where it stopped. If the server cannot do pieces, the file is fetched in one go, up to 2 GB. Then each cut costs all of it, and so does a worker that is stopped halfway, so the waits get longer the more it has cost, up to a day. A file that is damaged at the source is not fetched whole again and again.
- **A file that is something else costs one piece.** RAR, 7-Zip and PDF files are known by how they begin, whatever their name says, and the chapter waits with `NOT_A_CBZ`. A file with a password is only noticed when all of it is here. After that, one piece a week is enough to see whether another file has taken its place.
- **A server that lies costs its own chapter and nothing else.** A file that claims more than 8 GB and a list of more than 10,000 pages are refused before anything is written down. A small file that unpacks to more than fifty times its size (past the first 32 MB) is stopped and deleted. If there is only too little room for the pages of a file, they go again before the phone is full, and the file stays for later.
- **A saved chapter is not given away for a remnant.** If its source has fewer than a quarter of the pages now, such as one picture that says that the chapter was taken down, what is saved stays, even if one of its pages needs a repair.
- **A saved chapter that is filled up at its source gets its new pages.** Some comics put a page into their newest chapter every few days. With `grow` the longer one is fetched when its turn comes, on Wi-Fi, and takes the place of the saved one in one step. Until then that one can be read. Pages that have the same name in the same place are copied from it, and all others are fetched again. The longer one has to have every page that is saved, with the same picture, or with the same name in the same place, and only a page whose file is really damaged here is no loss. Nobody waits longer than two or three days for what the server fails to give, whether it refuses it, never answers for this page alone, sends it broken in another way each time, or always cuts it at the same place. That is counted for each page by its place, so new pages and new names don't start it again, and a page that is refused for a moment does not suffer for the others. Up to three such pages become gaps, so that they don't keep the others away. They are asked for once more each time the chapter grows, without waiting for them again, and by `verify`. If the source has fewer pages than it says, if a saved page is not among them, if more than three are missing, if there is no list for just as long, or if not one new page can be had, what is saved stays, and the same version of the list is not believed a second time. A bad line is never a reason to give up. Chapters that come as one file are left as they are.
- **A chapter that came inside the app needs no line.** If `PageSource.isInside` says so, it arrives without a connection, without Wi-Fi and beside whatever the line is busy with, and none of it counts as mobile data. Its site neither holds it back nor hears of it. Only a pause and a full phone do, and its pages are checked like all others. When a new version of the app brings such a chapter along or leaves it out while it is still on its way, it starts anew, because the pictures in the app can be smaller ones than those of the site.
- **A page is kept as the source has it, even if it is odd.** A picture that never comes out whole is saved after a day, with a mark. In a CBZ whose own checksums say that nothing went wrong on the way, that happens at once.
- **Nothing is downloaded that nobody asked for.** Files that were removed are reported as MISSING, not fetched again.

What it cannot do: notice a flipped bit inside a JPEG when the source gives no checksum, or tell a "not available" picture from a real page unless it turns up in three places and a second try brings something else.

## What the app gives it

```kotlin
val engine = Engine(
    disk = FileDisk(File(context.filesDir, "chapters").toPath(), flush = ::osFsync),
    ledger = roomLedger,
    fetcher = HttpFetcher(okHttpClient),
    source = { id -> sources[id] },
    net = netState,            // StateFlow<Net>
    settings = settingsState,  // StateFlow<Settings>
    clock = androidClock,
    boot = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0),
    canShow = ::decodesSmall,
    openArchive = { path -> ComicArchive(File(root, path)) },
    onError = { log(it) },
)
```

One `Engine` per app, made once. Making it touches nothing on disk; the first call does. `source` is called on the engine's own thread, so `sources` has to be a `ConcurrentHashMap` or a map that never changes. A source must not block the thread it is called on.

- **Folder:** in `filesDir`, left out of Android's cloud backup and of the copy to a new phone. A database that comes back without its files makes every chapter MISSING.
- **`flush`:** open the path read-only with `Os.open`, then `Os.fsync` and `Os.close`. It is called for files and for folders. Android's `ErrnoException` may pass through, the engine knows what to do with it.
- **`Ledger`:** one Room entity with two text columns. `write` has to be one transaction, and the database opened with `synchronous=FULL` (a `RoomDatabase.Callback` with `onOpen { it.execSQL("PRAGMA synchronous=FULL") }`). It is never called on the thread of the caller.
- **`Net`:** `online` is NET_CAPABILITY_INTERNET without CAPTIVE_PORTAL. Do not use VALIDATED: it means that Google's servers answered, and on a very slow or filtered line they may not although the comics server does. `metered` is the lack of NOT_METERED, `wifi` is TRANSPORT_WIFI or ETHERNET.
- **`okHttpClient`:** any will do. The engine makes its own copy without a cache, so that no address with a key in it is written to the disk.
- **`Clock`:** `running()` is `SystemClock.elapsedRealtime()`, which counts sleep. `uptimeMillis()` would hide that the phone froze the app.
- **`canShow`:** decode with a large `inSampleSize` and return whether a bitmap came back. It may throw.
- **`openArchive`:** only for sources that hand out a whole chapter as one CBZ (OPDS). It connects the engine to the `sources` module:

```kotlin
class ComicArchive(file: File) : Archive {
    private val comic = openComic(file)
    override val pages = comic.pages.map { it.name }
    override fun read(index: Int): ByteArray? =
        try { comic.open(comic.pages[index]).use { it.readBytes() } }
        catch (_: ZipException) { null } catch (_: EOFException) { null }   // a damaged page
    override fun close() = comic.close()
}
```

## How the app uses it

```kotlin
engine.start()                    // at app start: puts right what the last stop left behind
engine.started                    // StateFlow. Until it is true, an empty list of chapters means nothing yet
engine.add(labels)                // bulk, in this order. onMobile = true after the user agreed to use mobile data
engine.nextUp(nextFiveUnread)     // whenever the reader moves to another chapter
engine.open(label)                // before the reader shows a chapter; it jumps the queue if it is not whole
engine.grow(label, pages, mark)   // when a new list of the source has more pages for a saved chapter. The mark is what the list says about this chapter, such as its revision
engine.stay(keys)                 // these saved chapters are not to grow after all. They stay as they are
engine.growAgain(keys)            // somebody takes that back
engine.pages(key)                 // files for the reader, call off the main thread
engine.close(key)                 // when the reader leaves it; old files of repaired pages go now
engine.first(keys); engine.delete(keys); engine.verify(keys); engine.retry(keys); engine.pause(true); engine.signedIn(sourceId)
engine.chapters                   // StateFlow with the status of every chapter
engine.pace                       // speed, and what is left
```

`Shown.path` is relative to the folder: `File(root, path)`. Ask for `pages` again whenever the chapter's status changes, because a page moves once when its chapter becomes whole. If a file is gone when you open it, ask again. Show what `pages` gives at once and let `open` run beside it: `open` may have to wait for the engine's thread.

A page with a `flaw` may still have a `path`: show it, and say that something is wrong with it. Without a `path`, show the flaw in its place. A page with neither has not arrived yet. `Status.total` is 0 until it is known. While `inMegabytes` is true, `done` and `total` count megabytes of the file, not pages, and with some servers the total stays 0 until the end.

A saved chapter that grows is READY, with `toFix` above 0. As soon as its new list is known, `done`, `total` and `bytes` say how far the longer version is, while `pages` still gives the saved one. When it is given up, they are again what they were before.

- **Once a call has begun, it runs to its end,** even if the screen that made it is closed. But a launch in a scope that is already over does nothing at all, so call `close` from a scope that lives as long as the app, not from `viewModelScope` in `onCleared`.
- **The calls throw an IOException if the database cannot be written,** most likely because the phone is full. Catch it and say so. `delete` still works then.

## Keeping it running

Nothing happens unless somebody calls `work()`, and it is fine if several do.

- **App in front:** `engine.work()` while `ProcessLifecycleOwner` is started. The scope of one screen ends when the phone is turned, and the pages on their way would start again.
- **Android 14 and up:** a user-initiated transfer job running `engine.work(patienceMs = 60_000)`. It can only be scheduled while the app is visible, so do it after `add`, `open` or `retry`. Look first whether it is there already (`getPendingJob`), because scheduling it again stops it. It needs RUN_USER_INITIATED_JOBS, a notification and a required network with INTERNET.
- **Android 8 to 13:** a WorkManager worker with a foreground notification (type dataSync) running the same, also started while the app is visible.
- **To go on later:** when `work` returns, enqueue a plain WorkManager request without a foreground notification, with APPEND_OR_REPLACE and an initial delay up to `until`. It runs `work` for up to nine minutes and enqueues itself again if there is more. Android does not let the other two start from the background.

With a patience, `work` returns a `Rest` when nothing can be done for that long, or nothing has arrived for a quarter of an hour. `until` is the time of day to try again, null if only something from outside can change it. `whys` names everything chapters are waiting for: if NEEDS_WIFI or NO_CONNECTION is among them, also ask for a run when that network is there. Cancel the coroutine to stop. Only the pages on their way are lost.

Some phones freeze apps seconds after they leave the screen. The engine notices, starts those pages again and blames nobody.

## Files

| File | What is in it |
| --- | --- |
| `Engine.kt` | the calls above and the queue |
| `Store.kt` | the folders, saving, repairing, recovering |
| `Rows.kt` | what is remembered about each chapter |
| `Fetcher.kt` | getting one page over HTTP |
| `ImageCheck.kt` | whether an image file is whole: JPEG, PNG, GIF, WebP, AVIF, HEIC. Others are kept after a day of trying |
| `Disk.kt` | the few file operations, so that the tests can pull the plug |

## Tests

`./gradlew :engine:test`. No internet, no stored pictures. They run on a pretend clock, so days pass in milliseconds.

- `EngineTest`, `BadDayTest`, `StandstillTest` and `HostTest` have the queue: the usual cases, the days on which something goes wrong for hours, what one page, chapter or source in trouble does to the others, and the calls from the app, partly on real threads.
- `SafeguardTest` and `RuleTest` have the small rules, one by one. They come from breaking the code on purpose in 643 places and writing a test for each mistake that went unnoticed and made a difference.
- `ArchiveTest`, `ArchiveTroubleTest`, `ArchiveCostTest` and `ArchiveServerTest` have the chapters that come as one file: the usual cases, everything that goes wrong with them, what they may cost on a bad line, and odd servers, with the real fetcher and a real disk.
- `GrowTest` has the saved chapters that get more pages, also with the app killed or the power gone at every step.
- `FetcherTest` and `ImageCheckTest` have single answers of a server and single pictures, `FileDiskTest` the real file system.
- `StorageTest` lets one flush, one read or the database fail at a bad moment. `FaultTest` does it at every step, one after the other, and also with the app killed or the power gone right after it.
- `CrashTest` kills the app or cuts the power at every step on the disk, restarts, and checks what is left. It also switches each safeguard off to prove that it would notice. More rounds, and every single step in `FaultTest`: `-Dyomu.rounds=20`.
- `SoakTest` runs two days in which the line, the servers, the phone and the user all misbehave at random, and in a third of the runs the disk and the database too. `ArchiveSoakTest` does the same with chapters that come as one file. More runs: `-Dyomu.soaks=3000`, and others with `-Dyomu.first=50000`. Run this after every change to the queue.

Libraries: Kotlin, coroutines, kotlinx-serialization-json and OkHttp, and MockWebServer for the tests, all Apache-2.0. JUnit is EPL-2.0 and only used by the tests. Their versions are in [libs.versions.toml](../gradle/libs.versions.toml).
