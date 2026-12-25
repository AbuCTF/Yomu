"""Makes the list of comics that come with Yomu. It needs the internet and Pillow, the app and its tests don't.

    python scripts/shelf/make.py OUT                 every series in picks.json
    python scripts/shelf/make.py OUT --only gaia     one of them, the others stay as they are
    python scripts/shelf/make.py OUT --again         look at every page again, not only at new ones
    python scripts/shelf/make.py OUT --minutes 60    don't spend longer than that on pages that only lack their shape
    python scripts/shelf/make.py OUT --blind         without the internet: only series whose addresses can be written down
    python scripts/shelf/make.py OUT --blind --checked pages-checked.txt      the same, with sizes that somebody else has found

picks.json is written by hand: which comic, who made it, which page says that it may be copied, and which recipe finds its
pages. A recipe only reads the lists that a site shows everybody. This script asks for each new page once, slowly, looks
whether it is a picture, and leaves out a chapter that has a hole. It writes into OUT:

    list.json              all series, for the app's shelf
    series/<id>.json       the chapters of one series, with the address, size and shape of every page
    covers/<id>-<x>.webp   small covers
    inside.json, inside/   the chapters that picks.json wants inside the app
    seen/                  what was found on which page, so that the next run asks only for what is new
    report.md              what was found, and what went wrong
"""

import argparse
import concurrent.futures
import datetime
import hashlib
import io
import json
import math
import pathlib
import re
import shutil
import signal
import sys
import threading
import time
import zipfile
from html.parser import HTMLParser
from urllib.parse import quote, unquote, urljoin, urlsplit

import requests
from PIL import Image, ImageFile

HERE = pathlib.Path(__file__).parent
FORMAT = 1
# As wide as a phone. The app shows it behind the name of a comic, from the top edge of the screen.
SCENE = (1080, 1620)
KINDS = {"JPEG", "PNG", "GIF", "WEBP"}
PHONE = 1080
# Whoever builds or sells an app with these inside may do that. Not so with NC and ND.
FREE = re.compile(r"CC0\b.*|Public domain|CC[ -]BY(-SA)?([ -]\d.*)?")


class Trouble(Exception):
    """This page, chapter or series can't be used. The others can."""


class Gone(Trouble):
    """The site has answered, and the answer isn't a page. Any other trouble can be over the next time."""


class Refused(Gone):
    """Its license isn't the one that was checked. Then an older look at it doesn't count either."""


class Stopped(Exception):
    """Somebody wants the run to end. What was found so far is kept."""


STOP = threading.Event()


# Asking


class Rules:
    """A site's robots.txt, read as RFC 9309 says. Python's own reader knows no * and no $ in older versions, and no pause of 2.5 seconds."""

    def __init__(self, text=""):
        groups, names, ended = {}, [], True
        for line in text.splitlines():
            key, colon, value = line.partition("#")[0].partition(":")
            key, value = key.strip().lower(), value.strip()
            if not colon:
                continue
            if key == "user-agent":
                names = [value.lower()] if ended else names + [value.lower()]
                ended = False
            elif key in ("allow", "disallow", "crawl-delay"):
                ended = True
                for name in names:
                    groups.setdefault(name, []).append((key, value))
        mine = next((some for name, some in groups.items() if name.split("/")[0].strip() == "yomu"), groups.get("*", []))
        self.lines = [(len(value), key == "allow", self.pattern(value)) for key, value in mine if key in ("allow", "disallow") and value]
        self.pause = max((float(value) for key, value in mine if key == "crawl-delay" and re.fullmatch(r"\d+(\.\d+)?", value)), default=0)

    @staticmethod
    def pattern(value):
        value, end = (value[:-1], "$") if value.endswith("$") else (value, "")
        return re.compile(".*".join(re.escape(unquote(part)) for part in value.split("*")) + end)

    def allow(self, url):
        parts = urlsplit(url)
        path = unquote(parts.path or "/") + (f"?{unquote(parts.query)}" if parts.query else "")
        # The longest line that fits wins, and of two that are as long the one that allows it.
        return max(((length, yes) for length, yes, pattern in self.lines if pattern.match(path)), default=(0, True))[1]


class Host:
    """What has to be known about a site between two requests. One request at a time, whoever asks."""

    def __init__(self):
        self.lock, self.last, self.rules = threading.RLock(), -math.inf, None


class Web:
    """One request at a time, with a pause between two to the same site: the one that its robots.txt asks for, if that is longer.
    After `minutes`, pages that are known but for their shape are left as they are. `hosts` is for several that work at the same time."""

    def __init__(self, pause=1.0, minutes=math.inf, hosts=None):
        self.http = requests.Session()
        self.http.headers["User-Agent"] = "Yomu"
        self.pause = pause
        self.hosts = {} if hosts is None else hosts
        self.until = time.monotonic() + minutes * 60

    def knows(self, line):
        """Whether a page was looked at closely enough: "bytes WxH", or only "bytes" when there is no time for more."""
        return "x" in line or line != "" and time.monotonic() > self.until

    def host(self, url):
        """The site with what its robots.txt says. One without it allows everything, and one that can't say so now isn't asked for anything else."""
        site = "{0.scheme}://{0.netloc}".format(urlsplit(url))
        host = self.hosts.setdefault(site, Host())
        with host.lock:
            if host.rules is None:
                try:
                    host.rules = Rules(self.ask(host, site + "/robots.txt", self.pause).content.decode("utf-8-sig", "replace"))
                except Gone:
                    host.rules = Rules()
                except Trouble as e:
                    host.rules = e
        if isinstance(host.rules, Trouble):
            raise Trouble(str(host.rules))
        return host

    def get(self, url, **more):
        host = self.host(url)
        if not host.rules.allow(url):
            raise Gone(f"{url}: the site's robots.txt says no")
        return self.ask(host, url, max(self.pause, host.rules.pause), **more)

    def ask(self, host, url, pause, **more):
        for turn in range(4):
            r = None
            with host.lock:
                wait = host.last + pause - time.monotonic()
                if STOP.wait(max(wait, 0)):
                    raise Stopped()
                try:
                    r = self.http.get(url, timeout=60, **more)
                except requests.RequestException as e:
                    problem = Trouble(f"{url}: {type(e).__name__}")
                finally:
                    host.last = time.monotonic()
            if r is not None:
                if r.status_code < 400:
                    return r
                if r.status_code < 500 and r.status_code not in (408, 425, 429):
                    raise Gone(f"{url}: HTTP {r.status_code}")
                problem = Trouble(f"{url}: HTTP {r.status_code}")
            after = r.headers.get("Retry-After", "") if r is not None else ""
            if STOP.wait(min(int(after) if after.isdigit() else self.pause * 5 * 2**turn, 120)):
                raise Stopped()
        raise problem

    def text(self, url):
        r = self.get(url)
        if "charset" not in r.headers.get("content-type", ""):
            r.encoding = "utf-8"
        return r.text

    def json(self, url):
        try:
            return self.get(url).json()
        except ValueError:
            raise Trouble(f"{url}: not JSON")

    def look(self, url):
        """The line that the app gets for a page: address, bytes and shape."""
        for turn in range(3):
            try:
                return self.measure(url)
            except requests.RequestException as e:
                # The answer was there, and the line broke while the picture came.
                problem = Trouble(f"{url}: {type(e).__name__}")
        raise problem

    def measure(self, url):
        with self.get(url, headers={"Range": "bytes=0-65535"}, stream=True) as r:
            kind = r.headers.get("content-type", "")
            if kind.startswith("text/"):
                raise Gone(f"{url}: a web page, not a picture")
            whole = r.headers.get("content-range", "").rpartition("/")[2] if r.status_code == 206 else r.headers.get("content-length", "")
            head = b""
            for piece in r.iter_content(16384):
                head += piece
                if shape(head) and len(head) >= 16384:
                    break
            size = shape(head)
        if size is None:
            size = shape(self.get(url).content)
        if size is None:
            raise Gone(f"{url}: not a picture that Yomu can show")
        return f"{whole if whole.isdigit() else '-'} {size[0]}x{size[1]}"


