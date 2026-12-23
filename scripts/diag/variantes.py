"""Compara perfis: python3 variantes.py v0 v1 ... (pastas com as rotas de cada perfil)"""
import glob, json, os, sys
def med(f):
    p = json.load(open(f))["features"][0]["properties"]; m = p["messages"]; h = m[0]; a = [0.0] * 6; a[1] = int(p["total-time"]) / 60
    for r in m[1:]:
        d = dict(zip(h, r)); km = int(d["Distance"]) / 1000; t = dict(x.split("=", 1) for x in d["WayTags"].split() if "=" in x); w = t.get("highway", ""); a[0] += km
        if w in ("residential", "living_street", "service", "unclassified", "tertiary"): a[2] += km
        if int(t.get("estimated_town_class", 0)) >= 2: a[4] += km
        if w[:5] in ("motor", "trunk"): a[5] += km
    a[3] = len([x for x in p["voicehints"] if x[1] in (2, 4, 5, 7)]); return a
V = sys.argv[1:]; tot = {(v, m): [0] * 6 for v in V for m in "012"}
print("BUSCA km / min / km rua / curvas / km cidade / km rodovia")
for f in sorted(glob.glob(V[0] + "/*.json")):
    n = os.path.basename(f)[:-5]; L = []
    for v in V:
        g = f"{v}/{n}.json"
        if not os.path.exists(g): L.append("--"); continue
        x = med(g); tot[v, n[-1]] = [a + b for a, b in zip(tot[v, n[-1]], x)]; L.append("%.0f/%.0f/%.1f/%d/%.0f/%.0f" % tuple(x))
    if len(set(L)) > 1: print(f"BUSCA {n:27}", " | ".join(L))
for (v, m), x in sorted(tot.items(), key=lambda z: z[0][::-1]): print("BUSCA TOTAL modo", m, v, "%.0f/%.0f/%.1f/%d/%.0f/%.0f" % tuple(x))
