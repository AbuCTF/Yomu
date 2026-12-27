# How Yomu works

## Modules

`comic/` knows comics and nothing of Android: what a file name says, what is in a ZIP file, how large a picture is and whether it is whole. `app/` has the library, the reader and everything on the screen. `source-api/` says what a place to get comics from has to offer, and `sources/` has those places. `engine/` downloads chapters from them and keeps them whole. [sources](../sources/README.md) and [engine](../engine/README.md) say what they promise and what the app has to do.

## From a folder to Ready

1. `Library.addFolder` lists the folder that was picked. `findSeries` turns folder and file names into series, volumes and chapters. Numbers stay text, because 10.1 and 10.10 are two chapters. A folder called "Volume 2" belongs to the series above it.
2. Every chapter is checked in the background, two at a time. `check` reads each page to its last byte: checksum, the end mark of the picture, a real decode at a small size. A hole in the page numbers counts as a missing page. A page that couldn't be read gets a second try before it is called damaged.
3. The result is one of four: ready, some pages missing or damaged, can't be opened, or the file is gone. A card or server that stops answering in the middle counts as gone, not as damage, and is looked at again later. What is wrong with which page is stored, so the reader can show a note at that place at once and at the right height.
4. While a chapter is open for that, Yomu makes a small picture of its art, and for the first chapter also a large one that stands for the series. `stretchOf` looks for the longest piece of a page without empty space, and pages with only words give none. Nothing is cut out of a comic whose license doesn't allow changes. The pictures stay when the chapter is removed from the phone.
5. Each time someone comes back to the app, it looks into the picked folders again. A folder that can't be reached, such as a memory card that is out, changes nothing. What is gone is marked before anything new is added. A folder that somebody sends away is written down first, because the others are looked through before it goes, and the app may end in between. Its comics leave with it, and are back with their places once it is picked again.

## The partners' lists

`Catalog` in `sources/` keeps the whole lists of Thunderscans EN, Mgeko and Asura Scans on the phone: for each comic its title, genres, type, number of chapters, rating and the date of the newest chapter, close to 9,000 comics in about 2 MB. Filters, sorting, similar comics and the search while somebody types all work on that, so they answer at once and need no internet.

`PartnerLists` decides when a site is asked. It takes one page after the other with a pause between them, only while Yomu is open and nobody reads, and the pace of the site's source holds on top of it. So the longest list, 298 pages, is there after some twenty minutes, and the comics with the newest chapters come first. Later only the first pages are asked for again, twelve hours after the last look, until one has nothing new. If that takes 40 pages, or 20 on mobile data, they become the beginning of a whole new pass. Once a week each genre of Thunderscans EN is asked for what is new in it. Once a month all of it comes again, to find what has gone: a comic that was in neither of the last two passes, because one that gets a chapter meanwhile can slip through a single one. On mobile data it stops after 20 pages of a list, unless somebody asks for more. A site that doesn't answer rests for a minute, and then three times as long each time, up to two hours. One that says for how long it wants to be left alone is left alone for so long.

The file has one line for each fact, and a later line counts more, so a page is added at its end without writing all of it again. What the page of a comic says about its genres and dates goes into it too. Nothing of it is in a backup, because all of it can be asked for again.

Each site writes its genres in its own way, and `Genres` gives them one name. It also says which comics are for adults. Those are left out until somebody turns them on, in the lists and in the search, and the search says how many it left out. Some have no place in Yomu at all. The list of Thunderscans EN says no genres. So those that decide this are asked for before the list itself, and a comic that is new there stays out of sight until they were asked for again. `Downloads.look` stands before every way into the library, and refuses a comic whose own page has such a genre.

The app reads the lists from the phone as it starts, and asks nobody for that. Only Discover, the search, the lists themselves and the page of a partner's comic let it ask the sites.

## From a source to Ready

A chapter from a source is a row in the library like any other. Its state is AWAY until all of it is on the phone. `Downloads` brings the two sides together: the engine knows which page of which chapter is here, and the library knows the series and what was read.