class Blind(Web):
    """No internet. What picks.json says has to be enough, and nobody has looked at the pages, or somebody else has: `checked` is
    a list with one page on each line, its address and its bytes, or "missing" for one that isn't there."""

    def __init__(self, checked=""):
        super().__init__()
        self.checked = dict(line.split()[:2] for line in checked.splitlines() if len(line.split()) > 1)

    def knows(self, line):
        return False

    def get(self, url, **more):
        raise Trouble(f"{url}: not asked")

    def look(self, url):
        bytes = self.checked.get(url, "")
        if bytes and not bytes.isdigit():
            raise Gone(f"{url}: {bytes}")
        return bytes

    def ending(self, url, endings):
        """The same page with the ending that somebody has seen."""
        same = [url] + [url.rpartition(".")[0] + "." + e for e in endings]
        return next((u for u in same if self.checked.get(u, "").isdigit()), url)


def opened(data, name):
    """A picture without a palette and without holes to look through."""
    try:
        picture = Image.open(io.BytesIO(data))
        if picture.mode in ("RGBA", "LA", "PA") or "transparency" in picture.info:
            picture = picture.convert("RGBA")
            picture = Image.alpha_composite(Image.new("RGBA", picture.size, "white"), picture)
        return picture.convert("RGB")
    except Exception as e:  # Pillow has many: SyntaxError for a damaged PNG, for one
        raise Trouble(f"{name}: {type(e).__name__}: {e}")


def shape(data):
    """Width and height, or None when the start of the file doesn't say."""
    parser = ImageFile.Parser()
    try:
        parser.feed(data)
        return parser.image.size if parser.image and parser.image.format in KINDS else None
    except Exception:
        return None


# Reading pages


class Tags(HTMLParser):
    def __init__(self, html):
        super().__init__(convert_charrefs=True)
        self.all = []
        self.feed(html)

    def handle_starttag(self, tag, attrs):
        self.all.append([tag, dict(attrs), ""])

    def handle_data(self, data):
        if self.all:
            self.all[-1][2] += data


def links(html, base):
    """(address, words) of every link, in the order of the page, each address once."""
    found = {}
    for tag, attrs, words in Tags(html).all:
        if tag == "a" and attrs.get("href"):
            found.setdefault(urljoin(base, attrs["href"].strip()), words.strip())
    return list(found.items())


def pictures(html, base):
    found = []
    for tag, attrs, _ in Tags(html).all:
        if tag == "img":
            found += [urljoin(base, attrs[k].strip()) for k in ("data-src", "data-lazy-src", "src") if attrs.get(k)][:1]
        if tag == "meta" and attrs.get("property") == "og:image" and attrs.get("content"):
            found.append(urljoin(base, attrs["content"].strip()))
    return list(dict.fromkeys(found))


def one_picture(web, page, pattern):
    """The comic on a page that also has a logo, buttons and avatars."""
    found = [p for p in pictures(web.text(page), page) if re.search(pattern, p)]
    if not found:
        raise Trouble(f"{page}: no picture like {pattern}")
    return found[0]


def words(slug):
    """'the-third-age' -> 'The third age'"""
    text = unquote(slug).replace("-", " ").replace("_", " ").strip()
    return text[:1].upper() + text[1:]


# Recipes. Each one takes what picks.json says and gives the chapters: id, title, number, date, and the pages' addresses.
# `seen` remembers what stood on a page that was read before.

RECIPES = {}


def recipe(f):
    RECIPES[f.__name__] = f
    return f


@recipe
def pepper_and_carrot(web, how, seen):
    """The index file that the site keeps for apps."""
    base = "https://www.peppercarrot.com/0_sources/"
    for e in web.json(base + "episodes-v1.json"):
        number = re.match(r"ep(\d+)_(.+)", e["name"])
        if not number or int(number[1]) == 0 or how["language"] not in e.get("translated_languages", []):
            continue
        pages = e.get("pages", {})
        names = [pages.get("title")] + [pages[k] for k in sorted((k for k in pages if k.isdigit()), key=int)] + [pages.get("credits")]
        yield {
            "id": e["name"], "title": words(number[2]), "number": str(int(number[1])), "date": e.get("published", "")[:10],
            "pages": [f"{base}{e['name']}/low-res/{how['language']}_{n}" for n in dict.fromkeys(names) if n],
            "cover": f"{base}{e['name']}/low-res/{how['language']}_{pages['cover']}" if pages.get("cover") else None,
        }


@recipe
def folder(web, how, seen):
    """A folder that a web server lists. The pattern `file` finds the group `strip`, and one strip can be several files.
    `together` strips make a chapter."""
    strips = {}
    if isinstance(web, Blind) and "blind" in how:
        rule, parts, last = how["blind"]
        strips = {n: [rule.format(n=n, part=part) for part in parts] for n in range(1, last + 1)}
    for address, _ in [] if strips else links(web.text(how["index"]), how["index"]):
        if m := re.fullmatch(how["file"], unquote(urlsplit(address).path.rpartition("/")[2])):
            strips.setdefault(int(m["strip"]), []).append(address)
    for number, start in enumerate(range(1, max(strips, default=0) + 1, how["together"]), 1):
        mine = [n for n in range(start, start + how["together"]) if n in strips]
        if mine:
            yield {"id": str(start), "title": f"{start} to {mine[-1]}", "number": str(number), "pages": [a for n in mine for a in sorted(strips[n])]}


