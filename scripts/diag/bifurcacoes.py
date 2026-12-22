"""Manobras do motor com as outras pistas de cada cruzamento e quantas entradas do mesmo lado passam antes."""
import glob, json, math, sys
NOME = {1: "reto", 2: "esq", 3: "leve esq", 4: "fech esq", 5: "dir", 6: "leve dir", 7: "fech dir", 8: "fica esq", 9: "fica dir", 10: "retorno", 11: "retorno", 13: "rotat", 14: "rotat", 17: "saida esq", 18: "saida dir"}
def d(a, b):
    k = math.cos(math.radians(a[1])) * 111320
    return math.hypot((a[0] - b[0]) * k, (a[1] - b[1]) * 110540)
for f in sorted(glob.glob(sys.argv[1] + "/*_1.json")):
    g = json.load(open(f))["features"][0]; p = g["properties"]; c = g["geometry"]["coordinates"]
    cum = [0]
    for a, b in zip(c, c[1:]): cum.append(cum[-1] + d(a, b))
    J = p.get("junctions", [])
    print(f"BUSCA #### {f} {cum[-1]/1000:.0f} km, {len(p['voicehints'])} manobras, {len(J)} cruzamentos, {len(json.dumps(J))//1024} KB")
    for h in p["voicehints"][:45]:
        i, cmd = h[0], h[1]
        j = min(J, key=lambda x: abs(cum[x[0]] - cum[i]))
        lado = -1 if cmd in (2, 3, 4, 8, 17) else 1 if cmd in (5, 6, 7, 9, 18) else 0
        n = sum(1 for x in J if x[0] < i and cum[i] - 350 <= cum[x[0]] <= cum[i] - 25 and any(12 <= (a - x[1]) * lado <= 140 and 5 <= a * lado <= 140 for a in x[3::2]))
        perto = abs(cum[j[0]] - cum[i]) < 40
        print(f"BUSCA {cum[i]/1000:7.2f} {c[i][1]:.5f},{c[i][0]:.5f} {NOME.get(cmd, cmd):9} ang {h[4]:4} saida {h[2]} | certa {j[1:3] if perto else '-'} outras {list(zip(j[3::2], j[4::2])) if perto else '-'} | passa {n}")
