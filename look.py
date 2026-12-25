"""A cover and a large picture for xkcd. Only for choosing, and gone afterwards."""
import json, pathlib, sys
HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE / "scripts/shelf"))
import make
from PIL import Image
OUT = HERE / "look"
web, said = make.Web(1.0), {}
for size in ("_2x", ""):
    source = {"url": f"https://imgs.xkcd.com/comics/the_sky{size}.png", "box": [0.003, 0.193, 0.997, 0.997]}
    try:
        data = web.get(source["url"]).content
        said["whole" + size] = make.opened(data, "x").size
        said["cover" + size] = c = make.art(web, source | {"focus": [0, 0.5]}, "xkcd", OUT, False)
        said["scene" + size] = s = make.art(web, source | {"focus": [0.35, 0.5]}, "xkcd-scene", OUT, False, make.SCENE)
        said["light" + size] = [make.light(Image.open(OUT / x["file"])) for x in (c, s)]
    except Exception as e: said["trouble" + size] = f"{type(e).__name__} {e}"
(OUT / "xkcd.txt").write_text(json.dumps(said, indent=1), "utf-8")
