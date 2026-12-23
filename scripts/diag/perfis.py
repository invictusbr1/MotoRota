"""Gera variantes do perfil da moto para comparar."""
b = open("app/src/main/assets/brouter/moto.brf").read()
def tr(s, x, y): assert x in s, x; return s.replace(x, y, 1)
def ruas(s):  # rua dentro de area de risco paga o dobro
    s = tr(s, "    switch highway=primary|primary_link  0.4\n    1", "    switch highway=primary|primary_link  0.4\n    switch highway=secondary|secondary_link 1 2")
    return tr(s, "    switch highway=primary|primary_link  0.7\n    1", "    switch highway=primary|primary_link  0.7\n    switch highway=secondary|secondary_link 1 2")
def pena(s): return tr(s, "switch isresidentialorliving 2.2", "switch isresidentialorliving 4.5")
def cidade(s): return tr(s, "  switch is_desempenho\n    ( switch estimated_town_class=  0", "  switch true\n    ( switch estimated_town_class=  0")
V = [b, ruas(b), pena(b), pena(ruas(b)), cidade(b), cidade(pena(ruas(b)))]
for i, s in enumerate(V): open(f"v{i}.brf", "w").write(s)
