"""Only for choosing, and gone afterwards. Looks at each site once: does its list read as expected, and which pictures could
be covers? The pictures go into look/ small and whole, notes.md has the address, the size and the license of each."""

import concurrent.futures
import io
import json
import pathlib
import re
import sys
import zipfile

HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
from PIL import Image

LOOK = HERE / "look"
picks = json.loads((HERE / "scripts/shelf/picks.json").read_text("utf-8"))["series"]
PEPPER = "https://www.peppercarrot.com/0_sources/"
WIKI = "https://scp-wiki.wikidot.com/"
SCP = [
    "art:forgotten-files-scp", "art:forgotten-files-scp-chapter2", "art:forgotten-files-scp-chapter3", "art:forgotten-files-scp-chapter-04",
    "insomnianemu-epitaph", "luvle-s-comic", "art:minus-a-seed-of-anew-eve-manga", "art:we-need-to-talk-about-055-comic-part-1",
    "art:we-need-to-talk-about-055-comic-pt-2", "art:not-human-comic", "art:lrotd-act1", "manga-prelude-restructure-foundations",
]
HOW_MANY = {"xkcd": 6, "turnoff-us": 16, "sandra-and-woo": 24, "bonkers-world": 10, "federated-learning": 10, "coded-resistance": 12, "theft": 24, "minifantasytheater": 40}


class Place:
    def __init__(self, name):
        self.web, self.name, self.notes, self.had = make.Web(1.0), name, [f"# {name}"], set()

    def say(self, text):
        self.notes.append(text)

    def keep(self, folder, name, url, data=None):
        if url in self.had:
            return
        self.had.add(url)
        try:
            data = data or self.web.get(url).content
            picture = Image.open(io.BytesIO(data))
            size, kind = picture.size, picture.format
            picture = picture.convert("RGB")
            picture.thumbnail((260, 520))
            (LOOK / folder).mkdir(parents=True, exist_ok=True)
            picture.save(LOOK / folder / f"{name}.webp", "WEBP", quality=60)
            self.say(f"- {folder}/{name}: {size[0]}x{size[1]} {kind} {len(data)} {url}")
        except Exception as e:
            self.say(f"- {folder}/{name}: **{type(e).__name__}** {e} {url}")

    def page(self, folder, url, most=40):
        """The pictures of one web page, in the order of the page."""
        try:
            html = self.web.text(url)
            found = list(dict.fromkeys(make.pictures(html, url)))
            self.say(f"\n{url}: {len(found)} pictures, {len(make.links(html, url))} links")
            for n, picture in enumerate(found[:most]):
                self.keep(folder, f"{len(self.had):03}", picture)
            return html
        except Exception as e:
            self.say(f"\n{url}: **{type(e).__name__}** {e}")
            return ""


def spread(things, most):
    if len(things) <= most:
        return list(enumerate(things))
    return [(i, things[i]) for i in dict.fromkeys(round(k * (len(things) - 1) / (most - 1)) for k in range(most))]


def series(place, pick):
    id, how = pick["id"], pick["how"]
    place.say(f"\n## {id}, {pick['license']}, {pick['credit']}")
    chapters = list(make.RECIPES[how["recipe"]](place.web, how, {}))
    pages = []
    for c in chapters:
        mine = c.get("pages", [])
        place.say(f"- {c['id']} | {c['title']} | {c.get('date')} | {len(mine)} pages {c.get('file', '')} {c.get('cover', '')}")
        pages += mine
    if (cover := pick.get("cover") or {}).get("url"):
        place.keep(id, "cover", cover["url"])
    files = [c["file"].split(" ")[0] for c in chapters if "file" in c]
    for file in files[:6]:
        with zipfile.ZipFile(io.BytesIO(place.web.get(file).content)) as book:
            names = sorted(n for n in book.namelist() if re.search(r"\.(jpe?g|png|gif|webp)$", n, re.I) and "__MACOSX" not in n)
            place.say(f"- {file}: {len(names)} pictures")
            for i, name in spread(names, 30 if len(files) == 1 else 8):
                place.keep(id, f"{files.index(file)}-{i:03}", f"{file}#{name}", book.read(name))
    starts = [c["pages"][0] for c in chapters if c.get("pages")] if len(chapters) < 40 else []
    for n, page in enumerate(starts):
        one(place, id, f"start-{n:02}", page)
    for i, page in spread(pages, HOW_MANY.get(id, 40)):
        one(place, id, f"{i:04}", page)


