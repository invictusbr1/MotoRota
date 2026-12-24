import glob, json, sys, collections
for f in sorted(glob.glob(sys.argv[1] + "/*.json")):
    g = json.load(open(f))["features"][0]; p = g["properties"]; m = p["messages"]; h = m[0]; out = []; k = collections.Counter()
    for r in m[1:]:
        d = dict(zip(h, r)); t = dict(x.split("=", 1) for x in d["WayTags"].split() if "=" in x); w = t.get("highway", "?") + " " + t.get("maxspeed", ""); km = int(d["Distance"]) / 1000; k[w] += km
        if not out or out[-1][0] != w: out.append([w, 0, d["Latitude"], d["Longitude"]])
        out[-1][1] += km
    print("BUSCA nomes", f, round(int(p["track-length"]) / 1000), "km", round(int(p["total-time"]) / 60), "min", {a: round(b) for a, b in k.most_common(9)})
    c = g["geometry"]["coordinates"]; n = len(c); print("BUSCA nomes   por", [f"{c[i][1]:.3f},{c[i][0]:.3f}" for i in range(0, n, max(1, n // 16))])
