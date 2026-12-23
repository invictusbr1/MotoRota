import json, urllib.request, os, subprocess
u = "https://api.github.com/repos/Observatorio-de-Seguranca-Publica/dados_abertos_sosp/releases?per_page=3"
r = json.load(urllib.request.urlopen(urllib.request.Request(u, headers={"Authorization": "Bearer " + os.environ["T"], "User-Agent": "x"})))
for x in r:
    print("BUSCA", x["tag_name"], x["published_at"], (x["body"] or "")[:600].replace("\r", " ").replace("\n", " / "))
    for a in x["assets"]: print("BUSCA   ", a["name"], a["size"] // 1024, "KB", a["browser_download_url"])
os.makedirs("/tmp/mg", exist_ok=True)
for a in r[0]["assets"]:
    n = "/tmp/mg/" + a["name"]
    if a["size"] > 600e6: continue
    subprocess.run(["curl", "-sSL", "-o", n, a["browser_download_url"]])
    if n.endswith(".zip"): print("BUSCA zip", subprocess.run(["unzip", "-l", n], capture_output=True, text=True).stdout[:700].replace("\n", " / ")); subprocess.run(["unzip", "-qo", n, "-d", "/tmp/mg/z"])
for d, _, fs in os.walk("/tmp/mg"):
    for f in fs:
        p = d + "/" + f
        if f.lower().endswith((".csv", ".txt")): print("BUSCA ##", f, os.path.getsize(p) // 1024, "KB"); [print("BUSCA", l.decode("utf8", "replace").strip()[:900]) for l in open(p, "rb").readlines(8000)[:4]]
        elif f.lower().endswith((".parquet", ".xlsx")): print("BUSCA ##", f, os.path.getsize(p) // 1024, "KB")
