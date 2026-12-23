import urllib.request, re, os, math, subprocess, collections
def get(u, h={}): return urllib.request.urlopen(urllib.request.Request(u, headers={"User-Agent": "Mozilla/5.0", **h}), timeout=60).read()
for b in ("https://overturemaps-tiles-us-west-2-beta.s3.amazonaws.com/?list-type=2&delimiter=/", "https://overturemaps-tiles-us-west-2-beta.s3.us-west-2.amazonaws.com/?list-type=2&delimiter=/"):
    try: t = get(b).decode(); print("BUSCA lista", re.findall(r"<Prefix>([^<]+)", t)[-6:]); break
    except Exception as e: print("BUSCA lista", e)
try: print("BUSCA stac", get("https://labs.overturemaps.org/data/releases.json")[:300])
except Exception as e: print("BUSCA stac", e)
subprocess.run("pip install -q pmtiles mapbox-vector-tile", shell=True)
import mapbox_vector_tile as mvt, gzip
def tile(la, lo, z): n = 2 ** z; r = math.radians(la); return int((lo + 180) / 360 * n), int((1 - math.asinh(math.tan(r)) / math.pi) / 2 * n)
P = {"imbarie": (-22.6420, -43.2060), "caxias": (-22.7858, -43.3117), "xerem": (-22.5870, -43.3040)}
from pmtiles.reader import Reader
pref = [p.strip("/") for p in re.findall(r"<Prefix>([^<]+)", t)] if "t" in dir() else []
for rel in [p for p in pref if re.match(r"20\d\d-\d\d", p)][-2:][::-1]:
    u = f"https://overturemaps-tiles-us-west-2-beta.s3.amazonaws.com/{rel}/buildings.pmtiles"
    try:
        R = Reader(lambda o, l: get(u, {"Range": f"bytes={o}-{o+l-1}"})); h = R.header(); print("BUSCA", rel, {k: str(h[k]) for k in ("min_zoom", "max_zoom")}, "layers", [x["id"] for x in R.metadata().get("vector_layers", [])])
        for n, (la, lo) in P.items():
            z = h["max_zoom"]; x, y = tile(la, lo, z); d = R.get(z, x, y); d = gzip.decompress(d) if d[:2] == b"\x1f\x8b" else d; m = mvt.decode(d); print("BUSCA  ", n, z, len(d) // 1024, "KB", {k: len(v["features"]) for k, v in m.items()}, [f["properties"] for f in list(m.values())[0]["features"][:2]])
        print("BUSCA cors", urllib.request.urlopen(urllib.request.Request(u, headers={"Range": "bytes=0-10"})).headers.items()); break
    except Exception as e: print("BUSCA", rel, repr(e)[:200])
K = os.environ["TOMTOM_KEY"]
for n, (la, lo) in P.items():
    x, y = tile(la, lo, 15)
    m = mvt.decode(get(f"https://api.tomtom.com/traffic/map/4/tile/flow/relative/15/{x}/{y}.pbf?key={K}"))
    for k, v in m.items():
        print("BUSCA tt", n, k, len(v["features"]), collections.Counter(tuple(sorted((a, b) for a, b in f["properties"].items() if a != "traffic_level")) for f in v["features"]).most_common(6)); [print("BUSCA    ", f["properties"], str(f["geometry"])[:150]) for f in v["features"][:4]]
st = __import__("json").loads(get("https://tiles.openfreemap.org/planet")); T = st["tiles"][0]
for n, (la, lo) in P.items():
    x, y = tile(la, lo, 14); d = get(T.format(z=14, x=x, y=y)); d = gzip.decompress(d) if d[:2] == b"\x1f\x8b" else d; m = mvt.decode(d)
    print("BUSCA osm", n, {k: len(v["features"]) for k, v in m.items()}, collections.Counter(f["properties"].get("class") for f in m["transportation"]["features"]))
s = __import__("json").loads(get("https://tiles.openfreemap.org/styles/liberty"))
for l in s["layers"]:
    if re.match("road_|bridge_|tunnel_|highway-name|building", l["id"]): print("BUSCA camada", l["id"], l["type"], l.get("minzoom"), str(l["paint"].get("line-width"))[:140], str(l.get("filter"))[:160])
