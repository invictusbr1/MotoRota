"""Quanto de cada rota e rua local, e o que a troca pela TomTom faz com isso."""
import json, math, os, re, sys, time, urllib.request, urllib.error, collections
KEY = os.environ.get("TOMTOM_KEY", ""); D = sys.argv[1]; MODO = ["Segura", "Desempenho", "Rapida"]
def dist(p, q):
    return 6371000 * math.hypot(math.radians(q[1]-p[1]) * math.cos(math.radians((p[0]+q[0])/2)), math.radians(q[0]-p[0]))
def cls(t):
    m = re.search(r"highway=(\w+)", t); h = m.group(1).replace("_link", "") if m else "?"
    return {"motorway": "rodovia", "trunk": "rodovia", "primary": "avenida", "secondary": "avenida", "tertiary": "coletora"}.get(h, "rua")
def load(f):
    F = json.load(open(f))["features"][0]; pts = [(c[1], c[0]) for c in F["geometry"]["coordinates"]]
    ms = F["properties"]["messages"]; h = ms[0]; iD, iT = h.index("Distance"), h.index("WayTags")
    segs = []; s = 0
    for m in ms[1:]: s += int(m[iD]); segs.append((s, cls(m[iT])))
    cum = [0]
    for a, b in zip(pts, pts[1:]): cum.append(cum[-1] + dist(a, b))
    k = cum[-1] / max(s, 1); out = []; j = 0
    for i in range(1, len(pts)):
        mid = (cum[i-1] + cum[i]) / 2
        while j < len(segs) - 1 and segs[j][0] * k < mid: j += 1
        out.append(segs[j][1])
    return pts, cum, out
def tt(locs, extra=""):
    u = f"https://api.tomtom.com/routing/1/calculateRoute/{locs}/json?key={KEY}&travelMode=car&routeType=fastest&sectionType=speedLimit&sectionType=motorway&sectionType=urban{extra}"
    time.sleep(1.2)
    try: r = json.load(urllib.request.urlopen(u, timeout=40))["routes"][0]
    except urllib.error.HTTPError as e: print("   TomTom HTTP", e.code, e.read()[:200].decode("utf8", "replace").replace(KEY, "***")); return None
    pts = [(p["latitude"], p["longitude"]) for l in r["legs"] for p in l["points"]]
    cum = [0]
    for a, b in zip(pts, pts[1:]): cum.append(cum[-1] + dist(a, b))
    lim = [None] * (len(pts) - 1); mw = [False] * (len(pts) - 1); urb = [False] * (len(pts) - 1)
    for s in r.get("sections", []):
        for i in range(s["startPointIndex"], min(s["endPointIndex"], len(pts) - 1)):
            if s["sectionType"] == "SPEED_LIMIT": lim[i] = s.get("maxSpeedLimitInKmh")
            elif s["sectionType"] == "MOTORWAY": mw[i] = True
            elif s["sectionType"] == "URBAN": urb[i] = True
    return pts, cum, ["mw" if m else "sem" if l is None else "<=40" if l <= 40 else "50" if l <= 50 else "60+" for l, m in zip(lim, mw)], urb
def grid(pts, cum):
    g = collections.defaultdict(list)
    for i in range(1, len(pts)):
        n = max(1, int(dist(pts[i-1], pts[i]) / 20))
        for k in range(n + 1):
            p = tuple(pts[i-1][x] + (pts[i][x] - pts[i-1][x]) * k / n for x in (0, 1)); g[(int(p[0]*1000), int(p[1]*1000))].append((p, i-1))
    return g
def near(g, p):
    b = (1e9, -1); a, o = int(p[0]*1000), int(p[1]*1000)
    for x in (-1, 0, 1):
        for y in (-1, 0, 1):
            for q, i in g.get((a+x, o+y), ()):
                d = dist(p, q)
                if d < b[0]: b = (d, i)
    return b
def tally(cum, c, only=None):
    t = collections.Counter()
    for i, k in enumerate(c):
        if only is None or only[i]: t[k] += cum[i+1] - cum[i]
    return "  ".join(f"{k} {v/1000:.1f}" for k, v in t.most_common())
conf = collections.Counter()
if __name__ == "__main__":
  for line in open("scripts/diag/rotas.txt"):
      if not line.strip(): continue
      n, ll = line.strip().split(";"); A, B = [tuple(map(float, x.split(",")))[::-1] for x in ll.split("|")]
      print(f"\n######## {n}")
      direct = tt(f"{A[0]},{A[1]}:{B[0]},{B[1]}", "&traffic=false")
      for m in range(3):
          f = f"{D}/{n}_{m}.json"
          if not os.path.exists(f): print(MODO[m], "sem rota"); continue
          pts, cum, c = load(f); g = grid(pts, cum)
          print(f"{MODO[m]:10} offline {cum[-1]/1000:6.1f} km | {tally(cum, c)}")
          i = 0
          while m < 3 and i < len(c):
              j = i
              while j < len(c) and c[j] in ("rua", "coletora"): j += 1
              if j > i and cum[j] - cum[i] > 1000: print(f"      rua {cum[i]/1000:.1f}-{cum[j]/1000:.1f} km: {pts[i][0]:.4f},{pts[i][1]:.4f} -> {pts[j][0]:.4f},{pts[j][1]:.4f}")
              i = j + 1
          gu = []; nx = 30000
          for i in range(len(pts)):
              if cum[i] >= nx and cum[-1] - cum[i] > 10000: gu.append(pts[i]); nx = cum[i] + 30000
          cand = [("direto", direct)]
          if gu:
              fmt = lambda G: ":".join([f"{A[0]},{A[1]}"] + G + [f"{B[0]},{B[1]}"])
              cand.append(("guiado", tt(fmt([f"{p[0]:.6f},{p[1]:.6f}" for p in gu]), "&traffic=true")))
          for nome, r in cand:
              if not r: continue
              tp, tc, tk, ub = r; nn = [near(g, tuple((tp[i][x]+tp[i+1][x])/2 for x in (0, 1))) for i in range(len(tk))]
              off = [d[0] > 60 for d in nn]; g2 = grid(tp, tc)
              boff = [near(g2, tuple((pts[i][x]+pts[i+1][x])/2 for x in (0, 1)))[0] > 60 for i in range(len(c))]
              ruaT = sum(tc[i+1]-tc[i] for i in range(len(tk)) if off[i] and tk[i] in ("sem", "<=40"))
              ruaO = sum(cum[i+1]-cum[i] for i in range(len(c)) if boff[i] and c[i] in ("rua", "coletora"))
              print(f"      trava: rua nova {ruaT:.0f} m x rua trocada {ruaO:.0f} m -> {'RECUSA' if ruaT > ruaO + 500 else 'aceita'}")
              if m == 1 and nome == "direto":
                  for i, k in enumerate(tk):
                      if nn[i][0] < 12: conf[(c[nn[i][1]], k)] += tc[i+1] - tc[i]
              print(f"   {nome:8} {tc[-1]/1000:6.1f} km | fora do offline: {tally(tc, tk, off) or '-'}  || trecho offline trocado: {tally(cum, c, boff) or '-'}")
  print("\n== mesma via: classe no mapa offline x limite TomTom (km) ==")
  for (a, b), v in sorted(conf.items()): print(f"{a:9} {b:5} {v/1000:.1f}")
