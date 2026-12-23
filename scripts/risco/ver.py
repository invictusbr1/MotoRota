import subprocess,re,json
P=lambda *a: print("BUSCA",*a)
def c(u,f): subprocess.run(["curl","-gsSkL","-A","Mozilla/5.0 Chrome/126","-o",f,u])
G="https://geoftp.ibge.gov.br/organizacao_do_territorio/tipologias_do_territorio/"
def ls(u):
    c(u,"d.html"); return [x for x in re.findall(r'href="([^"?]+)"',open("d.html",errors="replace").read()) if not x.startswith("/") and not x.startswith("http")]
r=ls(G); P(r)
for d in r:
    if re.search("favela|aglom|comunid",d,re.I):
        for e in ls(G+d):
            P(d,e)
            if e.endswith("/"):
                for f in ls(G+d+e):
                    P(d,e,f)
                    if f.endswith("/"):
                        for g in ls(G+d+e+f): P(d,e,f,g)
c("https://tiles.openfreemap.org/styles/liberty","l.json")
for l in json.load(open("l.json"))["layers"]: P("LAYER",l["id"],l["type"],l.get("source-layer"),l.get("minzoom"),l.get("maxzoom"),json.dumps(l.get("filter"))[:130],json.dumps(l.get("paint"))[:170])
c("https://www.ispdados.rj.gov.br/Arquivos/BaseDPEvolucaoMensalCisp.csv","r.csv"); P(open("r.csv",encoding="latin1").readline())
