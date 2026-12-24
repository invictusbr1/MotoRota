"""Por que a TomTom devolve 340 km de Caxias a Petropolis? So imprime distancias e nomes de rodovia, nunca a chave."""
import json, os, urllib.request, urllib.error, time
K = os.environ["TT"]
def r(a, b, extra, travel="motorcycle"):
    u = f"https://api.tomtom.com/routing/1/calculateRoute/{a}:{b}/json?key={K}&travelMode={travel}&routeType=fastest&instructionsType=coded&language=pt-BR&computeTravelTimeFor=none{extra}"
    time.sleep(.6)
    try: j = json.load(urllib.request.urlopen(u, timeout=20))["routes"][0]
    except urllib.error.HTTPError as e: return f"HTTP {e.code} {e.read()[:160]}"
    rd = []
    for i in j["guidance"]["instructions"]:
        for n in i.get("roadNumbers", [])[:1]:
            if not rd or rd[-1] != n: rd.append(n)
    return f"{j['summary']['lengthInMeters']/1000:.0f} km {j['summary']['travelTimeInSeconds']/60:.0f} min {rd[:14]}"
P = {"caxias_petropolis": ("-22.7858,-43.3117", "-22.5050,-43.1786"), "xerem_petropolis": ("-22.5870,-43.3040", "-22.5050,-43.1786"), "petropolis_caxias": ("-22.5050,-43.1786", "-22.7858,-43.3117"),
     "xerem_quitandinha": ("-22.5870,-43.3040", "-22.5290,-43.2130"), "caxias_itaipava": ("-22.7858,-43.3117", "-22.3950,-43.1330"), "caxias_juizdefora": ("-22.7858,-43.3117", "-21.7642,-43.3503"), "belvedere_petropolis": ("-22.5480,-43.2650", "-22.5050,-43.1786")}
for n, (a, b) in P.items():
    for t in ("motorcycle", "car"):
        for x in ("&traffic=false", "&traffic=true"): print("BUSCA tt", n, t, x[1:], r(a, b, x, t))
