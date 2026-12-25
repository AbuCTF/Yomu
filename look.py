"""Pictures, lights and the chapters inside the app for the comics that the list has now. The run that looks at every page takes hours, so this comes before it."""
import json, pathlib, shutil, sys
from concurrent.futures import ThreadPoolExecutor
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
from PIL import Image
picks = json.loads((HERE / "scripts/shelf/picks.json").read_text("utf-8"))
OUT = HERE / "first" # goes on from the last time: only the two episodes that are new
old = json.loads((OUT / "list.json").read_text("utf-8"))
before, notes = {s["id"]: s for s in old["series"]}, []
def visit(place):
    web, taken = make.Web(1.0), {}
    for pick in [p for p in picks["series"] if p["place"] == place and p["id"] == "peppercarrot"]:
        id, whole = pick["id"], "ND" in pick["license"]
        entry = before[id] = make.without_notes(pick) | {k: before[id][k] for k in ("chapters", "rev", "bytes", "changed") if k in before[id]}
        try:
            entry["cover"] = make.art(web, pick["cover"], id, OUT, whole)
            if "scene" in pick: entry["scene"] = make.art(web, pick["scene"], f"{id}-scene", OUT, whole, make.SCENE)
            lamps = pick.get("light") or make.light(Image.open(OUT / entry["cover"]["file"]))
            entry["light"] = {"rule": make.RULE} | dict(zip(("page", "pageStrength", "lamp", "lampStrength"), lamps))
            if "inside" in pick:
                file = OUT / "series" / f"{id}.json"
                if True:
                    chapters = [c for c in make.pepper_and_carrot(web, pick["how"], {}) if c["id"] in pick["inside"]["chapters"]]
                    file.write_text(json.dumps({"base": "", "chapters": [{"id": c["id"], "pages": c["pages"]} for c in chapters]}), "utf-8")
                taken |= make.take_along(web, pick, OUT)
        except Exception as e: notes.append(f"{id}: {type(e).__name__} {e}")
    return taken
with ThreadPoolExecutor(16) as pool:
    taken = json.loads((OUT / "inside.json").read_text("utf-8")) | {k: v for t in pool.map(visit, dict.fromkeys(p["place"] for p in picks["series"])) for k, v in t.items()}
old["series"] = [before[p["id"]] for p in picks["series"] if p["id"] in before]
(OUT / "list.json").write_text(json.dumps(old, ensure_ascii=False, indent=1), "utf-8")
(OUT / "CREDITS.md").write_text(make.credits([p for p in picks["series"] if p["id"] in before]), "utf-8")
(OUT / "inside.json").write_text(json.dumps(taken, indent=1), "utf-8")
(OUT / "notes.txt").write_text("\n".join(notes) + "\n", "utf-8")
