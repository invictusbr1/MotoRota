import json, os, sys
from cidade import load, tally, MODO, dist, grid, near
D = sys.argv[1]; K=[]; Z=[]; L=[]
for r in open("riscos.txt"):
    t = r.strip().split(";")
    if t[0]=="K": K.append((float(t[1]),float(t[2]),float(t[3])))
    elif t[0]=="Z" and t[1]=="D": Z.append((float(t[2]),float(t[3]),float(t[4])*.6))
    elif t[0]=="L": L.append([tuple(map(float,q.split(","))) for q in t[3].split(" ")])
from collections import defaultdict
G = defaultdict(list)
for l in L:
    for k,v in grid(l,None).items(): G[k]+=v
def risk(p,cum):
    k=z=c=0
    for i in range(len(p)-1):
        m=((p[i][0]+p[i+1][0])/2,(p[i][1]+p[i+1][1])/2); d=cum[i+1]-cum[i]
        k+=d*any(dist(m,q)<q[2] for q in K); z+=d*any(dist(m,q)<q[2] for q in Z); c+=d*(near(G,m)[0]<35)
    return f"comunidade {k/1000:.1f} zona densa {z/1000:.1f} trecho perigoso {c/1000:.1f}"
for l in open("scripts/diag/rotas.txt"):
    n = l.split(";")[0].strip()
    if not n: continue
    print(f"\n## {n}")
    for m in range(3):
        for v in "IJKL":
            f = f"{D}/{v}/{n}_{m}.json"
            if not os.path.exists(f): print(MODO[m], v, "sem rota"); continue
            p, cum, c = load(f); t = int(json.load(open(f))["features"][0]["properties"]["total-time"]) // 60
            print(f"{MODO[m]:10} {v} {cum[-1]/1000:6.1f} km {t:4} min | {tally(cum, c)} | {risk(p,cum)}")
