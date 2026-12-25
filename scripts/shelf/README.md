# The comics that come with Yomu

`picks.json` is written by hand, one entry for each comic. `make.py` turns it into the files that the app reads.

```
pip install pillow requests
python scripts/shelf/make.py shelf                                               every comic, asks each site slowly
python scripts/shelf/make.py shelf --blind                                       without the internet
python scripts/shelf/make.py shelf --app sources/src/main/resources/yomu/shelf   from there into the app
python scripts/shelf/test_make.py                                                the tests, without the internet
```

A normal run looks at every new page once: is it there, is it a picture, how big is it. It makes small covers, leaves out a chapter with a hole, and keeps what it had when a site does not answer. `report.md` says what happened. A site's robots.txt is asked first, and a page that it keeps from scripts isn't fetched. The first run takes some hours, later ones only look at what is new, and a run that was stopped goes on where it was.

A comic without chapters of its own is cut into parts. Once a part is in the list, it keeps its pages, because somebody may have it on a phone: new pages go into the last part or into a new one. Only `--again` forgets the parts and everything else that was found.

`--app` empties the app's folder and fills it again. It has the list, the chapters' addresses, the chapters named under `inside`, and `CREDITS.md`. Pictures go along only for comics under CC0, CC BY or CC BY-SA. The covers of the others come from `covers/` on the branch `shelf`, so publish them there before a new version of the app goes out.

`--blind` writes down the comics whose addresses follow a rule. Nobody has looked at those pages, so the app finds out while it downloads. The list has no sizes then, and the covers come from the comics' own sites. If somebody has asked for the pages elsewhere, `--checked pages-checked.txt` puts the result in: one page on each line, its address, a space and its bytes, or `missing`.

## Which comics

Only what its creator or publisher gives away in public: a Creative Commons license or another written permission, or out of copyright. The entry has the page that says so. No scans of published books, no uploader's word for it, nothing with a lock to get around.

- `line` and `about` are our own words.
- ND in the license: the cover stays whole.
- `mature` for violence, war, sex and abuse, also when it is a true story.
- `moods`: at most two of Funny, Quiet, Dark and Far away.
- `scene`: a large picture for behind the comic's name, without words in it: its `url`, as `box` the part to use, as `focus` which end to keep where the shape doesn't fit, and as `spot` what has to stay in sight. All go from 0 to 1. The result is up to 1080 wide and always higher than wide. Faces belong in the upper half, because the name stands on the lower one. With ND in the license it is a whole picture, such as the cover.
- `light`: the four numbers of the comic's colors, only where the ones that come out of the large picture, or of the cover where there is none, don't fit. Pepper&Carrot's were picked by eye.
- `inside`: chapters that go into the app itself, so that there is something to read before the first download. Only under CC0, CC BY or CC BY-SA, because everybody may build and pass on the app.
- `elsewhere` is for well-known titles that nobody may copy. Our own words, no picture, and links to the publisher.