def one(place, id, name, page):
    try:
        if isinstance(page, tuple):
            guess, post, pattern = page
            if guess:
                try:
                    return place.keep(id, name, guess, place.web.get(guess).content)
                except make.Trouble:
                    place.say(f"- {id}/{name}: the guess {guess} is wrong")
            page = make.one_picture(place.web, post, pattern)
        place.keep(id, name, page() if callable(page) else page)
    except Exception as e:
        place.say(f"- {id}/{name}: **{type(e).__name__}** {e}")


def pepper(place):
    """Pictures without words: covers and pages of the episodes, and the artworks. All CC BY 4.0 by David Revoy."""
    for e in place.web.json(PEPPER + "episodes-v1.json"):
        pages = e.get("pages", {})
        place.say(f"- {e['name']}: {json.dumps(pages)[:300]}")
        if pages.get("cover") and re.match(r"ep\d+_", e["name"]):
            place.keep("pepper-covers", e["name"][:4], f"{PEPPER}{e['name']}/low-res/gfx-only/gfx_{pages['cover']}")
            middle = sorted((k for k in pages if k.isdigit()), key=int)
            for k in middle[1::3][:3]:
                place.keep("pepper-pages", f"{e['name'][:4]}-{k}", f"{PEPPER}{e['name']}/low-res/gfx-only/gfx_{pages[k]}")
    for folder in ["0ther/artworks/low-res/", "0ther/wallpapers/low-res/", "0ther/artworks/hi-res/"]:
        try:
            found = [a for a, _ in make.links(place.web.text(PEPPER + folder), PEPPER + folder) if re.search(r"\.(jpg|png)$", a)]
            place.say(f"\n{PEPPER}{folder}: {len(found)} pictures\n" + "\n".join(a.rpartition("/")[2] for a in found))
            if "low-res" in folder:
                for i, a in spread(found, 160):
                    place.keep("pepper-art", f"{folder.split('/')[1]}-{i:03}", a)
        except Exception as e:
            place.say(f"{folder}: **{type(e).__name__}** {e}")


def scp(place):
    for page in SCP:
        html = place.page("scp-" + page.removeprefix("art:"), WIKI + page, 14)
        words = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", html))
        at = words.find("Cite this page")
        place.say(f"{page}: {words[at:at + 1500] if at >= 0 else 'no license box'}")
        for a, text in make.links(html, WIKI + page):
            if re.search(r"forgotten|epitaph|13173|insomnia", a + text, re.I):
                place.say(f"  - {text[:60]} {a}")


def visit(name):
    place = Place(name)
    for pick in picks:
        if pick["place"] == name:
            try:
                series(place, pick)
            except Exception as e:
                place.say(f"**{pick['id']}: {type(e).__name__}** {e}")
            print(name, pick["id"], len(place.had), flush=True)
    try:
        if name == "peppercarrot":
            pepper(place)
        if name == "scp":
            scp(place)
        if name == "rice-boy":
            for page in ["", "vattu/", "rb/", "oot/", "3rdvoice/", "extra.php", "other.php"]:
                place.page("rice-site", "https://www.rice-boy.com/" + page, 12)
        if name == "sandraandwoo":
            place.page("gaia-site", "https://www.sandraandwoo.com/gaia/", 12)
            place.page("scarlet-site", "https://www.sandraandwoo.com/scarlet/", 12)
        if name == "twokinds":
            place.page("twokinds-site", "https://twokinds.keenspot.com/", 12)
    except Exception as e:
        place.say(f"**{type(e).__name__}** {e}")
    for site, rules in place.web.rules.items():
        place.say(f"\n{site}/robots.txt:\n```\n{str(rules)[:1500]}\n```")
    LOOK.mkdir(exist_ok=True)
    (LOOK / f"{name}.md").write_text("\n".join(place.notes) + "\n", "utf-8")


if __name__ == "__main__":
    names = sys.argv[1:] or [*dict.fromkeys(p["place"] for p in picks), "scp"]
    with concurrent.futures.ThreadPoolExecutor(32) as pool:
        list(pool.map(visit, names))
