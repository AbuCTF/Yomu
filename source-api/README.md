# source-api

What Yomu knows about a place chapters come from. Plain Kotlin, no dependencies, JVM 17.

- `PageSource` is all the download engine needs: the pages of one chapter, with addresses that work now.
- `ChapterSource` adds what the screens need: browse, search, a series, its chapter list, and a check of the address and sign-in.
- `ArchiveSource` is for sources that only hand out a whole chapter as one CBZ file.
- `Rights` is the permission on record for a series. Without one, nothing is downloaded.

## Rules for a source

1. Ids are the source's own and never change. Not a title, not an address.
2. Chapters come in reading order. A chapter's number is a label, and text: 10.1 and 10.10 are two chapters.
3. `pages()` is called again when a download resumes, so it has to give the same names in the same order.
4. An `IOException` means trouble on the line, and the engine tries again. A `SourceException` means someone has to react: sign in, ask for permission, wait, or give up.
5. A chapter that may not be downloaded throws `NOT_ALLOWED` from `pages()`. The engine never sees an address for it.
6. An empty chapter list for a series that had chapters is a fault at the source. Never delete anything because of it.

## Rules for whoever uses one

1. Never save or log an address or its headers. They can hold the user's password or key.
2. Drop the headers when a redirect leads to another server. OkHttp drops `Authorization` only, and an API key travels in a header of its own.
3. Keep to `limits`.

New sources are compiled into the app, in the `sources` module. There are no add-ons to install.

Tests: `gradle :source-api:test`. Library versions: Kotlin 2.5.0, JUnit 6.1.3 (tests only).
