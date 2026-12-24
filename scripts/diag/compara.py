import glob, json, os, sys
def m(f):
    if not os.path.exists(f): return None
    g = json.load(open(f))["features"][0]; p = g["properties"]; h = p["messages"][0]; lento = rod = rua = 0
    for r in p["messages"][1:]:
        d = dict(zip(h, r)); t = dict(x.split("=", 1) for x in d["WayTags"].split() if "=" in x); km = int(d["Distance"]) / 1000; w = t.get("highway", "")
        if w in ("trunk", "primary") and t.get("maxspeed") in ("30", "40", "50", "60"): lento += km
        if w == "motorway" or w == "trunk" and t.get("maxspeed") not in ("30", "40", "50", "60"): rod += km
        if w in ("residential", "living_street", "unclassified", "tertiary", "service"): rua += km
    return (round(int(p["track-length"]) / 1000), round(int(p["total-time"]) / 60), round(lento), round(rod), round(rua, 1), int(p["cost"]) // 1000)
A = sys.argv[1:]
for f in sorted(glob.glob(A[0] + "/*.json")):
    n = os.path.basename(f); v = [m(f"{a}/{n}") for a in A]
    if n[:3] in ("cf_", "rio") or any(x is None or abs(x[0] - v[0][0]) > 1 or abs(x[1] - v[0][1]) > 2 for x in v): print("BUSCA cmp", n[:-5], " | ".join(str(x) for x in v))
print("BUSCA cmp (km, min, km em via lenta, km rodovia livre, km rua, custo)")
