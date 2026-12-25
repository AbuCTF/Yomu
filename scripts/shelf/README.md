# The comics that come with Yomu

`picks.json` is written by hand, one entry for each comic. `make.py` turns it into the files that the app reads.

```
pip install pillow requests
python scripts/shelf/make.py sources/src/main/resources/yomu/shelf           every comic, asks each site slowly
python scripts/shelf/make.py sources/src/main/resources/yomu/shelf --blind   without the internet
python scripts/shelf/test_make.py                                            the tests, without the internet
```

A normal run looks at every new page once: is it there, is it a picture, how big is it. It makes small covers, leaves out a chapter with a hole, and keeps what it had when a site does not answer. `report.md` says what happened. The first run takes some hours, later ones only look at what is new.

`--blind` writes down the comics whose addresses follow a rule. Nobody has looked at those pages, so the app finds out while it downloads. The list has no sizes then, and the covers come from the comics' own sites. If somebody has asked for the pages elsewhere, `--checked pages-checked.txt` puts the result in: one page on each line, its address, a space and its bytes, or `missing`.

## Which comics

Only what its creator or publisher gives away in public: a Creative Commons license or another written permission, or out of copyright. The entry has the page that says so. No scans of published books, no uploader's word for it, nothing with a lock to get around.

- `line` and `about` are our own words.
- ND in the license: the cover stays whole.
- `mature` for violence, war, sex and abuse, also when it is a true story.
- `moods`: at most two of Funny, Quiet, Dark and Far away.
- `scene`: a picture out of the comic for a large card, at least 1080 wide and without words in it: its `url`, and as `focus` the spot that has to stay in sight.
- `elsewhere` is for well-known titles that nobody may copy. Our own words, no picture, and links to the publisher.
