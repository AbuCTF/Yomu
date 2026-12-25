"""A large picture for xkcd. Only for choosing, and gone afterwards."""
import json, pathlib, sys
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
from PIL import Image
OUT = HERE / "look"
web = make.Web(1.0)
pick = next(p for p in json.loads((HERE / "scripts/shelf/picks.json").read_text("utf-8"))["series"] if p["id"] == "xkcd")
said = {"cover": make.art(web, pick["cover"], "xkcd", OUT, False), "scene": make.art(web, pick["scene"], "xkcd-scene", OUT, False, make.SCENE)}
said["light"] = {"rule": make.RULE} | dict(zip(("page", "pageStrength", "lamp", "lampStrength"), make.light(Image.open(OUT / said["scene"]["file"]))))
(OUT / "xkcd.txt").write_text(json.dumps(said, indent=1), "utf-8")
