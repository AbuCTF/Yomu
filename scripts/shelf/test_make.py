"""Tests for make.py, with sites that are drawn up here. No internet.

    python scripts/shelf/test_make.py
"""

import hashlib
import io
import json
import pathlib
import re
import sys
import tempfile
import unittest
import zipfile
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
            raise (make.Gone if answer < 500 else make.Trouble)(f"{url}: HTTP {answer}")
        r = requests.Response()
        r.status_code = 200
        body = answer if isinstance(answer, bytes) else (answer if isinstance(answer, str) else json.dumps(answer)).encode()
        r.headers["content-type"] = "image/jpeg" if isinstance(answer, bytes) else "text/html; charset=utf-8"
        r.headers["content-length"] = str(len(body))
        r.headers["etag"] = f'"{len(body)}"'
        r.raw = io.BytesIO(body)
        return r


PICK = {"id": "tide", "title": "Tide", "place": "tide", "license": "CC-BY-4.0", "licenseUrl": "https://cc.example/by", "credit": "Tide by Ana", "statedAt": "https://tide.example/about"}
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

    def test_new_pages_of_a_comic_that_grows_change_only_its_last_part(self):
        def parts(pages, **more):
            return [p for _, _, p in make.in_parts({"split": 4} | more, {"a": list(range(pages))}, str)]
        self.assertEqual(parts(9, grows=True), [[0, 1, 2, 3], [4, 5, 6, 7], [8]])
        self.assertEqual(parts(7, grows=True), [[0, 1, 2, 3], [4, 5, 6]])
        self.assertEqual(parts(9), [[0, 1, 2, 3], [4, 5, 6, 7, 8]])

    def test_a_cut_that_was_published_stays_where_it_is(self):
        def parts(pages, *published, **more):
            """Pages and parts are words here, one letter for each page."""
            old = {"a" if n == 1 else f"a-part-{n}": list(part) for n, part in enumerate(published, 1) if part}
            made = [(id, "".join(p)) for id, _, p in make.in_parts({"split": 4, "published": old} | more, {"a": list(pages)}, str)]
            return " ".join(p if id == ("a" if n == 1 else f"a-part-{n}") else f"{id}:{p}" for n, (id, p) in enumerate(made, 1))
        self.assertEqual(parts("abcdefghi", "abc", "defgh"), "abc defghi", "one new page")
        self.assertEqual(parts("abcdefghi", "abc", "defgh", grows=True), "abc defghi")
        self.assertEqual(parts("abcdefghijk", "abc", "defgh"), "abc defgh ijk", "too long for one part now, and what was in it stays")
        self.assertEqual(parts("abcdef", "abcdef"), "abcdef")
        self.assertEqual(parts("abcdefg", "abc", "defgh"), "abc defg", "a page went away")
        self.assertEqual(parts("abdefgh", "abc", "defgh"), "ab defgh", "from the middle")
        self.assertEqual(parts("abcefgh", "abc", "defgh"), "abc efgh", "the first one of a part")
        self.assertEqual(parts("abcXdefgh", "abc", "defgh"), "abcX defgh", "a page in between")
        self.assertEqual(parts("Xabcdefgh", "abc", "defgh"), "Xabc defgh", "a cover")
        self.assertEqual(parts("abcghi", "abc", "def", "ghi"), "abc a-part-3:ghi", "a part went away, and the next one keeps its name")
        self.assertEqual(parts("abcdefghi", "abc", "", "ghi"), "abc def ghi", "nobody remembers a part that was left out")
        self.assertEqual(parts("abcXefgh", "abc", "defgh"), "abc Xefgh", "the first one has another name")
        self.assertEqual(parts("vwxyz", "abc", "defgh"), "vwxyz", "nothing is as it was")

    def test_a_page_has_the_same_name_in_every_address(self):
        for address in ("https://tide.example/comic/high-water-01/", "https://tide.example/2026/01/2026-01-03-high-water-01.png", "https://tide.example/comics/high-water-01.jpg"):
            self.assertEqual(make.name_of(address), "high-water-01")

    def test_a_part_that_was_left_out_comes_back_with_the_same_pages(self):
        index, comics = "https://tide.example/archive/", "https://tide.example/comics/low-water-{:02}.jpg"
        how = BLOG | {"split": 2, "guess": "https://tide.example/comics/{chapter}-{day}.jpg"}
        pages = {index: "".join(f'<a href="/2026/01/{n:02}/low-water-{n:02}/">{n}</a>' for n in range(24, 0, -1))} | {comics.format(n): drawn() for n in range(1, 25)}
        site = Site(pages)

        def made():
            _, file = self.make(site, how)
            return {c["id"]: [re.search(r"(\d+)\.jpg", p)[1] for p in c["pages"]] for c in file["chapters"]}

        first = made()
        self.assertEqual((len(first), first["low-water-part-2"]), (12, ["03", "04"]))
        # The cut moves once by hand, so that counting from the start gives another one.
        path = self.out / "series/tide.json"
        file = json.loads(path.read_text())
        file["chapters"][1]["pages"].append(file["chapters"][2]["pages"].pop(0))
        path.write_text(json.dumps(file).replace(" 600x900", ""))
        (self.out / "seen/tide.looks.json").unlink()
        moved = made()
        self.assertEqual((moved["low-water-part-2"], moved["low-water-part-3"]), (["03", "04", "05"], ["06"]))
        path.write_text(path.read_text().replace(" 600x900", ""))
        (self.out / "seen/tide.looks.json").write_text((self.out / "seen/tide.looks.json").read_text().replace(" 600x900", ""))
        site.pages[comics.format(4)] = 404
        self.assertEqual(made(), {id: some for id, some in moved.items() if id != "low-water-part-2"})
        site.pages[comics.format(4)] = drawn()
        self.assertEqual(made(), moved)

    def test_new_pages_that_do_not_come_yet_leave_the_chapter_as_it_was(self):
        how = {"recipe": "numbered", "last": 2, "guess": "https://v.example/{n}.png", "page": "https://v.example/?p={n}", "picture": r"/\d+\.jpg"}
        site = Site({f"https://v.example/{n}.png": drawn(kind="PNG") for n in (1, 2)})
        _, first = self.make(site, how)
        for trouble in (503, 404):
            site.pages["https://v.example/3.png"] = trouble
            _, file = self.make(site, how | {"last": 3})
            self.assertEqual(file, first)
            self.assertIn("kept as it was, 1 of 3 pages are missing", "".join(self.report))
        self.assertIn("https://v.example/?p=3", site.asked, "the page may know better")
        site.pages["https://v.example/3.png"] = drawn(kind="PNG")
        self.assertEqual(len(self.make(site, how | {"last": 3})[1]["chapters"][0]["pages"]), 3)

    def test_a_page_in_the_list_is_not_looked_for_with_another_ending(self):
        how = {"recipe": "numbered", "last": 2, "guess": "https://v.example/{n}.jpg", "page": "https://v.example/?p={n}", "picture": r"/\d+\.png"}
        site = Site({"https://v.example/1.jpg": drawn(), "https://v.example/2.png": drawn(kind="PNG"), "https://v.example/?p=2": '<img src="/2.png">'})
        _, first = self.make(site, how)
        for file in (self.out / "seen").iterdir():
            file.unlink()
        site.asked.clear()
        site.pages["https://v.example/?p=2"] = 503
        self.assertEqual(self.make(site, how, cover={"url": "https://v.example/1.jpg"})[1], first)
        self.assertEqual(site.asked, ["https://v.example/1.jpg"], "only the cover")

    def test_a_wrong_address_that_was_put_right_is_found(self):
        site = Site(blog())
        post = "https://tide.example/2026/01/03/high-water-01/"
        site.pages[post] = '<img src="/comics/hihg-water-01.jpg">'
        self.assertEqual(len(self.make(site, BLOG)[1]["chapters"]), 1)
        site.pages[post] = '<img src="/comics/high-water-01.jpg">'
        self.assertEqual(len(self.make(site, BLOG)[1]["chapters"]), 2)

    def test_a_look_without_the_internet_is_no_reason_to_believe_an_address(self):
        how = {"recipe": "numbered", "last": 2, "guess": "https://v.example/{n}.png", "page": "https://v.example/?p={n}", "picture": r"/\d+\.jpg"}
        self.make(make.Blind(), how)
        site = Site({"https://v.example/1.png": drawn(kind="PNG"), "https://v.example/?p=2": '<img src="/new/2.jpg">', "https://v.example/new/2.jpg": drawn()})
        _, file = self.make(site, how)
        self.assertEqual([p.split(" ")[0] for p in file["chapters"][0]["pages"]], ["1.png", "new/2.jpg"])

    def test_what_was_looked_at_is_kept_when_the_result_is_not(self):
        self.make(Site(blog()), BLOG)
        path = self.out / "series/tide.json"
        path.write_text(path.read_text().replace(" 600x900", ""))
        (self.out / "seen/tide.looks.json").unlink()
        site = Site(blog() | {"https://tide.example/comics/low-water-02.jpg": 404})
        for asked in (True, False):
            site.asked.clear()
            with self.assertRaisesRegex(make.Trouble, "only 1 chapters"):
                self.make(site, BLOG)
            self.assertEqual("https://tide.example/comics/high-water-01.jpg" in site.asked, asked)

    def test_rules_for_scripts_are_read_as_they_were_meant(self):
        def allowed(rules, path, mark=""):
            return make.Rules((mark + rules).encode().decode("utf-8-sig")).allow("https://a.example" + path)
        self.assertFalse(allowed("User-agent: *\nDisallow: /", "/comics/1", mark="\ufeff"))
        self.assertFalse(allowed("User-agent: *\n\nDisallow: /*.jpg$", "/comics/1.jpg"))
        self.assertTrue(allowed("User-agent: *\nDisallow: /*.jpg$", "/comics/1.jpg?small"))
        self.assertTrue(allowed("User-agent: *\nDisallow: /\nAllow: /comics/", "/comics/1"))
        self.assertFalse(allowed("User-agent: *\nDisallow: /\nAllow: /comics/", "/"))
        self.assertTrue(allowed("User-agent: *\nDisallow:", "/"))
        self.assertTrue(allowed("User-agent: other\nDisallow: /", "/"))
        self.assertFalse(allowed("User-agent: other\nUser-Agent: YOMU # hello\nDisallow: /a%20b\n\nUser-agent: *\nDisallow:", "/a b/1"))
        self.assertFalse(allowed("User-agent: *\nDisallow: /search?q=", "/search?q=1"))
        self.assertEqual(make.Rules("User-agent: *\nCrawl-delay: 2.5").pause, 2.5)
        self.assertEqual(make.Rules("User-agent: *\nCrawl-delay: soon").pause, 0)

    def test_a_server_that_is_down_behind_another_one_has_not_said_anything(self):
        rules, comic = "https://a.example/robots.txt", "https://a.example/comic/1"
        for status in (501, 520, 522, 530):
            site, asked, _ = self.web({rules: status, comic: "hello"})
            with self.assertRaisesRegex(make.Trouble, f"robots.txt: HTTP {status}"):
                site.text(comic)
            self.assertNotIn(comic, asked)

    def test_a_chapter_that_starts_with_another_page_is_reported(self):
        site, how = Site(blog()), BLOG | {"recipe": "posts"}
        self.make(site, how)
        self.assertNotIn("another page", "".join(self.report))
        self.make(site, how | {"every": 2})
        self.make(Site(blog()), how | {"every": 2, "newest_first": False})
        self.assertIn("1-to-2 starts with another page now", "".join(self.report))

    def web(self, answers, pause=0):
        """The real thing, but for the line: `answers` has for each address the text or the number of an error, or a list of them for one try after the other."""
        asked, waits = [], []
        stop = mock.Mock(wait=lambda seconds: waits.append(seconds) or False)
        site = make.Web(pause=pause)

        def get(url, **more):
            asked.append(url)
            answer = answers.get(url, 404)
            if isinstance(answer, list):
                answer = answer.pop(0)
            r = requests.Response()
            r.status_code = answer if isinstance(answer, int) else 200
            r.raw = answer if hasattr(answer, "read") else io.BytesIO(answer.encode() if isinstance(answer, str) else answer if isinstance(answer, bytes) else b"")
            r.headers["content-type"] = "image/jpeg" if isinstance(answer, bytes) or hasattr(answer, "read") else "text/plain; charset=utf-8"
            return r

        site.http.get = get
        patch = mock.patch.object(make, "STOP", stop)
        patch.start()
        self.addCleanup(patch.stop)
        return site, asked, waits

    def test_a_site_that_wants_no_scripts_is_not_asked(self):
        rules, comic = "https://a.example/robots.txt", "https://a.example/comic/1"
        site, asked, _ = self.web({rules: "User-agent: *\nDisallow: /private/", comic: "hello"})
        self.assertEqual(site.text(comic), "hello")
        with self.assertRaisesRegex(make.Gone, "robots.txt says no"):
            site.get("https://a.example/private/1")
        self.assertEqual(asked, [rules, comic])
        self.assertEqual(self.web({comic: "hello"})[0].text(comic), "hello", "a site without rules")

    def test_a_site_that_can_not_say_its_rules_is_tried_a_few_times_and_then_left_alone(self):
        rules, comic = "https://a.example/robots.txt", "https://a.example/comic/1"
        site, asked, _ = self.web({rules: [503, 503, ""], comic: "hello"})
        self.assertEqual(site.text(comic), "hello")
        site, asked, waits = self.web({rules: 503, comic: "hello"}, pause=1)
        for _ in range(3):
            with self.assertRaisesRegex(make.Trouble, "robots.txt: HTTP 503"):
                site.get(comic)
        self.assertEqual(asked, [rules] * 4)
        self.assertEqual(waits[1::2], [5, 10, 20, 40])

    def test_a_site_that_wants_a_longer_pause_gets_it_whoever_asks(self):
        site, _, waits = self.web({"https://slow.example/robots.txt": "User-agent: *\nCrawl-delay: 10", "https://slow.example/1": "1", "https://quick.example/1": "1"}, pause=1)
        other = make.Web(pause=1, hosts=site.hosts)
        other.http = site.http
        for web in (site, other):
            web.get("https://slow.example/1")
        site.get("https://quick.example/1")
        self.assertEqual([round(w) for w in waits], [0, 10, 10, 0, 1])

    def test_a_line_that_breaks_while_a_picture_comes_is_tried_again(self):
        class Broken(io.BytesIO):
            def read(self, *_):
                raise make.requests.exceptions.ConnectionError()

        page = "https://a.example/1.jpg"
        self.assertEqual(self.web({page: [Broken(), drawn()]})[0].look(page), "- 600x900")
        with self.assertRaisesRegex(make.Trouble, "ConnectionError"):
            self.web({page: [Broken(), Broken(), Broken()]})[0].look(page)

    def test_a_page_that_was_there_stays_while_the_site_has_trouble(self):
        site = Site(blog())
        _, file = self.make(site, BLOG)
        for path in (self.out / "series/tide.json", self.out / "seen/tide.looks.json"):
            path.write_text(path.read_text().replace(" 600x900", ""))
        site.pages["https://tide.example/comics/low-water-02.jpg"] = 503
        _, after = self.make(site, BLOG)
        self.assertEqual([c["id"] for c in after["chapters"]], ["low-water", "high-water"])
        self.assertRegex(after["chapters"][0]["pages"][0], r" \d+ 600x900$")
        self.assertRegex(after["chapters"][0]["pages"][1], r"\.jpg \d+$", "as it was")
        self.assertIn("kept as it was", self.report[0])
        site.pages["https://tide.example/comics/low-water-02.jpg"] = 404
        with self.assertRaisesRegex(make.Trouble, "only 1 chapters"):
            self.make(site, BLOG)

    def test_a_run_that_is_stopped_goes_on_from_there(self):
        class Stops(Site):
            def look(self, url):
                if url.endswith("high-water-01.jpg"):
                    raise make.Stopped()
                return super().look(url)

        with self.assertRaises(make.Stopped):
            self.make(Stops(blog()), BLOG)
        site = Site(blog())
        _, file = self.make(site, BLOG)
        self.assertEqual(len(file["chapters"]), 2)
        self.assertNotIn("https://tide.example/comics/low-water-02.jpg", site.asked)

    def test_a_page_without_its_shape_is_looked_at_while_there_is_time(self):
        web = make.Web(minutes=5)
        self.assertEqual([web.knows(line) for line in ("", "1200", "1200 600x900")], [False, False, True])
        web = make.Web(minutes=-1)
        self.assertEqual([web.knows(line) for line in ("", "1200", "1200 600x900")], [False, True, True])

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
        self.assertEqual(entry["light"], {"rule": 1, "page": 249, "pageStrength": 0.094, "lamp": 249, "lampStrength": 0.04})
        self.assertTrue((self.out / entry["cover"]["file"]).exists())
        entry, _ = self.make(site, BLOG, cover={"url": "https://tide.example/wide.jpg"}, license="CC-BY-NC-ND-3.0")
        self.assertEqual((entry["cover"]["width"], entry["cover"]["height"]), (480, 240))

    def test_a_cover_can_come_out_of_a_book_and_the_old_one_stays_when_it_is_gone(self):
        book = io.BytesIO()
        with zipfile.ZipFile(book, "w") as z:
            z.writestr("Tide/a front.jpg", drawn(400, 600, (200, 40, 30)))
        pages, pick = blog() | {"https://a.example/tide.cbz": book.getvalue()}, PICK | {"how": BLOG, "cover": {"url": "https://a.example/tide.cbz#Tide/a front.jpg"}}
        entry = make.make(Site(pages), pick, self.out, False, [])
        self.assertEqual((entry["cover"]["width"], entry["cover"]["height"]), (400, 600))
        report = []
        again = make.make(Site(blog()), pick, self.out, False, report, entry)
        self.assertEqual(again["cover"], entry["cover"])
        self.assertIn("no new cover", report[0])

    def test_the_covers_go_to_the_first_and_the_last_part_only(self):
        how = {"recipe": "numbered", "last": 4, "guess": "https://v.example/{n}.png", "split": 2, "front": ["https://v.example/front.png"], "back": ["https://v.example/back.png"]}
        first, second = make.numbered(None, how, {})
        self.assertEqual(["https://v.example/front.png", "https://v.example/1.png", "https://v.example/2.png"], first["pages"])
        self.assertEqual(["https://v.example/3.png", "https://v.example/4.png", "https://v.example/back.png"], second["pages"])

    def test_a_scene_is_as_wide_as_a_phone_and_higher_than_wide(self):
        site = Site({f"https://tide.example/{n}.jpg": drawn() for n in (1, 2)} | {"https://tide.example/wide.jpg": drawn(3200, 2400), "https://tide.example/tall.jpg": drawn(800, 2000)})
        how = {"recipe": "numbered", "last": 2, "guess": "https://tide.example/{n}.jpg"}

        def scene(**source):
            made = self.make(site, how, scene={"url": "https://tide.example/wide.jpg"} | source)[0]["scene"]
            return [made[k] for k in ("width", "height", "x", "y")]

        self.assertEqual(scene(), [1080, 1102, 0.5, 0.5], "as much of it as possible")
        self.assertEqual(scene(box=[0.1, 0, 0.6, 1], spot=[0.6, 0.3]), [1080, 1620, 0.6, 0.3])
        self.assertEqual(scene(url="https://tide.example/tall.jpg"), [800, 1200, 0.5, 0.5], "never made larger")
        whole = self.make(site, how, scene={"url": "https://tide.example/wide.jpg"}, license="CC BY-ND 4.0")[0]["scene"]
        self.assertEqual((whole["width"], whole["height"]), (1080, 810))
        self.assertNotIn("scene", self.make(make.Blind(), how, scene={"url": "https://tide.example/wide.jpg"})[0])

    def test_the_light_of_a_comic_is_the_one_that_the_app_would_work_out(self):
        # The numbers come from the app's own ComicLight.of. When one of the two changes, RULE goes up in both.
        self.assertEqual(make.RULE, 1)
        cases = [
            (lambda i: (20, 110, 170) if i % 5 else (250, 190, 60), [245, 0.125, 82, 0.155]),
            (lambda i: (40, 120, 60) if i % 6 else (240, 70, 60), [148, 0.125, 60, 0.155]),
            (lambda i: (230, 200, 40) if i % 4 else (120, 40, 160), [312, 0.125, 97, 0.155]),
            (lambda i: (i * 7 % 256, i * 13 % 200, i * 29 % 256), [276, 0.125, 336, 0.155]),
            (lambda i: (250, 240, 230) if i % 3 else (200, 40, 20), [31, 0.125, 31, 0.04]),
            (lambda i: (200, 40, 30) if i < 40 else (0, 0, 0), [0, 0, 0, 0]),
            (lambda i: (i % 256,) * 3, [0, 0, 0, 0]),
            (lambda i: (200, 40, 30) if i < 200 else (90, 90, 90), [0, 0, 61, 0.155]),
            (lambda i: (200, 40, 30) if i < 400 else (90, 90, 90), [29, 0.125, 29, 0.04]),
            (lambda i: (230, 200, 40) if i < 500 else (90, 90, 90), [0, 0, 97, 0.155]),
            (lambda i: (230, 200, 40) if i < 700 else (90, 90, 90), [97, 0.125, 97, 0.04]),
        ]
        for pixel, expected in cases:
            picture = Image.new("RGB", (32, 32))
            picture.putdata([pixel(i) for i in range(1024)])
            self.assertEqual(make.light(picture), expected)

    def test_the_light_comes_from_the_large_picture_if_there_is_one(self):
        site = Site(blog() | {"https://tide.example/blue.jpg": drawn(1200, 1800), "https://tide.example/red.jpg": drawn(1200, 1800, (150, 40, 30))})
        blue, red = {"url": "https://tide.example/blue.jpg"}, {"url": "https://tide.example/red.jpg"}
        lights = [self.make(site, BLOG, **more)[0]["light"]["page"] for more in ({"cover": blue}, {"cover": blue, "scene": red}, {"cover": red})]
        self.assertEqual(lights, [250, 29, 29])

    def test_a_light_that_was_picked_by_eye_wins(self):
        site = Site(blog() | {"https://tide.example/wide.jpg": drawn(1200, 600)})
        entry, _ = self.make(site, BLOG, cover={"url": "https://tide.example/wide.jpg"}, light=[243, 0.121, 81, 0.151])
        self.assertEqual(entry["light"], {"rule": 1, "page": 243, "pageStrength": 0.121, "lamp": 81, "lampStrength": 0.151})

    def test_a_chapter_for_the_app_is_as_wide_as_a_phone_and_has_checksums(self):
        site = Site(blog() | {"https://tide.example/index.json": [1, 2], "https://tide.example/comics/low-water-02.jpg": drawn(2160, 3000)})
        pick = PICK | {"at": "en", "how": BLOG, "inside": {"chapters": ["low-water"], "index": "https://tide.example/index.json"}}
        make.make(site, pick, self.out, False, [])
        taken = make.take_along(site, pick, self.out)
        folder = self.out / "inside/tide/en/low-water"
        self.assertEqual([p.name for p in sorted(folder.iterdir())], ["001.webp", "002.webp"])
        lines = [f"{p.name} {len(p.read_bytes())} {size} {hashlib.sha256(p.read_bytes()).hexdigest()}" for p, size in zip(sorted(folder.iterdir()), ["600x900", "1080x1500"])]
        self.assertEqual(taken, {"tide/en": {"low-water": lines}})
        self.assertEqual((self.out / "inside/tide/index.json").read_text(), "[1,2]")
        before = {f: f.read_bytes() for f in folder.iterdir()}
        site.pages |= {"https://tide.example/comics/low-water-01.jpg": drawn(color=(9, 9, 9)), "https://tide.example/comics/low-water-02.jpg": 503}
        with self.assertRaises(make.Trouble):
            make.take_along(site, pick, self.out)
        self.assertEqual({f: f.read_bytes() for f in folder.iterdir()}, before, "all of it or nothing")

    def run_with(self, series, site, *more):
        """The whole script. Returns what it wrote, by name."""
        picks = self.out / "picks.json"
        picks.write_text(json.dumps({"places": [{"id": "tide", "name": "Tide"}], "series": series}))
        with mock.patch.object(make, "Web", lambda *_: site), mock.patch("sys.argv", ["make.py", str(self.out / "out"), "--picks", str(picks), *map(str, more)]), mock.patch("builtins.print"):
            make.main()
        return {f.relative_to(self.out / "out").as_posix(): f.read_bytes() for f in (self.out / "out").rglob("*") if f.is_file()}

    def test_what_is_not_wanted_in_the_app_any_more_goes_with_all_its_pages(self):
        site = Site(blog())
        pick = PICK | {"how": BLOG, "inside": {"chapters": ["low-water", "high-water"]}}
        files = self.run_with([pick], site)
        self.assertEqual({f for f in files if f.startswith("inside/")}, {"inside/tide/tide/low-water/001.webp", "inside/tide/tide/low-water/002.webp", "inside/tide/tide/high-water/001.webp"})
        self.assertIn("| Tide | Tide by Ana | [CC-BY-4.0](https://cc.example/by) |", files["CREDITS.md"].decode())
        files = self.run_with([pick | {"inside": {"chapters": ["high-water"]}}], site)
        self.assertEqual([f for f in files if f.startswith("inside/")], ["inside/tide/tide/high-water/001.webp"])
        self.assertEqual(list(json.loads(files["inside.json"])["tide/tide"]), ["high-water"])
        files = self.run_with([pick | {"license": "CC BY-NC 4.0"}], site)
        self.assertEqual([f for f in files if f.startswith("inside/")], [])
        self.assertEqual(json.loads(files["inside.json"]), {})

    def test_only_pictures_that_everybody_may_pass_on_go_into_the_app(self):
        site = Site(blog() | {"https://tide.example/c.jpg": drawn(1200, 1800)})
        more = {"how": BLOG, "cover": {"url": "https://tide.example/c.jpg"}, "scene": {"url": "https://tide.example/c.jpg"}}
        free, other = PICK | more | {"inside": {"chapters": ["low-water"]}}, PICK | more | {"id": "ebb", "title": "Ebb", "license": "CC BY-NC-SA 4.0"}
        self.run_with([free, other], site)
        app = self.out / "app"
        (app / "covers").mkdir(parents=True)
        (app / "covers/old.webp").write_bytes(b"")
        (app / "list.json").write_text("{}")
        self.run_with([free, other], site, "--app", app)
        names = {re.sub(r"-[0-9a-f]{8}\.", ".", f.relative_to(app).as_posix()) for f in app.rglob("*") if f.is_file()}
        self.assertEqual(names, {"list.json", "inside.json", "CREDITS.md", "series/tide.json", "series/ebb.json", "covers/tide.webp", "covers/tide-scene.webp", "inside/tide/tide/low-water/001.webp", "inside/tide/tide/low-water/002.webp"})
        self.assertIn("Tide", (app / "CREDITS.md").read_text())
        self.assertNotIn("Ebb", (app / "CREDITS.md").read_text())
        self.run_with([free | {"license": "CC BY-NC 4.0"}, other], site, "--app", app)
        self.assertEqual(sorted(f.name for f in app.iterdir()), ["CREDITS.md", "inside.json", "list.json", "series"], "the license was put right after the run")
        self.assertEqual((app / "inside.json").read_text(), "{}")

    def test_what_is_in_the_apps_folder_goes_only_when_the_new_files_are_there(self):
        pick, site = PICK | {"how": BLOG, "inside": {"chapters": ["low-water"]}}, Site(blog())
        self.run_with([pick], site)
        out, app = self.out / "out", self.out / "app"

        def all(folder):
            return {f: f.read_bytes() for f in folder.rglob("*") if f.is_file()}

        before = all(out)
        for folder in (out, out / "app", self.out, out / ".." / "out"):
            with self.assertRaisesRegex(SystemExit, "is emptied first"):
                raise SystemExit(self.pack([pick], folder))
        self.assertEqual(all(out), before)
        app.mkdir()
        (app / "README.md").write_text("somebody's")
        self.assertIn("something else", self.pack([pick], app))
        (app / "README.md").unlink()
        self.assertIsNone(self.pack([pick], app))
        there = all(app)
        (out / "series/tide.json").unlink()
        (out / "inside/tide/tide/low-water/002.webp").unlink()
        self.assertIn("doesn't have inside/tide/tide/low-water/002.webp, series/tide.json", self.pack([pick], app))
        self.assertEqual(all(app), there)

    def pack(self, series, app):
        return make.pack(self.out / "out", app, {"series": series})

    def test_a_look_without_the_internet_keeps_the_pictures(self):
        site, how = Site(blog() | {"https://tide.example/c.jpg": drawn(1200, 1800)}), {"recipe": "numbered", "last": 1, "guess": "https://tide.example/comics/low-water-0{n}.jpg"}
        pick = PICK | {"how": how, "cover": {"url": "https://tide.example/c.jpg"}, "scene": {"url": "https://tide.example/c.jpg"}}
        before = json.loads(self.run_with([pick], site)["list.json"])["series"][0]
        files = self.run_with([pick], site, "--blind")
        after = json.loads(files["list.json"])["series"][0]
        self.assertEqual([after[k] for k in ("cover", "scene", "light")], [before[k] for k in ("cover", "scene", "light")])
        self.assertIn(after["cover"]["file"], files)
        entry = make.make(make.Blind(), pick | {"cover": {"url": "https://tide.example/book.cbz#1.jpg"}}, self.out / "new", False, [])
        self.assertNotIn("cover", entry, "nobody fetches a book for its cover")

    def test_a_damaged_picture_costs_only_itself(self):
        data = bytearray(drawn(kind="PNG"))
        at = data.index(b"IDAT")
        data[at:at + 4] = b"I@AT"
        site = Site(blog() | {"https://tide.example/c.png": bytes(data)})
        files = self.run_with([PICK | {"how": BLOG, "cover": {"url": "https://tide.example/c.png"}}], site)
        self.assertEqual(json.loads(files["list.json"])["series"][0]["chapters"], 2)
        self.assertIn("no new cover", files["report.md"].decode())

    def test_what_can_be_looked_through_gets_a_white_page(self):
        data = io.BytesIO()
        Image.new("RGBA", (4, 6), (0, 0, 0, 0)).save(data, "PNG")
        self.assertEqual(make.opened(data.getvalue(), "x").getpixel((0, 0)), (255, 255, 255))

    def test_only_what_everybody_may_pass_on_goes_into_the_app(self):
        for license, free in {"CC BY 4.0": True, "CC BY": True, "CC-BY-SA-4.0": True, "CC0 1.0": True, "Public domain": True, "CC BY-NC 2.5": False, "CC BY-NC-SA 3.0 US": False, "CC BY-ND 4.0": False, "": False}.items():
            self.assertEqual(bool(make.FREE.fullmatch(license)), free, license)
        with self.assertRaisesRegex(make.Trouble, "NC"):
            make.take_along(Site({}), PICK | {"license": "CC BY-NC 4.0", "inside": {"chapters": ["1"]}}, self.out)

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

    def test_an_archive_with_a_heading_for_each_chapter(self):
        archive = """<h2>Prologue (Oct 2003 – Nov 2003)</h2><a href="/comic/1/">1</a><a href="/comic/2/">2</a><h2>Chapter 6, Part 1 (Dec 2004 – Jan 2005)</h2><a href="/comic/3/">3</a>
            <h2>Chapter 6, Part 2 (Jan 2005 – Jun 2005)</h2><a href="/comic/4/">4</a><h2>10th Anniversary Chapter (Oct 2013 – Nov 2013)</h2><a href="/comic/5/">5</a>"""
        chapters = list(make.RECIPES["twokinds"](Site({"https://two.example/archive/": archive}), {"index": "https://two.example/archive/", "picture": "/comics/"}, {}))
        self.assertEqual([(c["id"], c["title"], c["number"], len(c["pages"])) for c in chapters], [("1", "Prologue", "0", 2), ("3", "Chapter 6, Part 1", "6", 1), ("4", "Chapter 6, Part 2", "6.2", 1), ("5", "10th Anniversary Chapter", None, 1)])

    def test_an_index_of_many_pages_is_read_to_its_end(self):
        pages = {"https://b.example/?list=1": '<a href="/one-2/">2</a><a href="/one-1/">1</a>', "https://b.example/?list=2": '<a href="/zero-1/">0</a>', "https://b.example/?list=3": "<p>Nothing"}
        pages |= {f"https://b.example/img/{s}.jpg": drawn() for s in ("one-1", "one-2", "zero-1")}
        how = {"recipe": "posts", "index": "https://b.example/?list={n}", "post": r"https://b\.example/(?P<slug>(?P<chapter>[a-z]+)-\d)/", "guess": "https://b.example/img/{slug}.jpg", "picture": "/img/"}
        _, file = self.make(Site(pages), how)
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("Zero", 1), ("One", 2)])

    def test_links_beside_the_list_do_not_put_the_pages_in_another_order(self):
        # "First", "Previous", and then the list. This is how it was at a real site.
        pages = {"https://b.example/": "".join(f'<a href="/{name}/">x</a>' for name in ("tide-001", "tide-002", "tide-003", "tide-002", "tide-cover", "tide-001"))}
        pages |= {f"https://b.example/img/tide-{n}.jpg": drawn() for n in ("cover", "001", "002", "003")}
        how = {"recipe": "posts", "index": "https://b.example/", "post": r"https://b\.example/(?P<slug>(?P<chapter>[a-z]+)-(?:cover|\d+))/", "guess": "https://b.example/img/{slug}.jpg", "picture": "/img/"}
        _, file = self.make(Site(pages), how)
        self.assertNotIn("in another order now", "".join(self.report))
        _, file = self.make(Site(pages), how | {"by_name": True})
        self.assertEqual([re.search(r"tide-(\w+)", page)[1] for page in file["chapters"][0]["pages"]], ["cover", "001", "002", "003"])
        self.assertIn("has its pages in another order now", "".join(self.report))

    def test_a_page_that_its_creator_took_away_is_reported(self):
        how = {"recipe": "numbered", "last": 3, "guess": "https://v.example/{n}.png"}
        site = Site({f"https://v.example/{n}.png": drawn(kind="PNG") for n in (1, 2, 3)})
        self.make(site, how)
        _, file = self.make(site, how | {"without": [2]})
        self.assertEqual(len(file["chapters"][0]["pages"]), 2)
        self.assertIn("**1 has 1 pages less now**, such as https://v.example/2.png", "".join(self.report))

    def test_a_new_page_between_the_old_ones_is_reported_and_one_at_the_end_is_not(self):
        how = {"recipe": "numbered", "last": 3, "guess": "https://v.example/{n}.png"}
        site = Site({f"https://v.example/{n}.png": drawn(kind="PNG") for n in (1, 2, 3, 4)})
        self.make(site, how | {"without": [2]})
        self.make(site, how | {"without": [2], "last": 4})
        self.assertNotIn("**1 has", "".join(self.report))
        _, file = self.make(site, how | {"last": 4})
        self.assertEqual(len(file["chapters"][0]["pages"]), 4)
        self.assertIn("**1 has new pages between the old ones**, such as https://v.example/2.png", "".join(self.report))

    def test_strips_with_a_number_are_put_together(self):
        pages = {"https://s.example/": "".join(f'<a href="/2020/01/0{n}/000{n}-x/">x</a>' for n in range(1, 6))}
        pages |= {f"https://s.example/c/{n}.jpg": drawn() for n in range(1, 6)}
        how = {"recipe": "posts", "newest_first": False, "every": 2, "index": "https://s.example/", "post": r"https://s\.example/(?P<year>\d+)/(?P<month>\d+)/(?P<day>\d+)/000(?P<number>\d)-x/", "guess": "https://s.example/c/{number}.jpg", "picture": "/c/"}
        _, file = self.make(Site(pages), how)
        self.assertEqual([(c["title"], len(c["pages"])) for c in file["chapters"]], [("1 to 2", 2), ("3 to 4", 2), ("5", 1)])

    def test_a_post_whose_address_says_less_is_told_by_hand_and_a_cover_comes_first(self):
        posts = {"tide-002": "2024-01-03-tide-002", "cover": "2024-01-02-cover", "tide-001": "2024-01-01-tide-001"}
        pages = {"https://s.example/": '<a href="/comic/about/">x</a>' + "".join(f'<a href="/comic/{p}/">x</a>' for p in posts)}
        pages |= {f"https://s.example/comic/{p}/": f'<img src="/up/logo.png"><img src="/up/{picture}.jpg">' for p, picture in posts.items()}
        pages |= {f"https://s.example/up/{picture}.jpg": drawn() for picture in posts.values()}
        how = {"recipe": "posts", "index": "https://s.example/", "post": r"https://s\.example/comic/(?P<slug>(?P<chapter>[a-z]+)-\d+)/", "guess": "https://s.example/up/{year}-{slug}.jpg", "picture": r"/up/\d+",
               "odd": {"https://s.example/comic/cover/": {"slug": "cover", "chapter": "tide"}}}
        _, file = self.make(Site(pages), how)
        chapter, = file["chapters"]
        self.assertEqual([p.split(" ")[0] for p in chapter["pages"]], ["2024-01-02-cover.jpg", "2024-01-01-tide-001.jpg", "2024-01-03-tide-002.jpg"])
        self.assertEqual(chapter["date"], "2024-01-01")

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
        report = []
        with self.assertRaises(make.Trouble):
            make.make(site, PICK | {"how": how | {"license": "by/4.0"}}, self.out, True, report)
        self.assertIn("not by/4.0", report[0])

    def test_a_large_file_comes_page_by_page_instead(self):
        item = {"metadata": {"licenseurl": "x/by/4.0/"}, "files": [{"name": "Tide.cbz", "source": "original", "size": "167032158"}]}
        body = lambda n: {"width": 900 * n, "items": [{"items": [{"body": {"id": f"https://iiif.archive.org/{n}/full/max/0/default.jpg"}}]}]}
        site = Site({"https://archive.org/metadata/t": item, "https://iiif.archive.org/iiif/t/manifest.json": {"items": [body(1), body(2)]}} | {f"https://iiif.archive.org/{n}/full/{width},/0/default.jpg": drawn() for n, width in ((1, 900), (2, 1280))})
        _, file = self.make(site, {"recipe": "archive_org", "items": ["t"], "license": "by/4.0"})
        self.assertEqual(len(file["chapters"][0]["pages"]), 2)
        # One that is smaller than the manifest says comes only as it is.
        site.pages["https://iiif.archive.org/1/full/900,/0/default.jpg"] = 501
        site.pages["https://iiif.archive.org/1/full/max/0/default.jpg"] = drawn(800, 1200)
        for before in (True, False):
            if before:
                (self.out / "series/tide.json").unlink()
                (self.out / "seen/tide.looks.json").unlink()
            site.asked.clear()
            _, file = self.make(site, {"recipe": "archive_org", "items": ["t"], "license": "by/4.0"})
            self.assertRegex(file["chapters"][0]["pages"][0], r"^1/full/max/0/default\.jpg \d+ 800x1200$")
            self.assertEqual("https://iiif.archive.org/1/full/900,/0/default.jpg" in site.asked, before)

    def test_xkcd_goes_on_past_a_strip_that_is_no_picture(self):
        pages = {"https://xkcd.com/info.0.json": {"num": 3}} | {f"https://xkcd.com/{n}/info.0.json": {"img": f"https://imgs.xkcd.com/comics/{n}.png"} for n in (1, 2, 3)}
        pages |= {f"https://imgs.xkcd.com/comics/{n}.png": drawn(kind="PNG") for n in (1, 3)}
        pages["https://xkcd.com/2/info.0.json"] = {"img": "https://imgs.xkcd.com/comics/"}
        _, file = self.make(Site(pages), {"recipe": "xkcd"})
        self.assertEqual(len(file["chapters"][0]["pages"]), 2)

    def test_xkcd_does_not_show_a_strip_twice_for_one_that_only_plays_in_a_browser(self):
        pages = {"https://xkcd.com/info.0.json": {"num": 3}} | {f"https://xkcd.com/{n}/info.0.json": {"img": f"https://imgs.xkcd.com/comics/{name}.png"} for n, name in ((1, "tide"), (2, "tide"), (3, "moon"))}
        pages |= {f"https://imgs.xkcd.com/comics/{name}.png": drawn(kind="PNG") for name in ("tide", "moon")}
        for _ in range(2):
            _, file = self.make(Site(pages), {"recipe": "xkcd"})
            self.assertEqual([p.split(" ")[0] for p in file["chapters"][0]["pages"]], ["tide.png", "moon.png"])
            self.assertIn("2/info.0.json: something to play with", self.report[0])

    def test_a_server_that_does_not_say_how_big_a_page_is_gets_a_few_whole_ones_weighed(self):
        class Silent(Site):
            def get(self, url, headers=None, **more):
                r = super().get(url, headers, **more)
                if not more.get("stream"):
                    self.weighed.append(url)
                del r.headers["content-length"]
                return r
        pages = {f"https://v.example/{n:03}.jpg": drawn(600, 900 + n) for n in range(1, 101)}
        how = {"recipe": "numbered", "last": 100, "guess": "https://v.example/{n:03}.jpg", "page": "https://v.example/?p={n}", "picture": "x"}
        site = Silent(pages)
        site.weighed = []
        entry, file = self.make(site, how, cover={"url": "https://v.example/050.jpg"})
        weighed = [u for u in site.weighed if u in pages][:-1]
        self.assertTrue(10 <= len(weighed) <= 14, len(weighed))
        self.assertTrue(all(p.split(" ")[1] == "-" for c in file["chapters"] for p in c["pages"]), "a page keeps saying that nobody knows")
        whole = sum(map(len, pages.values()))
        self.assertTrue(whole * 0.9 < entry["bytes"] < whole * 1.1, (whole, entry["bytes"]))
        # The next run has the answer already.
        site.weighed.clear()
        again, _ = self.make(site, how, cover={"url": "https://v.example/050.jpg"})
        self.assertEqual((again["bytes"], len(site.weighed)), (entry["bytes"], 1))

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
        with mock.patch.object(make, "Web", lambda *_: Site(blog())), mock.patch("sys.argv", ["make.py", str(out), "--picks", str(picks)]), mock.patch("builtins.print"):
            self.assertEqual(make.main(), 0)
            first = json.loads((out / "list.json").read_text())
            make.main()
            self.assertEqual(json.loads((out / "list.json").read_text()), first, "nothing new, so not even another date")
        with mock.patch.object(make, "Web", lambda *_: Site({})), mock.patch("sys.argv", ["make.py", str(out), "--picks", str(picks)]), mock.patch("builtins.print"):
            make.main()
        after = json.loads((out / "list.json").read_text())
        self.assertEqual([s["id"] for s in after["series"]], ["tide", "other"])
        self.assertIn("not renewed", (out / "report.md").read_text())


if __name__ == "__main__":
    unittest.main()
