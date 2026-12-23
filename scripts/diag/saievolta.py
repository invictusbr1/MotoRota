"""Quantas vezes cada rota sai da rodovia e volta para ela em menos de 6 km (pista lateral, alca a toa). uso: antes depois"""
import glob, json, os, sys
def conta(f):
    m = json.load(open(f))["features"][0]["properties"]["messages"]; h = m[0]; il, ia, idd, it = (h.index(x) for x in ("Longitude", "Latitude", "Distance", "WayTags"))
    fora = None; onde = None; out = []; km = rod = 0
    for r in m[1:]:
        d = int(r[idd]) / 1000; km += d
        if "highway=motorway " in r[it] + " " or "highway=trunk " in r[it] + " ":
            rod += d
            if fora is not None and 0.05 < fora < 6: out.append((round(fora, 1), onde))
            fora = 0
        elif fora is not None:
            if fora == 0: onde = f"{int(r[ia])/1e6:.4f},{int(r[il])/1e6:.4f}"
            fora += d
    p = json.load(open(f))["features"][0]["properties"]; global rua
    rua = sum(int(r[idd]) for r in m[1:] if any(x in r[it] for x in ("=residential", "=living_street", "=service", "=unclassified", "=tertiary"))) / 1000
    rua = f"{rua:.1f} km rua, {len([h for h in p['voicehints'] if h[1] in (2, 4, 5, 7)])} curvas"
    return km, rod, out, int(json.load(open(f))["features"][0]["properties"]["total-time"]) / 60
for f in sorted(glob.glob(sys.argv[1] + "/*.json")):
    g = f.replace(sys.argv[1], sys.argv[2], 1)
    if not os.path.exists(g): print("BUSCA", f, "SEM ROTA NOVA"); continue
    a = conta(f); ra = rua; b = conta(g); sa, sb = set(x[1] for x in a[2]), set(x[1] for x in b[2])
    print(f"BUSCA {os.path.basename(f)[:-5]:28} km {a[0]:.1f}->{b[0]:.1f} | min {a[3]:.0f}->{b[3]:.0f} | {ra} -> {rua} | rodovia {a[1]:.1f}->{b[1]:.1f} | sai e volta {len(a[2])}->{len(b[2])} | sumiu {[x for x in a[2] if x[1] not in sb][:6]} | novo {[x for x in b[2] if x[1] not in sa][:6]}")