Before anybody searches, the Discover tab shows the partner catalogs and the free comics. `Shelf` in `sources/` reads them from a list inside the app, together with well-known titles that are only published elsewhere, which search and title pages can show without a download. Partner titles come live from Thunderscans EN, Mgeko, Asura Scans, Comix and MangaFire; free comics come from their makers' own sites, except for a few first chapters that are in the app. Covers come from the app, from the branch `shelf` on GitHub, or from the partner sites, and only when they are in sight. How the list is made is in [scripts/shelf](../scripts/shelf/README.md).

1. `Finder` asks every source at once, 600 ms after the last letter. One that is slow or off says so on its own line and holds up nobody.
2. `Downloads.look` asks for one series and its chapters, in one request if its site has both on one page, and the sheet shows what they are and how large. A source that doesn't say its comics may be downloaded gets no button.
3. `Downloads.begin` writes the series and all its chapters into the library, and hands the chosen ones to the engine. It says what it did, so that `takeBack` can undo exactly that. A series of the same title that so far only had files goes on with the source: a chapter that is here as a file isn't fetched again.
4. The engine gets the chapters page by page and checks each one. When the last page is here, the row is NEW, and Yomu looks at every page of it the same way as at a file. Only then it is ready.
5. A chapter that somebody removes goes back to AWAY. It is off the screen at once, and off the phone when the line with "Undo" has left. What was read of it stays.

New chapters are looked for when someone opens the app, for each series at most every six hours, and twice a day while nobody looks. A list is small, so that look also uses mobile data. With "Only on Wi-Fi" it does so only for the comics whose new chapters somebody wants to have or to hear of, and never abroad. What comes over Wi-Fi is told once it is here. What waits for Wi-Fi, and what somebody only wants to hear of, is told at once, with its size as far as the chapters that are here let Yomu guess it. That happens in `Background.tellOut`, and one note per comic names all that is out. The note itself remembers which chapters those are and what happens with them, so a later run knows whether it still has to say that they are here, and a pause or its end puts the words right. A source that suddenly has none is not believed, and nothing is removed because of it. If a saved chapter has more pages in the new list, the longer one is fetched too where new chapters come by themselves. The saved one stays until that is whole, and whoever had read all of it goes on at the first new page. That is only so if the new pages are behind the old ones, as far as their sizes tell: in any other version nobody knows where that place is, and what was read stays read. "Stop all" ends this too, and takes nothing away.

What somebody means to do with a comic is its `Aim`: read it, wait for ten new chapters, or leave it for later, paused or dropped. Only `Downloads` acts on it, in the one place where new chapters come in and where the next ones are fetched. While a comic stands still, whatever would have come by itself is put `aside` instead, and comes when somebody goes on with it. New chapters that wait for each other come once there are ten and the phone is on Wi-Fi. Without Wi-Fi that is the moment in which a note says so, and one press gets all ten over mobile data. A chapter that somebody asks for comes always, and none ever leaves the phone because of a status. Nobody is told of the new chapters of a comic that stands still, and the source of a dropped one isn't asked at all.

What a source says about a comic, such as who drew it and its genres, is kept with the comic, so its page is the same without internet. The source is asked again when somebody opens that page online, and what it leaves out then stays as it was. A comic from the list inside the app needs none of that: its page shows what the list says, and its source isn't asked.

The address of a server and its key are encrypted with a key that never leaves the phone's own key store. They are in no log and in no backup. Plain http is allowed, because most servers at home have nothing else.

## Reading what still arrives

A chapter that is opened before it is whole goes to the front of all downloads, and the five after it come next. The reader gets the pages from the first one up to the first gap, and a panel after them says how far the rest is. A page that comes takes the place of the panel, and nothing above it moves. If four pages after a gap are here already, the missing one is late: the strip goes on below it, and the page is put in when it comes. Whoever comes back to a place in the middle, or jumps to a page that isn't here, gets that one next, and those after it. All that they have passed over comes last. One card stands for it in the strip, and nothing on the screen moves when those pages take their places. Nobody has finished a chapter that isn't whole. The first pages of a strip can look like those of a book, so what they look like only counts until the rest is here.

