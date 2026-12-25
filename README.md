# The comics that come with Yomu

This branch holds data, not the app. The app is on [main](https://github.com/AbuCTF/Yomu). A job reads the sites of comics whose creators permit copies, slowly and only where their `robots.txt` allows it, and writes down which pages there are.

| | |
| --- | --- |
| `list.json`, `series/`, `covers/` | What the app reads. It looks here about once a day |
| `draft/` | What the job found last. It moves up only after somebody has checked it, and pictures that an older app may still ask for stay |
| `scripts/shelf/` | The job. It starts when something changes in there |

Every picture belongs to its creator. `CREDITS.md` has the license, the credit and the page that says so for each comic.
