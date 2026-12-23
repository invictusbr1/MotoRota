import subprocess,re,json,os
P=lambda *a: print("BUSCA",*a)
def c(u,f): return subprocess.run(["curl","-gsSkL","-w","%{http_code} %{content_type} %{size_download}","-A","Mozilla/5.0 Chrome/126","-o",f,u],capture_output=True,text=True).stdout
def ls(u):
    c(u,"d.html"); return [x for x in re.findall(r'href="([^"?]+)"',open("d.html",errors="replace").read()) if not x.startswith("/") and not x.startswith("http")]
B="https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_de_setores_censitarios__divisoes_intramunicipais/censo_2022/"
def anda(u,n=0):
    for x in ls(u):
        P("  "*n+x)
        if x.endswith("/") and n<3 and not re.fullmatch(r"(AC|AL|AM|AP|BA|CE|DF|ES|GO|MA|MS|MT|PA|PB|PE|PI|RN|RO|RR|SC|SE|TO|RS|PR|MG)/",x): anda(u+x,n+1)
anda(B)
c("https://metadadosgeo.ibge.gov.br/geonetwork_ibge/srv/api/records/0d92ba66-5968-4a00-b40b-f8506d4a37f7/formatters/xml","m.xml")
P(sorted(set(re.findall(r'https?://[^<"\s]*(?:zip|gpkg|geoftp|ftp|wfs|ows)[^<"\s]*',open("m.xml",errors="replace").read()))))
K=os.environ["TOMTOM_KEY"]
for s in ("relative0","relative0-dark","relative-delay","reduced-sensitivity"):
    P("fluxo",s,c(f"https://api.tomtom.com/traffic/map/4/tile/flow/{s}/12/1555/2314.png?key={K}&tileSize=512","t.png"))