A page of a strip can be many screens tall. The one that somebody waits for, and the one after theirs, is shown from its top while the rest of it still comes. Twice a second the reader looks at what is here of it, if that has grown by a sixteenth. The picture decoder makes something of half a file, and fills the rest with grey or black, so only the rows above that are drawn, and a line below them says that the rest is coming. A strip that moves by itself stops there, and goes on once there is half a screen more to read. What is on the screen stays there when more comes, and also when the page is whole. In a book a page is there as a whole or not at all.

"Only on Wi-Fi" also holds for a chapter that somebody opened. The panel offers mobile data instead.

A chapter can also be read without keeping it. It comes in the same way as any other, with the same checks, and goes ten minutes after it was closed, or after a few seconds if it wasn't whole by then. `Passing` says which chapters these are and since when nobody has them open. It is written down, so they also go if the app ended in between. The next chapter comes along for the same reason once somebody reads, and only that one. A chapter that somebody has downloaded is never one of them. Whoever keeps one, or asks for it anywhere else, takes it off that list. One that was put `aside`, or that somebody had removed, still counts as that while it is read. Without "Keep chapters you open", in the settings, every chapter that is opened before anybody has asked for it is read like that. Only what a comic gets by itself stays, and one that is paused or dropped gets nothing by itself.

## While nobody looks

Someone who opens the app gets everything there, so the downloads run in the app itself for as long as it is on the screen. For the time after that, `Background` asks Android as soon as there is something to do, because it only says yes while the app is open. From Android 14 on it is a transfer job, which may take as long as it needs, before that a worker with a notification. When there is nothing left to do for now, both end at once, and a plain worker comes back when the source can be asked again or the Wi-Fi is there.

Some phones stop all of this to save their battery. So the time is written down every half minute while a job runs. If an old time is found later, the job was cut off, and the Downloads tab says so and what helps.

## Which file is which

What was read must survive when someone renames, moves or copies comics. So all files that were found are matched to the known ones first, over the whole library, and only then are series and chapters written. `whichIsWhich` goes from the surest sign to the weakest:

1. The same document with the same size. Not the same address, because that depends on the folder that was picked.
2. The same name and size as a file that is gone. Somebody moved it.
3. The same number and size as a file that is gone, if it is the only one that fits. Somebody renamed it.
4. The same document with another size. Somebody put a better file in its place.

A file that nothing fits is new, or takes the place of a gone chapter with the same number. A series follows its files to a folder with another name, if most of them are there. A single chapter that was moved goes to the other series and takes along what was read of it, also while it is open in the reader. A series that is only called "Chapter 12", because one file was picked, gives way to the folder with all of them. An exact copy on another card stays out until the first one is gone.

Yomu has its own ZIP reader. Android's needs a path, which picked files don't have, and it says no to a whole file for one bad entry. Ours takes the pages that are whole and says which ones aren't. Sizes in a file are only claims: nothing sets memory aside before the claim is checked against how much is really there.

## The strip

A webtoon chapter can be 100,000 pixels high. `StripLayout` knows the height of every page before one is decoded, from the check. So the scroll never jumps, and a place is a page and a part of it, not a number of pixels.

`Pictures` cuts pages into tiles 1,024 lines high and as wide as the screen needs. It decodes what is on the screen first, then what comes next in the direction of the finger, and lets go of what is far away. The budget is a share of the memory that Android gives the app. Tiles are drawn without a gap, because their edges are rounded once, for the whole strip.

Whoever scrolls fast comes to pages that aren't decoded yet. They show a soft copy of themselves, 100 pixels wide, until the sharp tiles are there. `SoftCopies` makes one small file of them for each chapter, in the background after the check, and none if the phone is nearly full.