@recipe
def posts(web, how, seen):
    """A blog with one post for each page: /2025/11/02/the-third-age-024-025/. The pattern `post` has the group `chapter`, and
    maybe year, month, day and `slug`. `odd` has the groups of posts whose address says less, by address. A cover comes first in
    its chapter, whenever it was posted. `by_name` puts the pages in the order of their slugs, for an index with more links to them
    than the ones in its list. With `every`, so many posts make a chapter, by the group `number` if there is one.
    `guess` is what the picture's address should be. Only if there is none, the post is read. `blind` says what was in the
    list when somebody read it."""
    if isinstance(web, Blind) and "blind" in how:
        yield from day_by_day(how)
        return

    def groups(address):
        m = re.fullmatch(how["post"], address)
        return how.get("odd", {}).get(address) or m and m.groupdict()
    found, n = {}, 1
    while True:
        index = how["index"].format(n=n)
        here = {a: m for a, _ in links(web.text(index), index) if (m := groups(a))}
        new = here.keys() - found.keys()
        found |= here
        if "{n}" not in how["index"] or not new:
            break
        n += 1
    in_order = list(found.items())[:: -1 if how.get("newest_first", True) else 1]
    chapters = {}
    for count, (address, m) in enumerate(in_order, 1):
        if every := how.get("every"):
            start = (int(m.get("number", count)) - 1) // every * every + 1
            chapter = f"{start}-to-{start + every - 1}"
        else:
            chapter = m["chapter"]
        chapters.setdefault(chapter, []).append((address, m))
    for pages in chapters.values():
        if how.get("by_name"):
            pages.sort(key=lambda page: page[1]["slug"])
        pages.sort(key=lambda page: not re.search(r"(^|-)cover$", page[1].get("slug", "")))
    for number, (id, title, pages) in enumerate(in_parts(how, chapters, lambda page: name_of(seen.get(page[0]) or guessed(how, page[1]) or page[0])), 1):
        first = pages[0][1]
        if every := how.get("every"):
            start = int(id.partition("-")[0])
            last = max(int(m.get("number", start + n)) for n, (_, m) in enumerate(pages))
            title = f"{start} to {last}" if last > start else str(start)
        yield {
            "id": id, "title": title, "number": str(number), "date": "{year}-{month}-{day}".format(**first) if "year" in first else None,
            "pages": [(guessed(how, m), address, how["picture"]) for address, m in pages],
        }


def guessed(how, m):
    """Some sites say the day only on the page itself."""
    try:
        return how["guess"].format(**m)
    except KeyError:
        return None


def stem(address):
    """The address of a picture without its ending. A page that is there as PNG and not as JPEG is still the same page."""
    return re.sub(r"\.\w{3,4}$", "", address or "")


def name_of(address):
    """What a web page and its picture have in common: high-water-01, for /2026/01/03/high-water-01/ and /comics/2026-01-03-high-water-01.jpg."""
    return re.sub(r"^\d{4}-\d\d-\d\d[-_]", "", stem(address).rstrip("/").rpartition("/")[2])


