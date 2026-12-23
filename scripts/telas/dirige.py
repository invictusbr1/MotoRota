"""Faz o GPS do celular virtual andar pela rota do app e fotografa a chegada em cada bifurcacao."""
import re, subprocess, sys, time
S = sys.argv[1]; P = []; H = []
for l in open(S + "/rota.txt", encoding="utf8"):
    a = l.split(" ")
    if a[0] == "P": P.append(tuple(map(float, a[1:4])))
    elif a[0] == "H":
        m = re.match(r"H (\S+) (\d+) (-?\d+) \[(.*?)\] (\d+) (\S+) (.*)", l)
        H.append((float(m[1]), int(m[2]), m[4], int(m[5]), m[6], m[7]))
def at(m):
    for a, b in zip(P, P[1:]):
        if b[0] >= m:
            t = (m - a[0]) / max(b[0] - a[0], .01); return a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t
    return P[-1][1:]
def gps(m): la, lo = at(m); subprocess.run(["adb", "emu", "geo", "fix", f"{lo:.6f}", f"{la:.6f}"], stdout=subprocess.DEVNULL)
def nota(h): return (h[3] > 0) * 3 + (h[4] != "null") * 2 + ("meio" in h[5]) * 3 + min(len(h[2].split(",")), 3) + (h[1] in (13, 14)) * 3
bons = []
for h in sorted((h for h in H if h[2] and h[1] != 1 and h[0] > 600), key=nota, reverse=True):
    if all(abs(h[0] - b[0]) > 700 for b in bons): bons.append(h)
for n, h in enumerate(sorted(bons[:6])):
    print("BUSCA foto", n, h, flush=True)
    fotos = [300, 130, 30, -30]; m = h[0] - 460
    while m < h[0] + 70:
        gps(m); time.sleep(0.9)
        if fotos and h[0] - m <= fotos[0]:
            with open(f"{S}/5{n}_{len(fotos)}.png", "wb") as f: subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f)
            fotos.pop(0)
        m += 14
# estrada aberta, longe de manobra: como fica a pista, a sirene e o transito na cor da rota
hs = [0.0] + [h[0] for h in H]; meio = sorted((b - a, (a + b) / 2) for a, b in zip(hs, hs[1:]))[-2:]
for n, (_, c) in enumerate(sorted(meio, key=lambda x: x[1])):
    m = c - 400
    while m < c: gps(m); time.sleep(0.9); m += 24
    with open(f"{S}/6{n}_reta.png", "wb") as f: subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f)
