"""assets do app -> formato simples lido pelo RouteBatch"""
import gzip, json, os, struct, sys
NOVO = len(sys.argv) < 2  # com argumento: so o que havia antes do mapa de risco
A = "app/src/main/assets/"
rows = lambda n: [l.strip().split(";") for l in open(A + n, encoding="utf-8") if l.strip() and not l.startswith(("#", "nivel", "tipo"))]
FORMA = {o["nome"]: o["aneis"] for o in json.load(open(A + "risco_contornos.json", encoding="utf-8")) if o["lista"]} if NOVO and os.path.exists(A + "risco_contornos.json") else {}
for c in rows("areas_risco.csv"):
    if c[0] != "E": continue
    if c[4] in FORMA:
        for a in FORMA[c[4]]: print("G;" + ",".join(f"{y},{x}" for x, y in a))
    else: print(f"K;{c[1]};{c[2]};{c[3]}")
for c in rows("zonas_risco.csv"): print(f"Z;{c[0]};{c[1]};{c[2]};{c[3]}")
if NOVO:
    b = gzip.open(A + "risco_grade.bin").read(); la, lo, H, W = struct.unpack(">iiii", b[4:20]); p = 20
    def vi():
        global p
        x = s = 0
        while True:
            c = b[p]; p += 1; x |= (c & 127) << s; s += 7
            if c < 128: return x
    for r in range(H):
        c = 0
        for _ in range(vi()):
            n, v = vi(), vi()
            if v & 7 >= 4: [print(f"C;{(la + r + .5) * .01:.4f};{(lo + x + .5) * .01:.4f};{(0.5, 1.0)[(v & 7) - 4]}") for x in range(c, c + n)]
            c += n
for o in json.load(open(A + "trechos_risco.json", encoding="utf-8")) + (json.load(open(A + "risco_rodovias.json", encoding="utf-8")) if NOVO else []):
    for l in o["linhas"]:
        if len(l) > 1: print(f"L;{o['peso']};{o.get('regiao', 0)};" + " ".join(f"{p[0]},{p[1]}" for p in l))
