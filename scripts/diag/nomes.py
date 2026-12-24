import glob, json, sys
for f in sorted(glob.glob(sys.argv[1] + "/*.json")):
    g = json.load(open(f))["features"][0]; p = g["properties"]; m = p["messages"]; h = m[0]; bl = []; tot = 0
    for r in m[1:]:
        d = dict(zip(h, r)); km = int(d["Distance"]) / 1000; c = float(d["CostPerKm"]) * km / 1000; tot += c
        w = next((x.split("=")[1] for x in d["WayTags"].split() if x.startswith("highway=")), "?")[:6]
        if not bl or bl[-1][0] >= 6: bl.append([0, 0, d["Latitude"], d["Longitude"], {}])
        b = bl[-1]; b[0] += km; b[1] += c; b[4][w] = b[4].get(w, 0) + km
    print("BUSCA nomes", f, round(int(p["track-length"]) / 1000), "km", round(int(p["total-time"]) / 60), "min custo", p.get("cost"), "soma", round(tot, 1))
    if f.endswith("_0.json"):
        for b in bl: print(f"BUSCA nomes   {int(b[2])/1e6:.3f},{int(b[3])/1e6:.3f} {b[0]:.1f} km custo/km {b[1]/b[0]:.2f} {max(b[4], key=b[4].get)}")