def in_parts(how, chapters, name_of_page):
    """(id, title, pages) of each. With `split`, a long one is cut into parts of about as many pages, so that nobody waits for
    two hundred pages before the first can be read. A comic that still `grows` gets full parts and a rest.
    A cut that was published stays where it is, or pages would be missing for everybody who has the part before it already: `published`
    has the names of the pages of each id. Then only the last part gets longer, and a new one starts when it is too long."""
    for chapter, pages in chapters.items():
        title = how.get("titles", {}).get(chapter) or words(chapter)
        split = how.get("split", len(pages))
        name = lambda part: chapter if part == 1 else f"{chapter}-part-{part}"  # noqa: E731
        starts = {}
        if "split" in how:
            starts = cuts({part: how["published"][name(part)] for part in range(1, 1000) if name(part) in how.get("published", {})}, [name_of_page(p) for p in pages], split)
        if not starts and how.get("grows"):
            starts = dict(enumerate(range(0, len(pages), split), 1))
        elif not starts:
            parts = max(1, round(len(pages) / split))
            starts = {i + 1: len(pages) * i // parts for i in range(parts)}
        for (part, start), end in zip(starts.items(), list(starts.values())[1:] + [len(pages)]):
            yield name(part), (title if len(starts) == 1 else f"{title}, part {part}"), pages[start:end]


def cuts(published, pages, split):
    """{number of the part: where it starts}, or nothing for a chapter that is new. Both sides are names of pages."""
    place = {page: i for i, page in enumerate(pages) if page}
    everywhere = {name for names in published.values() for name in names}
    starts, end = {}, 0
    for part, names in published.items():
        here = [(place[name], lost) for lost, name in enumerate(names) if name in place]
        if not here:
            continue
        start, lost = here[0]
        # The first ones of it have another name now, or they are gone.
        while lost and start > end and pages[start - 1] not in everywhere:
            start, lost = start - 1, lost - 1
        if starts and start <= max(starts.values()):
            continue
        if part - 1 not in published and starts and end < start:
            starts[part - 1] = end  # Nobody knows any more what it had, but this is what is left for it.
        starts[part] = start if starts else 0
        end = max(end, here[-1][0] + 1)
    while starts and end < len(pages) and len(pages) - (start := max(starts.values())) > 1.5 * split:
        end = starts[max(starts) + 1] = max(start + split, end)
    return starts


def day_by_day(how):
    """Stories that ran with one page a day: the slug, the day of the first page, and the last number. The first page is a
    cover, number 0, unless `first` says something else. `odd` has what the address says instead of the plain number, and
    "043-044" takes two numbers. Stories without a rule have every page in `days`: "2024-01-29 001", or an address in place of the number."""
    chapters = {}
    for story in how["blind"]:
        pages = chapters[story["slug"]] = []

        def add(day, name):
            pages.append((day, name if "/" in name else how["guess"].format(year=day.year, month=f"{day:%m}", day=f"{day:%d}", slug=f"{story['slug']}-{name}")))
        for line in story.get("days", []):
            day, name = line.split(" ")
            add(datetime.date.fromisoformat(day), name)
        if "days" in story:
            continue
        day, n = datetime.date.fromisoformat(story["from"]), story.get("first", 0)
        while n <= story["last"]:
            name = story.get("odd", {}).get(str(n)) or (f"{n:03}" if n else "cover")
            add(day, name)
            double = re.fullmatch(r"\d{3}-(\d{3})", name)
            n = int(double[1]) + 1 if double else n + 1
            day += datetime.timedelta(1)
        if day.isoformat() != story["until"]:
            raise Trouble(f"{story['slug']}: the next story starts on {story['until']}, not on {day}")
    for number, (id, title, pages) in enumerate(in_parts(how, chapters, lambda page: name_of(page[1])), 1):
        yield {"id": id, "title": title, "number": str(number), "date": min(day for day, _ in pages).isoformat(), "pages": [a for _, a in pages]}


@recipe
def twokinds(web, how, seen):
    """The archive has a heading for each chapter, "Chapter 6, Part 2 (Jan 2005 – Jun 2005)", and a link for each page. The
    picture's address stands only on the page."""
    index = how["index"]
    chapters, title = {}, None
    for tag, attrs, text in Tags(web.text(index)).all:
        if tag in ("h2", "h3", "h4") and text.strip():
            title = re.sub(r"\s*\([^()]*\d{4}[^()]*\)$", "", text.strip())
        if tag == "a" and title and (m := re.search(r"/comic/(\d+)/?$", attrs.get("href") or "")):
            chapters.setdefault(title, []).append(urljoin(index, f"/comic/{m[1]}/"))
    for title, pages in chapters.items():
        m = re.fullmatch(r"Chapter (\d+)(?:, Part (\d+))?", title)
        number = "0" if title == "Prologue" else m and (m[1] if m[2] in (None, "1") else f"{m[1]}.{m[2]}")
        yield {"id": pages[0].rstrip("/").rpartition("/")[2], "title": title, "number": number, "pages": [(None, a, how["picture"]) for a in dict.fromkeys(pages)]}


@recipe
def numbered(web, how, seen):
    """Pages count up from one address to the next. `chapters` says where each one starts, [[1, "The Name & the Mark"], ...], and
    `split` makes parts of the long ones. `front` and `back` are covers with addresses of their own. Pages that don't follow `guess` are looked up on `page`."""
    last = how.get("last") or isinstance(web, Blind) and how.get("blind_last") or max(int(m[1]) for a, _ in links(web.text(how["index"]), how["index"]) if (m := re.search(how["number"], a)))
    starts = how.get("chapters") or [[1, None]]
    parts = []
    for i, (start, title) in enumerate(starts):
        end = starts[i + 1][0] - 1 if i + 1 < len(starts) else last
        step = how.get("split") or end - start + 1
        for part, begin in enumerate(range(start, end + 1, step), 1):
            until = min(begin + step - 1, end)
            parts.append((begin, until, f"Pages {begin} to {until}" if title is None else title if step > end - start else f"{title}, part {part}"))
    for number, (begin, until, title) in enumerate(parts, 1):
        def page(n):
            guess = how.get("odd", {}).get(str(n)) or how["guess"].format(n=n)
            return (guess, how["page"].format(n=n), how["picture"]) if "page" in how else guess
        front = how.get("front", []) if number == 1 else []
        back = how.get("back", []) if number == len(parts) else []
        yield {"id": str(begin), "title": title, "number": str(number), "pages": front + [page(n) for n in range(begin, until + 1) if n not in how.get("without", [])] + back}


@recipe
def xkcd(web, how, seen):
    """Strips have a number and a small JSON file each. A hundred of them make a chapter."""
    last = web.json("https://xkcd.com/info.0.json")["num"]

    def picture(n):
        address = f"https://xkcd.com/{n}/info.0.json"
        if address not in seen:
            seen[address] = web.json(address)["img"]
        # Some of them say nothing there, and some the picture of the strip before.
        if not re.search(r"\.(png|jpg|jpeg|gif)$", seen[address]) or seen[address] == seen.get(f"https://xkcd.com/{n - 1}/info.0.json"):
            raise Trouble(f"{address}: something to play with, not a picture")
        return seen[address]
    for start in range(1, last + 1, 100):
        end = min(start + 99, last)
        yield {"id": str(start), "title": f"{start} to {end}", "number": str(start // 100 + 1), "holes": True, "pages": [lambda n=n: picture(n) for n in range(start, end + 1) if n != 404]}


@recipe
def archive_org(web, how, seen):
    """Items at the Internet Archive that the creator put there. The CBZ if there is one, else one picture for each page."""
    for number, item in enumerate(how["items"], 1):
        item = item if isinstance(item, dict) else {"id": item}
        if isinstance(web, Blind) and "bytes" in item:
            yield {"id": item["id"], "title": item["title"], "number": str(number), "file": f"https://archive.org/download/{quote(item['id'])}/{quote(item['cbz'])} {item['bytes']} {item['pages']}"}
            continue
        data = web.json(f"https://archive.org/metadata/{item['id']}")
        license = data.get("metadata", {}).get("licenseurl", "")
        if how["license"] not in license:
            def stop(id=item["id"], why=license or "missing"):
                raise Refused(f"{id}: the license is {why}, not {how['license']}")
            yield {"id": item["id"], "title": item.get("title") or f"Issue {number}", "pages": [stop]}
            continue
        cbz = [f for f in data.get("files", []) if f["name"].lower().endswith(".cbz") and f.get("source") == "original" and f["name"] == item.get("cbz", f["name"])]
        chapter = {"id": item["id"], "title": item.get("title") or f"Issue {number}", "number": item.get("number", str(number)), "date": data["metadata"].get("date", "")[:10]}
        if cbz and int(cbz[0]["size"]) < how.get("largest", 80_000_000):
            address = f"https://archive.org/download/{quote(item['id'])}/{quote(cbz[0]['name'])}"
            yield chapter | {"file": f"{address} {cbz[0]['size']} {cbz[0].get('filecount', '-')}"}
            continue
        manifest = web.json(f"https://iiif.archive.org/iiif/{quote(item['id'])}/manifest.json")
        pages = [(c["items"][0]["items"][0]["body"]["id"], min(how.get("width", 1280), c["width"])) for c in manifest["items"]]
        # Some pages are smaller than the manifest says, and then the site only gives them as they are.
        yield chapter | {"pages": [[re.sub(r"/full/[^/]+/0/", f"/full/{size}/0/", address) for size in (f"{width},", "max")] for address, width in pages]}


@recipe
def listed(web, how, seen):
    """A few chapters, each with a rule for the addresses of its pages, or all addresses, or one CBZ or ZIP: "address bytes pages"."""
    for number, part in enumerate(how["chapters"], 1):
        chapter = {"id": part["id"], "title": part["title"], "number": str(number), "date": part.get("date")}
        if "file" in part:
            yield chapter | {"file": part["file"]}
        else:
            yield chapter | {"pages": [how.get("base", "") + p for p in part.get("pages", [])] or [part["guess"].format(n=n) for n in range(1, part["last"] + 1)]}


# Putting it together


def chapters_of(web, pick, old, seen, report, known, parts):
    """The chapters that are whole. What was looked at before isn't asked for again: `known` has the line of every page, `seen` the picture
    of every web page, and `parts` the names of the pages of every chapter that there ever was. All three are kept up to date."""
    before = {}
    for chapter in old.get("chapters", []):
        for line in chapter.get("pages", []):
            address, _, rest = line.partition(" ")
            address = urljoin(old.get("base", ""), address)
            before.setdefault(chapter["id"], chapter | {"pages": []})["pages"].append(address)
            if not known.get(address) or "x" in rest and "x" not in known[address]:
                known[address] = rest
    parts |= {id: [name_of(address) for address in chapter["pages"]] for id, chapter in before.items()}
    how, same, gone = pick["how"] | {"published": dict(parts)}, {stem(address): address for address, line in known.items() if line}, set()

    def measured(address):
        """Looks at a page if that is still to do. One that was there before stays for as long as the site doesn't say that it's gone."""
        if not web.knows(known.get(address, "")):
            try:
                known[address] = web.look(address)
            except Gone:
                # And nobody has to believe any more that this is where a page's picture is.
                gone.add(address)
                known.pop(address, None)
                for post in [p for p, a in seen.items() if a == address]:
                    del seen[post]
                raise
            except Trouble as e:
                if not known.get(address):
                    raise
                report.append(f"- {pick['id']}: kept as it was. {e}")
        return known[address]

    def find(page):
        """A page is an address, or a function that asks for it, or a guess with the web page to look at if there is nothing, or a
        list of addresses for the same picture, the best one first."""
        if isinstance(page, list):
            for address in sorted(page, key=lambda address: not known.get(address)):
                try:
                    measured(address)
                    return address
                except Trouble as e:
                    problem = e
            raise problem
        if not isinstance(page, tuple):
            return page() if callable(page) else page
        guess, post, pattern = page
        for address in dict.fromkeys((seen.get(post), guess and same.get(stem(guess)), guess)):
            if address:
                try:
                    measured(address)
                except Gone:
                    continue
                break
        else:
            address = one_picture(web, post, pattern).replace("http://", "https://", 1)
            measured(address)
        if not isinstance(web, Blind):
            seen[post] = address
        return address

    found = []
    for chapter in RECIPES[how["recipe"]](web, how, seen):
        lines, holes, names, may_miss_some = [], [], [], chapter.pop("holes", False)
        for page in chapter.pop("pages", []):
            names.append(name_of(page[0] or page[1] if isinstance(page, (tuple, list)) else "" if callable(page) else page))
            try:
                address = find(page)
                if isinstance(web, Blind):
                    address = web.ending(address, how.get("endings", []))
                lines.append((address, measured(address)))
                names[-1] = name_of(address)
            except Trouble as e:
                holes.append(e)
        parts[chapter["id"]] = [name for name in names if name]
        for hole in holes:
            report.append(f"- {pick['id']}, {chapter['title']}: {hole}")
        if holes and not may_miss_some:
            missing = f"{len(holes)} of {len(holes) + len(lines)} pages are missing"
            was = before.get(chapter["id"])
            if was is None or gone & set(was["pages"]) or any(isinstance(hole, Refused) for hole in holes):
                report.append(f"- {pick['id']}, {chapter['title']}: left out, {missing}")
            else:
                # The new pages can wait, and the ones that were there are fine.
                report.append(f"- {pick['id']}, {chapter['title']}: kept as it was, {missing}")
                found.append(was | {"pages": [(address, known[address]) for address in was["pages"]]})
            continue
        if isinstance(web, Blind) and "file" in chapter:
            address, bytes, count = chapter["file"].split(" ")
            chapter["file"] = f"{address} {web.look(address) or bytes} {count}"
        if lines or "file" in chapter:
            days = [m[1] for a, _ in lines if (m := re.search(r"/(\d{4}-\d\d-\d\d)[-_]", a))]
            found.append(chapter | {"pages": lines} | ({"date": min(days)} if days and not chapter.get("date") else {}))
    return found


def common(addresses):
    """What all of them start with, up to a slash."""
    if not addresses:
        return ""
    low, high = min(addresses), max(addresses)
    n = next((i for i, (a, b) in enumerate(zip(low, high)) if a != b), min(len(low), len(high)))
    start = low[: low.rfind("/", 0, n) + 1]
    return start if start.count("/") > 2 else ""


def art(web, source, name, out, keep_whole, room=(480, 720)):
    """A small cover, 2:3, or a scene: a large picture as wide as a phone, and a little higher than wide up to 2:3. The whole picture
    if the license allows no changes: a smaller size is not a change. "box" is the part to use, "focus" which end of it to keep where
    the shape doesn't fit, and "spot" what must stay in sight when the app cuts a scene once more. All of them go from 0 to 1.
    A picture in a book that comes as one file has its name there after a "#"."""
    address, _, inner = source["url"].partition("#")
    data = web.get(address).content
    if inner:
        with zipfile.ZipFile(io.BytesIO(data)) as book:
            data = book.read(inner)
    picture = opened(data, source["url"])
    if box := source.get("box"):
        if keep_whole:
            raise Trouble(f"{name}: this license allows no cut")
        w, h = picture.size
        picture = picture.crop((int(box[0] * w), int(box[1] * h), int(box[2] * w), int(box[3] * h)))
    if not keep_whole:
        w, h = picture.size
        flattest = 1.02 if room == SCENE else 1.5
        x, y = source.get("focus", [0.5, 0.5])
        cut = (min(w, h / flattest), min(h, w * 1.5))
        left, top = (w - cut[0]) * x, (h - cut[1]) * y
        picture = picture.crop((round(left), round(top), round(left + cut[0]), round(top + cut[1])))
    picture.thumbnail(room, Image.Resampling.LANCZOS)
    data = io.BytesIO()
    picture.save(data, "WEBP", quality=80, method=6)
    path = f"covers/{name}-{hashlib.sha256(data.getvalue()).hexdigest()[:8]}.webp"
    (out / "covers").mkdir(exist_ok=True)
    (out / path).write_bytes(data.getvalue())
    x, y = source.get("spot", [0.5, 0.5])
    return {"file": path, "x": x, "y": y, "width": picture.width, "height": picture.height}


# The number of the rule in light(). The app has the same rule and the same number, in ComicLight.kt, and works a light out again
# when the number is not its own.
RULE = 1


def light(picture):
    """The light of a comic, worked out from its large picture or its cover: hue and strength of the page, then hue and strength of the lamp on it."""
    pixels = [oklch(*rgb) for rgb in zip(*[iter(picture.convert("RGB").resize((32, 32), Image.Resampling.BOX).tobytes())] * 3)]
    # A yellow page looks muddy, so yellow has to fill nearly everything to win.
    page, chroma, seen = strongest(pixels, lambda l, c, h: 0.15 < l < 0.97 and c > 0.012, lambda l, c, h: math.sqrt(c) * (0.22 if 56 < h < 124 else 1))
    if seen < len(pixels) * 0.05:
        return [0, 0, 0, 0]
    # A little color on a gray cover is its title, not its page. The page stays gray, and that color becomes the lamp.
    if seen < len(pixels) * 0.25 or 56 < page < 124 and seen < len(pixels) * 0.6:
        return [0, 0, whole(lamp_hue(page)), held(chroma)]
    lamp, glow, lit = strongest(pixels, lambda l, c, h: l > 0.5 and c > 0.05 and apart(h, page) > 45, lambda l, c, h: c * c * l * (2.2 if 40 < h < 112 else 1))
    # Cyan is dull at the lightness of a page, so it moves toward blue.
    hue = whole(page + (236 - page) * 0.75 if 190 < page < 236 else page)
    strength = thousandth(min(max(chroma * 1.45, 0.045), 0.125))
    if lit < len(pixels) * 0.01:
        return [hue, strength, hue, 0.04]
    return [hue, strength, whole(lamp_hue(lamp)), held(glow)]


def lamp_hue(hue):
    """A light red is pink, so red and orange lamps move toward gold."""
    turned = hue - 360 if hue > 340 else hue
    return 78 - (78 - turned) * 0.35 if turned < 78 else hue


def held(chroma):
    return thousandth(min(max(chroma * 1.25, 0.125), 0.155))


def strongest(pixels, keep, worth):
    """Hue and chroma of the strongest of 24 slices of the color wheel, and how many pixels count. Each slice also has half of its two neighbors."""
    slices, seen = [[0, 0, 0, 0] for _ in range(24)], 0
    for l, c, h, east, north in pixels:
        if keep(l, c, h):
            seen += 1
            kept = slices[min(int(h / 15), 23)]
            for i, v in enumerate((worth(l, c, h), east, north, 1)):
                kept[i] += v
    if not seen:
        return 0, 0, 0
    best = max((n for n in range(24) if slices[n][3]), key=lambda n: slices[n][0] + 0.5 * (slices[n - 1][0] + slices[(n + 1) % 24][0]))
    _, east, north, count = slices[best]
    return math.degrees(math.atan2(north, east)) % 360, math.hypot(east, north) / count, seen


def oklch(r, g, b):
    """Lightness, chroma and hue, and the chroma toward the east and the north."""
    r, g, b = (v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in (r / 255, g / 255, b / 255))
    l = math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    m = math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    s = math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    east = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s
    north = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
    return 0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s, math.hypot(east, north), math.degrees(math.atan2(north, east)) % 360, east, north


def apart(a, b):
    return min(abs(a - b), 360 - abs(a - b))


def whole(hue):
    return math.floor(hue + 0.5)


def thousandth(strength):
    return math.floor(strength * 1000 + 0.5) / 1000


def take_along(web, pick, out):
    """The chapters that go into the app: {"place/series": {chapter: lines}}, with checksums. Everybody who gets the app downloads
    them, so they are as wide as a phone and WebP, and otherwise as they were published. The licenses allow that."""
    wanted = pick["inside"]
    if not FREE.fullmatch(pick["license"]):
        raise Trouble(f"{pick['id']}: {pick['license']} doesn't allow a copy in every app that somebody builds")
    where = f"{pick['place']}/{pick.get('at', pick['id'])}"
    listed = json.loads((out / "series" / f"{pick['id']}.json").read_text("utf-8"))
    taken, files = {}, {}
    for id in wanted["chapters"]:
        pages = next((c.get("pages") for c in listed["chapters"] if c["id"] == id), None)
        if not pages:
            raise Trouble(f"{pick['id']}: there is no chapter {id} to put into the app")
        lines = taken[id] = []
        for n, page in enumerate(pages, 1):
            address = urljoin(listed["base"], page.split(" ")[0])
            picture = opened(web.get(address).content, address)
            if picture.width > PHONE:
                picture = picture.resize((PHONE, round(picture.height * PHONE / picture.width)), Image.Resampling.LANCZOS)
            small = io.BytesIO()
            picture.save(small, "WEBP", quality=80, method=6)
            data, size, name = small.getvalue(), picture.size, f"{n:03}.webp"
            files[f"{where}/{id}/{name}"] = data
            lines.append(f"{name} {len(data)} {size[0]}x{size[1]} {hashlib.sha256(data).hexdigest()}")
    if index := wanted.get("index"):
        files[f"{pick['place']}/{index.rpartition('/')[2]}"] = json.dumps(web.json(index), ensure_ascii=False, separators=(",", ":")).encode()
    # Only now, so that a page that doesn't come leaves everything as it was.
    for name, data in files.items():
        (out / "inside" / name).parent.mkdir(parents=True, exist_ok=True)
        (out / "inside" / name).write_bytes(data)
    return {where: taken}


def weigh(web, chapters, weighed):
    """Some servers draw a page when it is asked for and don't say how big it is. A few of them, fetched whole, tell what the others are like."""
    silent = [address for c in chapters for address, line in c["pages"] if line.startswith("- ")]
    if len(weighed) >= min(len(silent), 12):
        return
    for address in silent[len(silent) // 24 :: max(1, len(silent) // 12)]:
        try:
            weighed[address] = len(web.get(address).content)
        except (Trouble, requests.RequestException):
            continue


def make(web, pick, out, again, report, before=None):
    """One series: its file, its cover, and its entry for the list. `before` is the entry of the last run."""
    id = pick["id"]
    if isinstance(web, Blind) and pick["how"].get("live"):
        report.append(f"- **{pick['title']}**: the app reads the site's own list")
        return without_notes(pick) | cover(web, pick, pick.get("cover") or {}, out, before)
    file, memory, looks = out / "series" / f"{id}.json", out / "seen" / f"{id}.json", out / "seen" / f"{id}.looks.json"
    old, seen, looked = (json.loads(f.read_text("utf-8")) if f.exists() and not again else {} for f in (file, memory, looks))
    known, parts, weighed, there = looked.get("known", {}), looked.get("parts", {}), looked.get("weighed", {}), len(json.loads(file.read_text("utf-8"))["chapters"]) if file.exists() else 0

    def remember(parts):
        """Everything that was looked at, also in chapters that are left out. A site with thousands of pages takes hours."""
        if not isinstance(web, Blind):
            memory.parent.mkdir(parents=True, exist_ok=True)
            memory.write_text(json.dumps(seen, indent=0, sort_keys=True), "utf-8")
            looks.write_text(json.dumps({"parts": parts, "known": known} | ({"weighed": weighed} if weighed else {}), ensure_ascii=False, indent=0, sort_keys=True), "utf-8")

    now = dict(parts)
    try:
        chapters = chapters_of(web, pick, old, seen, report, known, now)
        if not chapters:
            raise Trouble(f"{id}: no chapter is whole")
        if len(chapters) < there * 0.9:
            raise Trouble(f"{id}: only {len(chapters)} chapters, there were {there}. Look at the site before believing that")
    except BaseException:
        # Where the parts start is only believed when all of it is.
        remember(parts)
        raise
    weigh(web, chapters, weighed)
    remember(now)

    base = common([a for c in chapters for a, _ in c["pages"]] + [c["file"].split(" ")[0] for c in chapters if "file" in c])
    listed = []
    for c in chapters:
        entry = {k: c[k] for k in ("id", "title", "number", "date") if c.get(k)}
        if "file" in c:
            entry["file"] = c["file"].removeprefix(base)
        else:
            entry["pages"] = [f"{a.removeprefix(base)} {rest}".rstrip() for a, rest in c["pages"]]
        listed.append(entry)
    def addresses(base, chapters):
        return {c["id"]: [urljoin(base, page.split(" ")[0]) for page in c["pages"]] for c in chapters if c.get("pages")}

    was, now = addresses(old.get("base", ""), old.get("chapters", [])), addresses(base, listed)
    everywhere = {address for pages in now.values() for address in pages}
    for chapter in [c for c in was if c in now]:
        before_that, after = was[chapter], now[chapter]
        if after[0] != before_that[0]:
            report.append(f"- {id}: **{chapter} starts with another page now**. Whoever has the chapter before it can miss some")
        if lost := [address for address in before_that if address not in everywhere]:
            report.append(f"- {id}: **{chapter} has {len(lost)} pages less now**, such as {lost[0]}. Maybe their creator took them away")
        old_ones = [address for address in after if address in before_that]
        if old_ones != [address for address in before_that if address in after]:
            report.append(f"- {id}: **{chapter} has its pages in another order now**")
        # A phone that has saved the part takes what is new for its end.
        elif after[: len(old_ones)] != old_ones:
            report.append(f"- {id}: **{chapter} has new pages between the old ones**, such as {next(a for a in after if a not in before_that)}. They belong at the end")
    # Whoever has looked at every page knows how it ends.
    looked = all(rest for c in chapters for _, rest in c["pages"])
    endings = {"endings": pick["how"]["endings"]} if not looked and "endings" in pick["how"] else {}
    body = {"id": id, "base": base, "exact": bool(pick["how"].get("exact"))} | endings | {"chapters": listed}
    rev = hashlib.sha256(json.dumps(body, sort_keys=True).encode()).hexdigest()[:12]
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(json.dumps({"rev": rev} | body, ensure_ascii=False, separators=(",", ":")), "utf-8")

    entry = without_notes(pick)
    usual = sum(weighed.values()) // len(weighed) if weighed else 0
    def bytes_of(line, unknown=0):
        said = line.split(" ")[0]
        return int(said) if said.isdigit() else unknown if said else 0
    sizes = [bytes_of(c["file"].partition(" ")[2]) if "file" in c else sum(bytes_of(line, usual) for _, line in c["pages"]) for c in chapters]
    entry |= {"chapters": len(chapters), "rev": rev} | ({"bytes": sum(sizes)} if all(sizes) else {})
    dates = [c["date"] for c in chapters if re.fullmatch(r"\d{4}-\d\d-\d\d", c.get("date") or "")]
    if dates:
        entry["changed"] = max(dates)
    source = pick.get("cover") or {}
    if "url" not in source:
        source = source | {"url": chapters[0].get("cover") or (chapters[0]["pages"][source.get("page", 0)][0] if chapters[0]["pages"] else None)}
    whole = "ND" in pick["license"]
    blind = isinstance(web, Blind)
    draws = {"cover": lambda: cover(web, pick, source, out, before).get("cover")}
    if "scene" in pick:
        draws["scene"] = lambda: (before or {}).get("scene") if blind else art(web, pick["scene"], f"{id}-scene", out, whole, SCENE)
    for what, draw in draws.items():
        try:
            made = draw()
        except (Trouble, OSError, KeyError, zipfile.BadZipFile) as e:
            # The chapters are good without it, and a picture from the last time is still the right one.
            report.append(f"- {id}: no new {what}. {type(e).__name__}: {e}")
            made = (before or {}).get(what)
        if made:
            entry[what] = made
    # The scene melts into the page, so the page has its color.
    shown = next((entry[what]["file"] for what in ("scene", "cover") if "file" in entry.get(what, {})), None)
    if lamps := pick.get("light") or shown and light(Image.open(out / shown)):
        entry["light"] = {"rule": RULE} | dict(zip(("page", "pageStrength", "lamp", "lampStrength"), lamps))
    pages = sum(len(c["pages"]) for c in chapters)
    report.append(f"- **{pick['title']}**: {len(chapters)} chapters, {pages} pages, {sum(sizes) / 1e6:.0f} MB")
    return entry


def without_notes(pick):
    return {k: v for k, v in pick.items() if k not in ("how", "cover", "scene", "light", "inside", "note")}


def cover(web, pick, source, out, before=None):
    if not source.get("url"):
        return {}
    if isinstance(web, Blind):
        old = (before or {}).get("cover", {})
        # Not a cover inside a book: nobody should fetch all of a book for its cover.
        return {"cover": old} if "file" in old else {"cover": {"url": source["url"]}} if "#" not in source["url"] else {}
    return {"cover": art(web, source, pick["id"], out, keep_whole="ND" in pick["license"])}


def credits(picks):
    """Goes along with the pictures. The licenses ask for it."""
    rows = [f"| {p['title']} | {p['credit']} | [{p['license']}]({p['licenseUrl']}) | {p['statedAt']} |" for p in picks]
    return """# Whose pictures these are

The pictures here belong to the creators of the comics and not to Yomu, and Yomu's own license doesn't cover them. Each comic has its own.

What was changed: covers and large pictures are smaller than the originals and cut to shape, and only smaller where the license allows no changes (ND). The pages in `inside` are as wide as a phone. All of them were saved as WebP.

| Comic | Credit | License | Stated at |
| --- | --- | --- | --- |
""" + "\n".join(rows) + "\n"


def for_the_app(picks, taken):
    """What is in inside.json and still wanted there, and the names of its files."""
    free = [p for p in picks["series"] if "inside" in p and FREE.fullmatch(p["license"])]
    wanted = {f"{p['place']}/{p.get('at', p['id'])}": p["inside"]["chapters"] for p in free}
    taken = {place: some for place, chapters in taken.items() if (some := {id: lines for id, lines in chapters.items() if id in wanted.get(place, [])})}
    names = {f"{place}/{id}/{line.split(' ')[0]}" for place, chapters in taken.items() for id, lines in chapters.items() for line in lines}
    return taken, names | {f"{p['place']}/{p['inside']['index'].rpartition('/')[2]}" for p in free if p["inside"].get("index")}


def pack(out, app, picks):
    """What goes into the app itself: the list, the chapters' addresses, and pictures only of comics that everybody may pass on.
    The app fetches the other covers from where the newest list is."""
    out, app = out.resolve(), app.resolve()
    if out == app or out in app.parents or app in out.parents:
        return f"{app} is emptied first, so it can't be {out} or have to do with it"
    if app.exists() and any(app.iterdir()) and not (app / "list.json").exists():
        return f"{app} is emptied first, and there is something else in it"
    free = [p for p in picks["series"] if FREE.fullmatch(p["license"])]
    entries = {s["id"]: s for s in json.loads((out / "list.json").read_text("utf-8"))["series"]}
    # What the list wants inside and OUT doesn't have is a chapter to download, like all the others.
    taken, names = for_the_app(picks, json.loads((out / "inside.json").read_text("utf-8")) if (out / "inside.json").exists() else {})
    wanted = {"list.json"} | {f"inside/{name}" for name in names}
    wanted |= {f"series/{p['id']}.json" for p in picks["series"] if p["id"] in entries and not p["how"].get("live")}
    wanted |= {a["file"] for p in free if (e := entries.get(p["id"])) for a in (e.get("cover"), e.get("scene")) if a and "file" in a}
    if lost := sorted(name for name in wanted if not (out / name).exists()):
        return f"{out} doesn't have {', '.join(lost[:5])}" + (f" and {len(lost) - 5} more" if len(lost) > 5 else "")
    fresh = app.with_name(app.name + ".new")
    shutil.rmtree(fresh, ignore_errors=True)
    for name in sorted(wanted):
        (fresh / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(out / name, fresh / name)
    (fresh / "inside.json").write_text(json.dumps(taken, indent=1), "utf-8")
    (fresh / "CREDITS.md").write_text(credits([p for p in free if p["id"] in entries]), "utf-8")
    if app.exists():
        shutil.rmtree(app)
    fresh.rename(app)


def main():
    args = argparse.ArgumentParser()
    args.add_argument("out", type=pathlib.Path)
    args.add_argument("--only", nargs="*")
    args.add_argument("--again", action="store_true")
    args.add_argument("--blind", action="store_true")
    args.add_argument("--checked", type=pathlib.Path, help="with --blind: one page on each line, its address and its bytes")
    args.add_argument("--picks", type=pathlib.Path, default=HERE / "picks.json")
    args.add_argument("--pause", type=float, default=1.0)
    args.add_argument("--minutes", type=float, default=math.inf, help="after that, no more looks at pages that only lack their shape")
    args.add_argument("--app", type=pathlib.Path, help="only puts what may be in the app into this folder, from what is in OUT")
    args = args.parse_args()

    picks = json.loads(args.picks.read_text("utf-8"))
    if args.app:
        return pack(args.out, args.app, picks)
    args.out.mkdir(parents=True, exist_ok=True)
    path = args.out / "list.json"
    old = json.loads(path.read_text("utf-8")) if path.exists() else {"series": []}
    before = {s["id"]: s for s in old["series"]}
    inside = args.out / "inside.json"
    made, taken, reports, hosts = {}, json.loads(inside.read_text("utf-8")) if inside.exists() else {}, {}, {}
    signal.signal(signal.SIGTERM, lambda *_: STOP.set())

    def visit(place):
        web = Blind(args.checked.read_text("utf-8") if args.checked else "") if args.blind else Web(args.pause, args.minutes, hosts)
        for pick in picks["series"]:
            id = pick["id"]
            if pick["place"] != place or args.only and id not in args.only:
                continue
            report = reports[id] = []
            try:
                made[id] = make(web, pick, args.out, args.again, report, before.get(id))
                if "inside" in pick and not args.blind:
                    taken.update(take_along(web, pick, args.out))
            except Exception as e:
                # A site that is down or has been rebuilt doesn't take away what was there, and nothing from the other sites.
                report.append(f"- {id}: **not renewed**. {type(e).__name__}: {e}")
            print("\n".join(report[-20:]), flush=True)

    # All sites at the same time, and one page after the other at each.
    with concurrent.futures.ThreadPoolExecutor(32) as pool:
        list(pool.map(visit, dict.fromkeys(p["place"] for p in picks["series"])))
    series = [entry for p in picks["series"] if (entry := made.get(p["id"]) or before.get(p["id"]))]
    places = [p for p in picks["places"] if any(s["place"] == p["id"] for s in series)]
    new = {"format": FORMAT, "places": places, "series": series, "elsewhere": picks.get("elsewhere", [])}
    if {k: old.get(k) for k in new} != new:
        new["made"] = datetime.datetime.now(datetime.UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
        path.write_text(json.dumps(new, ensure_ascii=False, indent=1), "utf-8")
    # Not what isn't wanted inside any more, or may not be there any more.
    taken, named = for_the_app(picks, taken)
    for file in [f for f in (args.out / "inside").rglob("*") if f.is_file()]:
        if file.relative_to(args.out / "inside").as_posix() not in named:
            file.unlink()
    if taken or inside.exists():
        inside.write_text(json.dumps(taken, indent=1), "utf-8")
    (args.out / "CREDITS.md").write_text(credits([p for p in picks["series"] if any(s["id"] == p["id"] for s in series)]), "utf-8")
    used = {a.get("file") for s in series for a in (s.get("cover"), s.get("scene")) if a}
    for file in (args.out / "covers").glob("*.webp"):
        if f"covers/{file.name}" not in used:
            file.unlink()
    (args.out / "report.md").write_text("\n".join(line for p in picks["series"] for line in reports.get(p["id"], [])) + "\n", "utf-8")
    return 0 if series else 1


if __name__ == "__main__":
    sys.exit(main())
