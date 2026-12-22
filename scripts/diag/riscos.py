"""assets do app -> formato simples lido pelo RouteBatch"""
import json
A = "app/src/main/assets/"
rows = lambda n: [l.strip().split(";") for l in open(A + n, encoding="utf-8") if l.strip() and not l.startswith(("#", "nivel", "tipo"))]
for c in rows("areas_risco.csv"):
    if c[0] == "E": print(f"K;{c[1]};{c[2]};{c[3]}")
for c in rows("zonas_risco.csv"): print(f"Z;{c[0]};{c[1]};{c[2]};{c[3]}")
for o in json.load(open(A + "trechos_risco.json", encoding="utf-8")):
    for l in o["linhas"]:
        if len(l) > 1: print(f"L;{o['peso']};{o.get('regiao', 0)};" + " ".join(f"{p[0]},{p[1]}" for p in l))
