# Working on Yomu

## Before you start

- `./gradlew testDebugUnitTest test` takes a few minutes and needs no phone.
- After a change to a screen, look at it. `ShotsTest` puts every screen in `app/build/shots`, on a small phone, a large one and a tablet, with large text, by day and by night.
- `java scripts/DrawSamples.java samples` draws the sample comics again.

## What belongs in here

- No scraper for sites that show comics without a license, and no downloader for any link that someone pastes. Yomu is for files you have and for places that allow it.
- No page of a real comic in a test. The samples are drawn by a script. The few chapters that come with the app are under CC0, CC BY or CC BY-SA, and only made smaller, with their credit beside them.
- Only libraries under MIT or Apache 2.0.
- No analytics, no crash reports sent anywhere.

## Code

- The screen shows only what is true. "Ready" means that every page was opened.
- Nothing slow on the main thread, and nothing that grows with the length of a chapter.
- A test is named with a plain sentence that says what it proves. Tests don't use the internet.
- Words on the screen: a button says what it does, an error says what failed and then what to do. No exclamation marks.

## Commits

The title is only the next version, such as `v0.1.12`. The text says what a person notices, one line for each thing:

```
v0.1.12

- reader: the place was lost when the phone turned during a zoom, now it stays
- library: covers load twice as fast on a slow memory card
```

No other lines after them, and no AI as author or coauthor. `python scripts/check_commits.py` checks that.

## Releases

`scripts/release.sh` builds the newest commit once its tests are green, checks who signed it, and puts it on GitHub as a draft. Publishing it is a step of its own.

The key is in `signing/`, which git ignores, and GitHub never gets it. Android takes an update only from the same key, so keep a second copy of that folder. Without it `./gradlew assembleRelease` makes an app that nobody has signed.
