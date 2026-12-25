"""Only for choosing, and gone afterwards: what didn't fit the rules the first time."""
import json, pathlib, re, sys
sys.path.insert(0, str(pathlib.Path(__file__).parent / "scripts/shelf"))
import make
from concurrent.futures import ThreadPoolExecutor
picks = {p["id"]: p for p in json.loads((pathlib.Path(__file__).parent / "scripts/shelf/picks.json").read_text("utf-8"))["series"]}
LOOK = pathlib.Path(__file__).parent / "look"
LOOK.mkdir(exist_ok=True)

def sandra(web, say):
    how = picks["scarlet"]["how"]; seen = set()
    for n in range(1, 60):
        index = how["index"].format(n=n); found = [a for a, _ in make.links(web.text(index), index) if "/scarlet/comic/" in a]
        if not set(found) - seen: break
        for a in found:
            if a not in seen and not re.fullmatch(how["post"], a): say(f"scarlet index {n}: no match {a}")
        seen |= set(found)
    say(f"scarlet: {len(seen)} posts")
    for post in ["cover", "the-machine-of-eternal-summer-001", "the-machine-of-eternal-summer-015", "a-sky-full-of-stars-036", "a-sky-full-of-stars-072", "a-sky-full-of-stars-083", "a-sky-full-of-stars-cover", "machine-girl-071", "wunderkind-009"]:
        url = f"https://www.sandraandwoo.com/scarlet/comic/{post}/"
        try: say(f"{url}\n  " + "\n  ".join(p for p in make.pictures(web.text(url), url)))
        except make.Trouble as e: say(str(e))
    how = picks["sandra-and-woo"]["how"]
    links = make.links(web.text(how["index"]), how["index"])
    for a, words in links:
        if re.search(r"/20\d\d/", a) and not re.fullmatch(how["post"], a): say(f"sandra: no match {a} {words}")
    say("sandra last: " + " ".join(a for a, _ in links if re.fullmatch(how["post"], a))[:600])

def archive(web, say):
    for item in picks["wolfs-head"]["how"]["items"]:
        d = web.json(f"https://archive.org/metadata/{item}"); m = d.get("metadata", {})
        say(f"{item}: license {m.get('licenseurl')} | rights {m.get('rights')} | {m.get('title')} | {m.get('creator')} | {m.get('date')} | " + ", ".join(f"{f['name']} {f.get('size')}" for f in d.get("files", []) if f["name"].lower().endswith((".cbz", ".pdf", ".zip"))))
        if not m.get("licenseurl"): say("   " + re.sub(r"\s+", " ", str(m.get("description")))[:900])

def run(name, job):
    web, notes = make.Web(1.0), []
    try: job(web, notes.append)
    except Exception as e: notes.append(f"**{type(e).__name__}** {e}")
    (LOOK / f"second-{name}.md").write_text("\n".join(notes) + "\n", "utf-8")

with ThreadPoolExecutor(4) as pool: list(pool.map(lambda j: run(*j), [("sandra", sandra), ("archive", archive)]))