With "One endless strip" the next chapter is put below three screens before the open ones end, and the one before above as long as somebody is less than three screens below their start. What is above the screen changes the height of the strip and its place by the same number of pixels, in the same picture, so nothing on the screen moves, also in the middle of a stroke. A chapter whose beginning is more than six screens above the screen lets go of what is before it, and more than one chapter ahead isn't kept beyond seven screens. The next chapter can still be on its way: it comes in with its first page. The one before has to be all here, and a file that a storage app may have to fetch first is only opened for it once somebody goes up. Between two chapters is a line with the name of the next one. If somebody is looking at the end of a chapter when the next one comes in, that end stays what it is until it is out of sight.

Auto-scroll moves the strip by the same whole number of pixels in every picture, or thin lines would shimmer. At the end of what is open the strip asks whether it goes on, and the reader answers once there is something to read in the next chapter. That can be on its way, but not one that nobody has asked for. A finger only holds it, a tap ends it, and after 20 minutes without one it ends by itself and offers the way back.

Whoever jumps gets a way back to where they were: from the slider, from one chapter to another before the end of it, and from a stroke that goes past more than five screens. The first of several places counts, it goes once somebody has read on for three screens, and the chapters that a stroke has run through are as they were before for whoever goes back.

A page that somebody saves is the same file, byte for byte, plus its credit and license as XMP where it comes from a site and its kind of file has a place for that. What is on the screen is drawn anew from the pages, as sharp as they are, with a line below it that says who made it. A license that allows no changes only leaves the whole page. Android 10 and newer take it among the photos without a permission, before that somebody picks the place. Another app gets it as a file in the cache that only this one app may read, and a WebP or AVIF becomes a JPEG for it.

Pages, for manga, use the same tiles in a pager. Two side by side are one place in it, a `Spread`. The cover, a page that is wide already and one that can't be shown stay alone. A chapter that still arrives has single pages, or the one that somebody looks at would change its side with every page that comes.

## The backup file

It is JSON, with how far somebody is in every chapter, what they mean to do with each comic, what they have read on which day, their own lists, what they chose in the settings, and the comics of their library that everybody can get. Series and chapters are in it by name, so it fits a library that was put together again from the same comics. It also says how many pages a chapter had for whoever has read in it, so that one that has more of them on the next phone isn't taken for read. It has no server, no key and nothing that was searched for, and so no comic from somebody's own server either. When it comes back, the later place counts, for each chapter on its own. A comic that is back gets no chapter before somebody asks for one.

After the first save `Keeper` writes it again by itself when somebody leaves the app: once a day at most, only if something is different, and never while the library is empty.

`Copies` keeps two copies of the database on the phone, from two different days. Android deletes a damaged database and begins an empty one. Then the last copy that is whole takes its place, and the library says from which day it is. Whoever opens the library in that moment waits for the copy. The backup file may know what the copy doesn’t, so it is read back once before it is written again.

## Moving in

`readMihonBackup` in `comic/` reads the backup file of Mihon and of Tachiyomi: a list of comics in Protobuf, usually packed with gzip. It takes only what Yomu needs from it, which is the title and the site of each comic, the lists it is on, whether it is paused, dropped or planned, and for each chapter its name, its number, how far somebody has read, when that was and for how long. Everything else in the file is skipped, also the sign-ins that it can hold. A damaged file gives the comics that come before the damage.

`MovingIn` first looks in the library, by all the names of what is there, and then asks the partners and the user's own servers, for three comics at a time. `SameTitle` decides what is the same comic: the same letters and digits, without an addition such as "(Official)". A title that is only similar counts as not found, because a wrong comic with somebody's places in it is worse than none. If the site that the file names has it, that one is taken, and otherwise the one with the most chapters. A source that has failed for three comics in a row is left alone, and the list says which one that was. If that is the site that the file names, another one that has the comic is only offered until somebody tries again.

Nothing goes into the library before somebody says so, and each comic can be left out. Chapters are matched by volume and number, or by name if they have no number. A whole volume that a server lists under the number 3 is not chapter 3. A place inside of a chapter is only taken over from the same site, since another one cuts its pages in another way. What was read later on this phone stays. Afterwards no chapter downloads before somebody asks for one, because with a few hundred comics that could be more than the phone has room for.

