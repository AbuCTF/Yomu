"""Tests for make.py, with sites that are drawn up here. No internet.

    python scripts/shelf/test_make.py
"""

import io
import json
import pathlib
import sys
import tempfile
import unittest
from unittest import mock

import requests
from PIL import Image

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import make  # noqa: E402


def drawn(width=600, height=900, color=(30, 60, 90), kind="JPEG"):
    data = io.BytesIO()
    Image.new("RGB", (width, height), color).save(data, kind)
    return data.getvalue()


class Site(make.Web):
    """Answers from a dict: bytes, text, JSON, or a number for an error."""

    def __init__(self, pages):
        super().__init__(pause=0)
        self.pages, self.asked = pages, []

    def get(self, url, headers=None, **more):
        self.asked.append(url)
        answer = self.pages.get(url, 404)
        if isinstance(answer, int):
            raise make.Trouble(f"{url}: HTTP {answer}")
        r = requests.Response()
        r.status_code = 200
        body = answer if isinstance(answer, bytes) else (answer if isinstance(answer, str) else json.dumps(answer)).encode()
        r.headers["content-type"] = "image/jpeg" if isinstance(answer, bytes) else "text/html; charset=utf-8"
        r.headers["content-length"] = str(len(body))
        r.headers["etag"] = f'"{len(body)}"'
        r.raw = io.BytesIO(body)
        return r


PICK = {"id": "tide", "title": "Tide", "place": "tide", "license": "CC-BY-4.0", "credit": "Tide by Ana", "statedAt": "https://tide.example/about"}
BLOG = {"recipe": "posts", "index": "https://tide.example/archive/", "picture": r"/comics/", "post": r"https://tide\.example/(?P<year>\d{4})/(?P<month>\d\d)/(?P<day>\d\d)/(?P<chapter>[a-z-]+?)-\d+/"}


def blog():
    pages = {"https://tide.example/archive/": '<a href="/about">About</a><a href="/2026/01/03/high-water-01/">c</a><a href="/2026/01/02/low-water-02/">b</a><a href="/2026/01/01/low-water-01/">a</a>'}
    for day, name in enumerate(["low-water-01", "low-water-02", "high-water-01"], 1):
        pages[f"https://tide.example/2026/01/0{day}/{name}/"] = f'<img src="/logo.png"><img data-src="/comics/{name}.jpg" src="/blank.gif">'
        pages[f"https://tide.example/comics/{name}.jpg"] = drawn()
    return pages


class MakeTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.out = pathlib.Path(self.folder.name)
        self.addCleanup(self.folder.cleanup)

    def make(self, site, how, again=False, **more):
        self.report = []
        entry = make.make(site, PICK | {"how": how} | more, self.out, again, self.report)
        return entry, json.loads((self.out / "series/tide.json").read_text())

    def test_stories_that_ran_day_by_day_can_be_written_down(self):
        story = {"slug": "low-water", "from": "2026-02-27", "last": 5, "until": "2026-03-04", "odd": {"2": "002-2", "3": "003-004"}}
        how = BLOG | {"guess": "https://tide.example/{year}-{month}-{day}-{slug}.jpg", "blind": [story], "split": 3, "titles": {"low-water": "Low Water"}}
        entry, file = self.make(make.Blind(), how)
        self.assertEqual([(c["id"], c["title"], c["date"], len(c["pages"])) for c in file["chapters"]], [("low-water", "Low Water, part 1", "2026-02-27", 2), ("low-water-part-2", "Low Water, part 2", "2026-03-01", 3)])
        self.assertEqual([p for c in file["chapters"] for p in c["pages"]], ["2026-02-27-low-water-cover.jpg", "2026-02-28-low-water-001.jpg", "2026-03-01-low-water-002-2.jpg", "2026-03-02-low-water-003-004.jpg", "2026-03-03-low-water-005.jpg"])
        with self.assertRaisesRegex(make.Trouble, "starts on 2026-03-05"):
            self.make(make.Blind(), how | {"blind": [story | {"until": "2026-03-05"}]})

    def test_stories_without_a_rule_name_every_day(self):
        how = BLOG | {"endings": ["png"], "guess": "https://tide.example/{year}/{month}/{slug}.jpg", "blind": [{"slug": "low-water", "days": ["2026-02-27 cover", "2026-03-05 001", "2026-03-06 https://tide.example/2026/03/tide.png"]}]}
        _, file = self.make(make.Blind(), how)
        self.assertEqual(file["endings"], ["png"])
        self.assertEqual((file["base"], file["chapters"][0]["pages"]), ("https://tide.example/2026/", ["02/low-water-cover.jpg", "03/low-water-001.jpg", "03/tide.png"]))

    def test_the_app_can_read_a_sites_own_list(self):
        entry = make.make(make.Blind(), PICK | {"how": {"recipe": "pepper_and_carrot", "live": True}, "cover": {"url": "https://tide.example/c.jpg"}}, self.out, False, [])
        self.assertEqual(entry, PICK | {"cover": {"url": "https://tide.example/c.jpg"}})
        self.assertFalse((self.out / "series/tide.json").exists())

    def test_a_few_chapters_with_a_rule_each(self):
        how = {"recipe": "listed", "chapters": [{"id": "ana", "title": "Ana", "guess": "https://tide.example/Ana_{n:02}.jpg", "last": 2}, {"id": "bo", "title": "Bo", "guess": "https://tide.example/Bo_{n}.jpg", "last": 1}, {"id": "cy", "title": "Cy", "pages": ["one.png", "two.png"]}], "base": "https://tide.example/"}
        _, file = self.make(make.Blind(), how)
        self.assertEqual([c["pages"] for c in file["chapters"]], [["Ana_01.jpg", "Ana_02.jpg"], ["Bo_1.jpg"], ["one.png", "two.png"]])

    def test_a_blog_becomes_chapters_with_their_pages_in_order(self):
        entry, file = self.make(Site(blog()), BLOG)
        self.assertEqual([c["title"] for c in file["chapters"]], ["Low water", "High water"])
        self.assertEqual(file["base"], "https://tide.example/comics/")
        self.assertEqual([p.split(" ")[0] for p in file["chapters"][0]["pages"]], ["low-water-01.jpg", "low-water-02.jpg"])
        address, size, shape = file["chapters"][0]["pages"][0].split(" ")
        self.assertEqual((int(size), shape), (len(drawn()), "600x900"))
        self.assertEqual((entry["chapters"], entry["changed"]), (2, "2026-01-03"))
        self.assertEqual(entry["bytes"], 3 * len(drawn()))
        self.assertNotIn("how", entry)

    def test_the_next_run_asks_only_for_what_is_new(self):
        site = Site(blog())
        self.make(site, BLOG)
        site.asked.clear()
        site.pages["https://tide.example/archive/"] = '<a href="/2026/01/04/high-water-02/">d</a>' + site.pages["https://tide.example/archive/"]
        site.pages["https://tide.example/2026/01/04/high-water-02/"] = '<img src="/comics/high-water-02.jpg">'
        site.pages["https://tide.example/comics/high-water-02.jpg"] = drawn()
        entry, file = self.make(site, BLOG, cover={"url": "https://tide.example/comics/low-water-01.jpg"})
        self.assertEqual(len(file["chapters"][1]["pages"]), 2)
        self.assertEqual(len(site.asked), 4, "the archive, the new post, its picture and the cover")

    def test_a_chapter_with_a_hole_is_left_out_and_named(self):
        pages = blog()
        pages["https://tide.example/comics/low-water-02.jpg"] = 404
        _, file = self.make(Site(pages), BLOG)
        self.assertEqual([c["title"] for c in file["chapters"]], ["High water"])
        self.assertIn("1 of 2 pages are missing", "\n".join(self.report))

    def test_a_web_page_or_a_broken_file_is_no_picture(self):
        site = Site({"https://a.example/1.jpg": "<html>Sorry</html>", "https://a.example/2.jpg": b"not a picture"})
        for n in (1, 2):
            with self.assertRaises(make.Trouble):
                site.look(f"https://a.example/{n}.jpg")

    def test_a_site_that_lost_most_of_its_chapters_is_not_believed(self):
        self.make(Site(blog()), BLOG)
        pages = blog()
        pages["https://tide.example/archive/"] = '<a href="/2026/01/03/high-water-01/">c</a>'
        with self.assertRaises(make.Trouble):
            self.make(Site(pages), BLOG)

    def test_a_cover_is_cut_to_shape_unless_the_license_allows_no_changes(self):
        site = Site(blog())
        site.pages["https://tide.example/wide.jpg"] = drawn(1500, 750, kind="PNG")
        entry, _ = self.make(site, BLOG, cover={"url": "https://tide.example/wide.jpg"})
        self.assertEqual((entry["cover"]["width"], entry["cover"]["height"]), (480, 720))
        self.assertEqual((entry["cover"]["hue"], entry["cover"]["strength"]), (250.1, 0.064))
        self.assertTrue((self.out / entry["cover"]["file"]).exists())
        entry, _ = self.make(site, BLOG, cover={"url": "https://tide.example/wide.jpg"}, license="CC-BY-NC-ND-3.0")
        self.assertEqual((entry["cover"]["width"], entry["cover"]["height"]), (480, 240))

    def test_the_covers_go_to_the_first_and_the_last_part_only(self):
        how = {"recipe": "numbered", "last": 4, "guess": "https://v.example/{n}.png", "split": 2, "front": ["https://v.example/front.png"], "back": ["https://v.example/back.png"]}
        first, second = make.numbered(None, how, {})
        self.assertEqual(["https://v.example/front.png", "https://v.example/1.png", "https://v.example/2.png"], first["pages"])
        self.assertEqual(["https://v.example/3.png", "https://v.example/4.png", "https://v.example/back.png"], second["pages"])

    def test_a_scene_stays_wide_and_only_a_run_with_access_makes_one(self):
        site = Site({f"https://tide.example/{n}.jpg": drawn() for n in (1, 2)} | {"https://tide.example/wide.jpg": drawn(3200, 1600)})
        how = {"recipe": "numbered", "last": 2, "guess": "https://tide.example/{n}.jpg"}
        scene = {"url": "https://tide.example/wide.jpg", "focus": [0.7, 0.4]}
        entry, _ = self.make(site, how, scene=scene, moods=["Quiet"])
        self.assertEqual([entry["scene"][k] for k in ("width", "height", "x", "y")], [1600, 800, 0.7, 0.4])
        self.assertEqual(entry["moods"], ["Quiet"])
        entry, _ = self.make(make.Blind(), how, scene=scene)
        self.assertNotIn("scene", entry)

    def test_the_color_is_the_one_that_the_app_would_find(self):
        # The numbers come from the app's own colorOf.
        cases = [
            (lambda i: (i * 7 % 256, i * 13 % 200, i * 29 % 256), (266.1, 0.11)),
            (lambda i: (250, 240, 230) if i % 3 else (200, 40, 20), (30.9, 0.11)),
            (lambda i: (200, 40, 30) if i < 40 else (0, 0, 0), (0, 0)),
            (lambda i: (i % 256,) * 3, (0, 0)),
        ]
        for pixel, expected in cases:
            picture = Image.new("RGB", (32, 32))
            picture.putdata([pixel(i) for i in range(1024)])
            self.assertEqual(make.color(picture), expected)

    def test_numbered_pages_are_split_where_the_chapters_start(self):
        pages = {f"https://v.example/{n:03}.png": drawn(kind="PNG") for n in range(1, 8)}
        pages["https://v.example/"] = '<a href="index.php?c=001">1</a><a href="index.php?c=007">7</a>'
        how = {"recipe": "numbered", "index": "https://v.example/", "number": r"\?c=(\d+)", "guess": "https://v.example/{n:03}.png", "chapters": [[1, "One"], [5, "Two"]]}
        _, file = self.make(Site(pages), how)
        self.assertEqual([len(c["pages"]) for c in file["chapters"]], [4, 3])
        _, file = self.make(Site(pages), how | {"split": 3}, again=True)
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("One, part 1", 3), ("One, part 2", 1), ("Two", 3)])

    def test_what_somebody_else_has_seen_gives_sizes_and_endings(self):
        how = {"recipe": "numbered", "last": 2, "guess": "https://v.example/{n}.jpg", "endings": ["png"]}
        entry, file = self.make(make.Blind(), how)
        self.assertEqual((file["chapters"][0]["pages"], file["endings"], "bytes" in entry), (["1.jpg", "2.jpg"], ["png"], False))
        entry, file = self.make(make.Blind("https://v.example/1.jpg 700\nhttps://v.example/2.jpg missing\nhttps://v.example/2.png 800\n"), how)
        self.assertEqual((file["chapters"][0]["pages"], file.get("endings"), entry["bytes"]), (["1.jpg 700", "2.png 800"], None, 1500))

    def test_a_book_in_one_file_gets_its_size_the_same_way(self):
        how = {"recipe": "listed", "chapters": [{"id": "book", "title": "The whole book", "file": "https://v.example/book.zip - 20"}]}
        entry, file = self.make(make.Blind("https://v.example/book.zip 9000"), how)
        self.assertEqual((file["chapters"][0]["file"], entry["bytes"]), ("book.zip 9000 20", 9000))
        self.assertEqual(self.make(make.Blind(), how)[1]["chapters"][0]["file"], "book.zip - 20")

    def test_a_chapter_with_a_page_that_is_missing_is_left_out(self):
        how = {"recipe": "numbered", "last": 4, "split": 2, "guess": "https://v.example/{n}.jpg", "endings": ["png"]}
        _, file = self.make(make.Blind("https://v.example/1.jpg 700\nhttps://v.example/2.jpg 710\nhttps://v.example/3.jpg missing\n"), how)
        self.assertEqual((file["chapters"][0]["pages"], len(file["chapters"])), (["1.jpg 700", "2.jpg 710"], 1))

    def test_a_page_that_is_not_where_it_should_be_is_looked_up(self):
        pages = {"https://v.example/1.png": drawn(kind="PNG"), "https://v.example/?p=2": '<img src="/new/2.jpg">', "https://v.example/new/2.jpg": drawn()}
        how = {"recipe": "numbered", "last": 2, "guess": "https://v.example/{n}.png", "page": "https://v.example/?p={n}", "picture": r"/\d+\.jpg"}
        _, file = self.make(Site(pages), how)
        self.assertEqual([p.split(" ")[0] for p in file["chapters"][0]["pages"]], ["1.png", "new/2.jpg"])

    def test_an_index_of_many_pages_is_read_to_its_end(self):
        pages = {"https://b.example/?list=1": '<a href="/one-2/">2</a><a href="/one-1/">1</a>', "https://b.example/?list=2": '<a href="/zero-1/">0</a>', "https://b.example/?list=3": "<p>Nothing"}
        pages |= {f"https://b.example/img/{s}.jpg": drawn() for s in ("one-1", "one-2", "zero-1")}
        how = {"recipe": "posts", "index": "https://b.example/?list={n}", "post": r"https://b\.example/(?P<slug>(?P<chapter>[a-z]+)-\d)/", "guess": "https://b.example/img/{slug}.jpg", "picture": "/img/"}
        _, file = self.make(Site(pages), how)
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("Zero", 1), ("One", 2)])

    def test_strips_with_a_number_are_put_together(self):
        pages = {"https://s.example/": "".join(f'<a href="/2020/01/0{n}/000{n}-x/">x</a>' for n in range(1, 6))}
        pages |= {f"https://s.example/c/{n}.jpg": drawn() for n in range(1, 6)}
        how = {"recipe": "posts", "newest_first": False, "every": 2, "index": "https://s.example/", "post": r"https://s\.example/(?P<year>\d+)/(?P<month>\d+)/(?P<day>\d+)/000(?P<number>\d)-x/", "guess": "https://s.example/c/{number}.jpg", "picture": "/c/"}
        _, file = self.make(Site(pages), how)
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("1 to 2", 2), ("3 to 4", 2), ("5 to 6", 1)])

    def test_a_strip_of_several_pictures_stays_together(self):
        names = ["001a", "001b", "002a", "002b", "003a", "012a"]
        pages = {"https://m.example/p/": '<a href="../">up</a>' + "".join(f'<a href="en_{n}_mini.jpg">x</a><a href="fr_{n}_mini.jpg">x</a>' for n in names)}
        pages |= {f"https://m.example/p/en_{n}_mini.jpg": drawn() for n in names}
        _, file = self.make(Site(pages), {"recipe": "folder", "index": "https://m.example/p/", "file": r"en_(?P<strip>\d+)[a-z]_mini\.jpg", "together": 2})
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("1 to 2", 4), ("3 to 3", 1), ("11 to 12", 1)])

    def test_the_archives_license_has_to_be_the_one_that_was_checked(self):
        item = {"metadata": {"licenseurl": "https://creativecommons.org/licenses/by-nc-nd/4.0/", "date": "2024-11-02"}, "files": [{"name": "Tide 1.cbz", "source": "original", "size": "1000", "filecount": "20"}]}
        how = {"recipe": "archive_org", "items": ["tide-1"], "license": "by-nc-nd/4.0"}
        site = Site({"https://archive.org/metadata/tide-1": item, "https://a.example/c.jpg": drawn()})
        _, file = self.make(site, how, cover={"url": "https://a.example/c.jpg"})
        self.assertEqual(file["chapters"][0]["file"], "Tide%201.cbz 1000 20")
        with self.assertRaises(make.Trouble):
            self.make(site, how | {"license": "by/4.0"})

    def test_a_large_file_comes_page_by_page_instead(self):
        item = {"metadata": {"licenseurl": "x/by/4.0/"}, "files": [{"name": "Tide.cbz", "source": "original", "size": "167032158"}]}
        body = lambda n: {"width": 900 * n, "items": [{"items": [{"body": {"id": f"https://iiif.archive.org/{n}/full/max/0/default.jpg"}}]}]}
        site = Site({"https://archive.org/metadata/t": item, "https://iiif.archive.org/iiif/t/manifest.json": {"items": [body(1), body(2)]}} | {f"https://iiif.archive.org/{n}/full/{width},/0/default.jpg": drawn() for n, width in ((1, 900), (2, 1280))})
        _, file = self.make(site, {"recipe": "archive_org", "items": ["t"], "license": "by/4.0"})
        self.assertEqual(len(file["chapters"][0]["pages"]), 2)

    def test_xkcd_goes_on_past_a_strip_that_is_no_picture(self):
        pages = {"https://xkcd.com/info.0.json": {"num": 3}} | {f"https://xkcd.com/{n}/info.0.json": {"img": f"https://imgs.xkcd.com/comics/{n}.png"} for n in (1, 2, 3)}
        pages |= {f"https://imgs.xkcd.com/comics/{n}.png": drawn(kind="PNG") for n in (1, 3)}
        pages["https://xkcd.com/2/info.0.json"] = {"img": "https://imgs.xkcd.com/comics/"}
        _, file = self.make(Site(pages), {"recipe": "xkcd"})
        self.assertEqual(len(file["chapters"][0]["pages"]), 2)

    def test_without_the_internet_only_addresses_that_follow_a_rule_are_written_down(self):
        how = {"recipe": "numbered", "last": 3, "guess": "https://v.example/{n}.png", "page": "https://v.example/?p={n}", "picture": "x"}
        entry, file = self.make(make.Blind(), how)
        self.assertEqual(file["chapters"][0]["pages"], ["1.png", "2.png", "3.png"])
        self.assertEqual(entry["cover"], {"url": "https://v.example/1.png"})
        self.assertNotIn("bytes", entry)
        with self.assertRaises(make.Trouble):
            self.make(make.Blind(), BLOG)

    def test_a_series_that_fails_keeps_what_was_there_and_the_others_go_on(self):
        picks = self.out / "picks.json"
        other = PICK | {"id": "other", "title": "Other", "how": BLOG}
        picks.write_text(json.dumps({"places": [], "series": [PICK | {"how": BLOG}, other]}))
        out = self.out / "out"
        with mock.patch.object(make, "Web", lambda pause: Site(blog())), mock.patch("sys.argv", ["make.py", str(out), "--picks", str(picks)]), mock.patch("builtins.print"):
            self.assertEqual(make.main(), 0)
            first = json.loads((out / "list.json").read_text())
            make.main()
            self.assertEqual(json.loads((out / "list.json").read_text()), first, "nothing new, so not even another date")
        with mock.patch.object(make, "Web", lambda pause: Site({})), mock.patch("sys.argv", ["make.py", str(out), "--picks", str(picks)]), mock.patch("builtins.print"):
            make.main()
        after = json.loads((out / "list.json").read_text())
        self.assertEqual([s["id"] for s in after["series"]], ["tide", "other"])
        self.assertIn("not renewed", (out / "report.md").read_text())


if __name__ == "__main__":
    unittest.main()
