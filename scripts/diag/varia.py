import sys
p, v = sys.argv[1], sys.argv[2]; s = open(p, encoding="utf8").read()
def r(a, b):
    global s
    assert s.count(a) == 1, (s.count(a), a); s = s.replace(a, b)
V = {"B": (.3, .3, 2.3, .2), "D": (.45, .3, 2.3, .12), "E": (.3, .3, 2.3, .1), "F": (.6, .3, 2.5, .1)}
if v in V:
    seg, des, ter, zona = V[v]
    r("assign costfactor =\n", f"""assign crossing_penalty =
  if is_rapida then 0
  else if ( not highway=trunk|primary ) then 0
  else switch maxspeed=30|40|50|60 ( switch is_segura {seg} {des} ) 0

assign costfactor =
""")
    r("      town_penalty\n\n# Areas", "  add town_penalty\n      crossing_penalty\n\n# Areas")
    r("  switch highway=tertiary|tertiary_link 2.0\n  switch highway=unclassified 2.0\n", f"  switch highway=tertiary|tertiary_link ( switch is_rapida 2.0 {ter} )\n  switch highway=unclassified ( switch is_rapida 2.0 {ter} )\n")
    r("trunk_link  0.35\n", f"trunk_link  {zona}\n")
open(p, "w", encoding="utf8").write(s)