Mihon has no status of its own for a comic. The file only has what services such as AniList or MyAnimeList say, each with its own numbers. "On hold" becomes Paused, "dropped" Dropped and "plan to read" Later, and everything else is Reading. If two services disagree, or a planned comic is begun, the comic is Reading. Only a comic that comes in new gets a status from the file, and not if somebody has read on in it here since, or has already chosen one here before they took it out. It is written in the same step that puts the comic into the library, so a phone that gets full in between can't lose it. A comic in the library stays as it is, since a status can stop its downloads. Those that come in paused, dropped or for later aren't among the ones whose chapters somebody is asked about.

The categories become lists, and one with the same name as a list of Yomu's is that list. A category that none of the comics is in doesn't become one. Older versions of Mihon could give two categories the same number, and those are one list with both names, because the file doesn't say which of them a comic is in.

For the history Mihon keeps only the last time somebody read a chapter, and how long they read it altogether, so all of that counts for this one day. A day that the history has already keeps the longer of the two times. Of a chapter that has other days in the history, only the time beyond those is added, so a newer file doesn't count the time of an older one again. Whoever has turned the history off gets none.

## Your place

`Progress` is apart from the chapter's file. It stays when a series leaves the library or a file disappears, and it is there again when they come back. `Purpose`, what somebody means to do with a comic, is kept in the same way. The place is written when the scroll rests, when the app leaves the screen and when the chapter changes.

Somebody's own reading lists are an `OwnList` each, with a `Listed` for every comic on it. They hang on the comic in the same way, so one that leaves the library is on its lists again when it comes back. They know nothing of downloads, and `Downloads` knows nothing of them. When a backup file brings lists, those with the same name become one, and nothing leaves it.

How long somebody reads is counted from one movement of the page to the next, at most two minutes of it, and not at all while the app is off the screen. It is written down together with the place, as a `Sitting`: one row for each chapter and day, with the names of that day, so the history outlives the comic. The day is the one of the phone's calendar then. A look into a chapter that isn't reading leaves nothing there.

Whoever scrolls up into the chapter before only looks at first. Nothing is written down for that one, and their place is still the one below. After three screens there, or 20 seconds, they read it.

Whoever left in the middle of a chapter is back in it when the app opens again within two hours, also if Android has ended it. Later it opens on the library.

It goes along when Android moves the apps from one phone straight to the next, from Android 9 on. It is left out of Android's backup on Google's servers, so uninstalling Yomu deletes it.

## Outside of the app

`Widgets` draws each widget as one picture in the light of its comic, because the home screen has none of the app's letters, and only the second line and the buttons are real ones. The widget with five comics has a part over each cover that can be pressed. A tap there doesn't lead to a certain chapter but to the one that is next by then, since a phone can freeze the app for hours and the widget with it. `Shortcuts` does the same for the icon, whenever somebody leaves the app. A comic that may not be cut stands whole in both.

Everything that leads into the app carries a secret of this phone, and nothing without it leads anywhere.

## A new version

`Releases` asks GitHub for the last release, and only if that is newer for the list of those before it. The question has no version and nothing else about the phone in it, so the phone itself finds out which of them are new to it. The changes come from the notes of the releases, without those that are only about the code. `Newer` asks once a day at most while somebody has the app open, keeps the answer on the phone and tells of each version once. The browser downloads the file and Android installs it, so Yomu needs no permission for that. A build that isn't a release never asks, because none of them takes its place.

## Tests

`comic/` has plain tests, among them thousands of files broken at random: each must give a result, never a crash. `app/` runs the real app on the PC with Robolectric, on a stand-in for the phone's storage. Downloads come from a small server in the test, over a real connection that the test can slow down, cut and refuse. One test does all of that in a random order and closes the app in between, and in the end every page has to be the one that the source has. The tests whose names end in `ShotsTest`, and `NewScreensTest`, take a picture of every screen for a person to look at.
