"""Gera variantes do perfil da moto para comparar (v0 = atual)."""
b = open("app/src/main/assets/brouter/moto.brf").read()
def tr(s, x, y): assert x in s, x; return s.replace(x, y, 1)
def curva(n): return tr(b, "assign minspeed =", f"assign turncost = {n}\n\nassign minspeed =")
for i, s in enumerate([b, curva(10), curva(20), curva(35)]): open(f"v{i}.brf", "w").write(s)
