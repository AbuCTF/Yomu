"""Strips that could be the cover of xkcd, small, and how big a page of Wolf's Head is. Only for choosing, and gone afterwards."""
import json, pathlib, sys
from concurrent.futures import ThreadPoolExecutor
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
OUT = HERE / "look"
OUT.mkdir(exist_ok=True)
STRIPS = "depth_perception.png the_sky.png bee_orchid.png stingray_nebula.png exoplanets.png a_bunch_of_rocks.png wings.png lanes.png kite.jpg sunrise.jpg pale_blue_dot.png angular_size.png water_balloons.png sky_color.png ferret.jpg chess_photo.png".split()
def strips():
    web = make.Web(1.0)
    for name in STRIPS:
        try:
            picture = make.opened(web.get("https://imgs.xkcd.com/comics/" + name).content, name)
            picture.thumbnail((370, 1200))
            picture.save(OUT / (name.rpartition(".")[0] + ".webp"), "WEBP", quality=70)
        except Exception as e: print(name, type(e).__name__, e, flush=True)
def sizes():
    web, lines = make.Web(1.0), []
    file = json.loads((HERE / "series/wolfs-head.json").read_text("utf-8"))
    pages = [p for c in file["chapters"] for p in c["pages"]]
    for n in range(12, len(pages), 53):
        try: lines.append(f"{n} {len(web.get(file['base'] + pages[n].split()[0]).content)}")
        except Exception as e: lines.append(f"{n} {type(e).__name__} {e}")
    (OUT / "wolf.txt").write_text("\n".join(lines) + "\n", "utf-8")
with ThreadPoolExecutor(2) as pool: [f.result() for f in [pool.submit(strips), pool.submit(sizes)]]
