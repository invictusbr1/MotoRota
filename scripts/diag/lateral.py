"""Vias percorridas perto da Reduc (motor offline) e o que o mapa e a TomTom tem ali."""
import json, os, sys, glob, urllib.request, urllib.parse
def tags(s): return dict(x.split("=", 1) for x in s.split() if "=" in x)
def trechos(f):
    p = json.load(open(f))["features"][0]["properties"]; m = p["messages"]; h = m[0]; out = []
    for r in m[1:]:
        d = dict(zip(h, r)); t = tags(d["WayTags"]); km = float(d["Distance"]) / 1000
        k = " ".join(t.get(x, "-") for x in ("highway", "maxspeed", "oneway"))
        if out and out[-1][0] == k: out[-1][1] += km
        else: out.append([k, km, int(d["Latitude"]) / 1e6, int(d["Longitude"]) / 1e6])
    return out
for f in sorted(glob.glob(sys.argv[1] + "/*.json")):
    g = json.load(open(f))["features"][0]; print(f"BUSCA == {f} {int(g['properties']['track-length'])/1000:.1f} km custo {g['properties']['cost']}")
    for k, km, la, lo in trechos(f):
        if -22.78 < la < -22.6 and km > 0.02: print(f"BUSCA   {la:.5f},{lo:.5f} {km:5.2f} km {k}")
if len(sys.argv) > 2:
    q = '[out:json][timeout:60];way(-22.745,-43.300,-22.690,-43.255)[highway~"motorway|trunk|primary"];out tags geom;'
    for srv in ("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter"):
        try:
            e = json.load(urllib.request.urlopen(urllib.request.Request(srv, urllib.parse.urlencode({"data": q}).encode(), {"User-Agent": "MotoRota-diag"}), timeout=90))["elements"]; break
        except Exception as x: print("BUSCA overpass", x); e = []
    for w in e:
        t = w["tags"]; a, b = w["geometry"][0], w["geometry"][-1]
        if b["lat"] > a["lat"]: print(f"BUSCA osm {w['id']} {t['highway']:14} max {t.get('maxspeed','-'):4} faixas {t.get('lanes','-')} {t.get('name','-')[:34]:34} {t.get('ref','-')} {a['lat']:.5f},{a['lon']:.5f} -> {b['lat']:.5f},{b['lon']:.5f}")
    K = os.environ.get("TOMTOM_KEY", "")
    for l in open("scripts/diag/rotas_lateral.txt"):
        n, c = l.strip().split(";"); (o1, a1), (o2, a2) = [x.split(",") for x in c.split("|")]
        for tr in ("true", "false"):
            r = json.load(urllib.request.urlopen(f"https://api.tomtom.com/routing/1/calculateRoute/{a1},{o1}:{a2},{o2}/json?key={K}&travelMode=motorcycle&routeType=fastest&traffic={tr}&instructionsType=text&language=pt-BR", timeout=30))["routes"][0]
            print("BUSCA tomtom", n, "transito", tr, r["summary"]["lengthInMeters"])
            for i in r["guidance"]["instructions"]: print("BUSCA   ", i["routeOffsetInMeters"], i["point"], i.get("maneuver"), i.get("message", "")[:110])
