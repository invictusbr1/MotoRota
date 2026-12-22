import json, os, urllib.request, collections, time
K = os.environ["TOMTOM_KEY"]
for n, a, b in [("xerem_barra", "-22.6435,-43.3379", "-23.0005,-43.3650"), ("caxias_tijuca", "-22.7858,-43.3117", "-22.9240,-43.2330"), ("rio_cabofrio", "-22.9068,-43.1822", "-22.8794,-42.0186")]:
    time.sleep(1.5)
    u = f"https://api.tomtom.com/routing/1/calculateRoute/{a}:{b}/json?key={K}&travelMode=car&instructionsType=coded&language=pt-BR&sectionType=lanes"
    r = json.load(urllib.request.urlopen(u, timeout=40))["routes"][0]
    ln = [s for s in r.get("sections", []) if s["sectionType"] == "LANES"]
    ins = r["guidance"]["instructions"]
    print(f"\n#### {n} {r['summary']['lengthInMeters']/1000:.0f} km | {len(ins)} instrucoes | {len(ln)} trechos com faixas")
    for s in ln[:6]: print("  FAIXA", s["startPointIndex"], s["endPointIndex"], json.dumps(s.get("lanes"))[:260], json.dumps(s.get("properties", s.get("laneSeparators", "")))[:120])
    for i in ins[:26]: print("  ", i["pointIndex"], i["routeOffsetInMeters"], i.get("maneuver"), i.get("junctionType"), i.get("turnAngleInDecimalDegrees"), i.get("exitNumber"), "|", i.get("signpostText"), "|", i.get("street"), i.get("roadNumbers"))
