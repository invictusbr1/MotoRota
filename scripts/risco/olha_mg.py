import subprocess, os, pandas as pd, geopandas as gpd, unicodedata, re, collections
B = "https://github.com/Observatorio-de-Seguranca-Publica/dados_abertos_sosp/releases/download/v2026.10/"
def norm(s): return re.sub("[^A-Z0-9]", "", unicodedata.normalize("NFD", str(s).upper()).encode("ascii", "ignore").decode())
os.chdir("/tmp"); D = {}
for n in ("Crimes.Violentos.-.Jan.2022.a.Nov.2026.csv", "Veiculos.-.Roubo.-.Jan.2015.a.Nov.2026.csv", "Vitimas.de.Homicidio.Consumado.-.Jan.2012.a.Nov.2026.csv"):
    subprocess.run(["curl", "-sSL", "-o", "x.csv", B + n], check=True)
    raw = open("x.csv", "rb").read(6000); enc = "utf-8-sig" if raw[:3] == b"\xef\xbb\xbf" else "latin1"; print("BUSCA ##", n, enc); [print("BUSCA", l[:900]) for l in raw.decode(enc, "replace").splitlines()[:4]]
    d = pd.read_csv("x.csv", sep=";" if raw.count(b";") > raw.count(b",") else ",", encoding=enc, dtype=str, low_memory=False); D[n[:3]] = d; print("BUSCA", len(d), {c: d[c].nunique() for c in d.columns})
S = "https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_de_setores_censitarios__divisoes_intramunicipais/censo_2022/bairros/shp/BR/BR_bairros_CD2022.zip"
subprocess.run(["curl", "-sSL", "-o", "b.zip", S]); ba = gpd.read_file("zip://b.zip", where="CD_UF='31'"); ba["N"] = ba["NM_BAIRRO"].map(norm); ba["M"] = ba["NM_MUN"].map(norm)
print("BUSCA bairros IBGE em MG", len(ba), ba.groupby("NM_MUN").size().sort_values(ascending=False).head(45).to_dict())
d = D["Cri"]; cb = [c for c in d.columns if "BAIRRO" in norm(c)]; cm = [c for c in d.columns if "MUNIC" in norm(c)]; print("BUSCA colunas", cb, cm)
