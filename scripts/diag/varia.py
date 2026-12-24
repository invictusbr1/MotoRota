import sys
p, v = sys.argv[1], sys.argv[2]; s = open(p, encoding="utf8").read()
if v != "0":
    a = "assign costfactor =\n"; assert s.count(a) == 1
    s = s.replace(a, f"""assign crossing_penalty =
  if is_rapida then 0
  else if ( not highway=trunk|primary ) then 0
  else switch maxspeed=30|40|50|60 {v} 0

""" + a).replace("      town_penalty\n\n# Areas", "  add town_penalty\n      crossing_penalty\n\n# Areas")
    assert "      crossing_penalty\n" in s
open(p, "w", encoding="utf8").write(s)
