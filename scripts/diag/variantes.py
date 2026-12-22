import json, os, sys
from cidade import load, tally, MODO
D = sys.argv[1]
for l in open("scripts/diag/rotas.txt"):
    n = l.split(";")[0].strip()
    if not n: continue
    print(f"\n## {n}")
    for m in range(3):
        for v in "ABC":
            f = f"{D}/{v}/{n}_{m}.json"
            if not os.path.exists(f): print(MODO[m], v, "sem rota"); continue
            p, cum, c = load(f); t = int(json.load(open(f))["features"][0]["properties"]["total-time"]) // 60
            print(f"{MODO[m]:10} {v} {cum[-1]/1000:6.1f} km {t:4} min | {tally(cum, c)}")
