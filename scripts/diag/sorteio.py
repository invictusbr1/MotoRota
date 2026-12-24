"""Bateria de rotas: sorteia viagens entre cidades e aponta as estranhas. sorteio.py gera N > rotas | sorteio.py confere PASTA"""
import collections, glob, json, math, os, random, sys
if sys.argv[1] == "gera":
    C = [l.strip().split(";") for l in open("app/src/main/assets/risco_cidades.csv", encoding="utf8") if l[0].isdigit()]
    C = [(c[1], c[2], int(c[8]), float(c[10]), float(c[11])) for c in C]; random.seed(41); W = [math.sqrt(c[2]) for c in C]; n = 0
    while n < int(sys.argv[2]):
        a, b = random.choices(C, W, k=2); d = math.hypot((a[4] - b[4]) * 102, (a[3] - b[3]) * 111)
        if not 12 < d < (120 if n % 2 else 420): continue
        print(f"{a[0]}-{a[1]}_{b[0]}-{b[1]}".replace(" ", "").replace("'", "") + f";{a[4]:.4f},{a[3]:.4f}|{b[4]:.4f},{b[3]:.4f}"); n += 1
    sys.exit()
D = sys.argv[2]; nomes = [l.split(";")[0] for l in open(sys.argv[3], encoding="utf8") if l.strip()]
def med(f):
    g = json.load(open(f))["features"][0]; p = g["properties"]; m = p["messages"]; h = m[0]; k = collections.Counter(); fora = None
    for r in m[1:]:
        d = dict(zip(h, r)); km = int(d["Distance"]) / 1000; t = dict(x.split("=", 1) for x in d["WayTags"].split() if "=" in x); w = t.get("highway", ""); k["km"] += km
        if w in ("residential", "living_street", "service", "unclassified"): k["rua"] += km
        if w == "track" or t.get("surface") in ("unpaved", "dirt", "ground", "gravel", "earth", "sand", "compacted", "fine_gravel"): k["terra"] += km
        if w in ("motorway", "trunk"):
            if fora is not None and .05 < fora < 6: k["saivolta"] += 1
            fora = 0
        elif fora is not None: fora += km
    c = g["geometry"]["coordinates"]; cum = [0]; cel = {}
    for a, b in zip(c, c[1:]): cum.append(cum[-1] + math.hypot((a[0] - b[0]) * 102000, (a[1] - b[1]) * 110540))
    for i, q in enumerate(c):  # passa de novo no mesmo ponto depois de mais de 1,5 km = laco
        z = (round(q[0] * 5000), round(q[1] * 5000))
        if z in cel and cum[i] - cel[z] > 1500: k["laco"] = max(k["laco"], (cum[i] - cel[z]) / 1000); k["onde"] = f"{q[1]:.4f},{q[0]:.4f}"
        cel.setdefault(z, cum[i])
    k["min"] = int(p["total-time"]) / 60; k["reta"] = math.hypot((c[0][0] - c[-1][0]) * 102, (c[0][1] - c[-1][1]) * 111); return k
tot = collections.Counter(); ruins = collections.defaultdict(list)
for n in nomes:
    R = {}
    for m in "012":
        f = f"{D}/{n}_{m}.json"
        if os.path.exists(f): R[m] = med(f)
        else: ruins["SEM ROTA"].append(f"{n} modo {m}")
    for m, x in R.items():
        tot["rotas"] += 1; tot["km"] += x["km"]; tot["saivolta"] += x["saivolta"]; e = f"{n} modo {m} ({x['km']:.0f} km)"; b = R.get("2")
        if x["laco"]: ruins["LACO"].append(f"{e} {x['laco']:.1f} km em {x['onde']}")
        if b and m != "2" and x["min"] > b["min"] * 1.4 + 10: ruins["MUITO MAIS LENTA que a Rapida"].append(f"{e} {x['min']:.0f} x {b['min']:.0f} min, {b['km']:.0f} km")
        if x["km"] > x["reta"] * 2.2 + 15: ruins["VOLTA GRANDE"].append(f"{e} em linha reta {x['reta']:.0f}")
        if x["terra"] > 2: ruins["TERRA"].append(f"{e} {x['terra']:.1f} km")
        if x["rua"] > 6 + x["km"] * .05: ruins["MUITA RUA"].append(f"{e} {x['rua']:.1f} km")
print("BUSCA TOTAL", dict(tot))
for k, v in ruins.items():
    print("BUSCA ##", k, len(v)); [print("BUSCA   ", x) for x in v[:28]]
