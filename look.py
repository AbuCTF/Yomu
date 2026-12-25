"""Only for choosing, and gone afterwards: the covers and scenes as the app would get them, and what is still open."""
import io, json, pathlib, re, sys
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
from PIL import Image
from concurrent.futures import ThreadPoolExecutor
picks = json.loads((HERE / "scripts/shelf/picks.json").read_text("utf-8"))["series"]
OUT = HERE / "look"; OUT.mkdir(exist_ok=True)
W = "https://www.sandraandwoo.com/scarlet/wp-content/uploads/"
A = "https://www.peppercarrot.com/0_sources/0ther/"
MORE = {
    "sandraandwoo": {"scarlet-1": W + "2024/01/2024-02-05-cover.jpg", "scarlet-3": W + "2025/07/2025-07-10-machine-girl-cover.jpg", "scarlet-4": W + "2026/08/2026-08-21-wunderkind-cover.jpg"},
    "peppercarrot": {"pepper-b": A + "wallpapers/low-res/2016-12-04_First-cover_by-David-Revoy.jpg"},
}
def visit(place):
    web, notes = make.Web(1.0), []
    for pick in [p for p in picks if p["place"] == place]:
        whole = "ND" in pick["license"]
        for what, room in (("cover", (480, 720)), ("scene", (1600, 1600))):
            if what in pick:
                try: a = make.art(web, pick[what], f"{pick['id']}-{what}", OUT, whole, room); notes.append(f"{pick['id']} {what} {a}")
                except Exception as e: notes.append(f"{pick['id']} {what} **{type(e).__name__}** {e}")
    for name, url in MORE.get(place, {}).items():
        try: notes.append(f"{name} {make.art(web, {'url': url}, name, OUT, True, (900, 900))}")
        except Exception as e: notes.append(f"{name} **{type(e).__name__}** {e}")
    if place == "archive":
        try:
            found = web.json("https://archive.org/advancedsearch.php?q=creator%3A%22Von+Allan%22&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=licenseurl&fl%5B%5D=date&rows=200&output=json")
            notes += [json.dumps(d) for d in found["response"]["docs"]]
            for item in ("wolfs-head-issue-001-by-von-allan_202411", "wolfs-head-012-by-von-allan"):
                m = web.json(f"https://iiif.archive.org/iiif/{item}/manifest.json")
                pages = [c["items"][0]["items"][0]["body"]["id"] for c in m["items"]]
                notes.append(f"{item}: {len(pages)} pages, {m['items'][0]['width']}x{m['items'][0]['height']}, {pages[0]}")
                for i in list(range(0, len(pages), max(1, len(pages) // 9)))[:10]:
                    im = Image.open(io.BytesIO(web.get(re.sub(r"/full/[^/]+/0/", "/full/700,/0/", pages[i])).content)).convert("RGB")
                    im.save(OUT / f"{item[11:20]}-{i:02}.webp", "WEBP", quality=70)
        except Exception as e: notes.append(f"**{type(e).__name__}** {e}")
    (OUT / f"third-{place}.md").write_text("\n".join(notes) + "\n", "utf-8")
with ThreadPoolExecutor(16) as pool: list(pool.map(visit, dict.fromkeys(p["place"] for p in picks)))
