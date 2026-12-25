"""Only for choosing, and gone afterwards: covers, large pictures and lights as the app would get them."""
import json, pathlib, sys
from concurrent.futures import ThreadPoolExecutor
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "try"))
import make
from PIL import Image
picks = json.loads((HERE / "try/picks.json").read_text("utf-8"))["series"]
OUT = HERE / "look"; OUT.mkdir(exist_ok=True)
def visit(place):
    web, notes = make.Web(1.0), {}
    for pick in [p for p in picks if p["place"] == place]:
        for what, room in (("cover", (480, 720)), ("scene", make.SCENE)):
            if what in pick:
                try:
                    made = make.art(web, pick[what], f"{pick['id']}-{what}", OUT, "ND" in pick["license"], room)
                    notes[f"{pick['id']}-{what}"] = made | {"light": make.light(Image.open(OUT / made["file"]))}
                except Exception as e: notes[f"{pick['id']}-{what}"] = f"{type(e).__name__} {e}"
    return notes
with ThreadPoolExecutor(16) as pool:
    all = {k: v for n in pool.map(visit, dict.fromkeys(p["place"] for p in picks)) for k, v in n.items()}
(OUT / "made.json").write_text(json.dumps(all, indent=1), "utf-8")
