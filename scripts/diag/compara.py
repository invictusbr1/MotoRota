"""Rotas antes x depois do mapa de risco: km, rua local, km em area de risco alto, km em rodovia com assaltos."""
import collections, glob, json, math, os, re, subprocess, sys
cel = {}
for l in subprocess.run([sys.executable, "scripts/diag/riscos.py"], capture_output=True, text=True).stdout.split("\n"):
    c = l.split(";")
    if c[0] == "C": cel[(math.floor(float(c[1]) / .01), math.floor(float(c[2]) / .01))] = 5 if c[3] == "1.0" else 4
def med(f):
    g = json.load(open(f))["features"][0]; m = g["properties"]["messages"]; h = m[0]; il, ia, idd, it = (h.index(x) for x in ("Longitude", "Latitude", "Distance", "WayTags"))
    k = collections.Counter(); path = g["geometry"]["coordinates"]
    for r in m[1:]:
        d = int(r[idd]) / 1000; t = r[it]; k["km"] += d
        tipo = re.search(r"highway=(\w+)", t); tipo = tipo[1] if tipo else "?"
        k["rod" if re.match("motorway|trunk", tipo) else "aven" if re.match("primary|secondary", tipo) else "rua"] += d
    for a, b in zip(path, path[1:]):
        dd = math.hypot((a[0]-b[0])*102.5, (a[1]-b[1])*111.3); n = int(dd / .3) + 1
        for i in range(n):
            v = cel.get((math.floor((a[1] + (b[1]-a[1])*(i+.5)/n) / .01), math.floor((a[0] + (b[0]-a[0])*(i+.5)/n) / .01)))
            if v: k[f"r{v}"] += dd / n
    k["h"] = int(g["properties"]["total-time"]) / 3600
    return k
for f in sorted(glob.glob("saida0/*.json")):
    n = os.path.basename(f)[:-5]; a = med(f)
    if not os.path.exists("saida/" + n + ".json"): print("BUSCA", n, "SEM ROTA NOVA"); continue
    b = med("saida/" + n + ".json")
    print("BUSCA", f"{n:30}", " | ".join(f"{c} {a[c]:.1f}->{b[c]:.1f}" for c in ("km", "h", "rod", "aven", "rua", "r5", "r4")), "" if all(abs(a[c]-b[c]) < .3 for c in ("km", "r5")) else "  <-- mudou")
