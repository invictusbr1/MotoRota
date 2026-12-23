"""Mapa de risco por cidade e por area, com dado oficial. Roda no GitHub Actions (baixa ~600 MB).
RJ: ISP, por delegacia (CISP). SP: SSP, cada ocorrencia com ponto no mapa. MG: Sejusp, por municipio.
PR: Sesp/CAPE publica roubo so por regiao (AISP); a cidade e ESTIMADA pela populacao. Mortes: Sinesp/MJ, por municipio.
Populacao: IBGE (estimativa por municipio e grade de 1 km do Censo 2022).
Saida (assets do app): risco_cidades.csv, risco_grade.bin (gzip), risco_rodovias.json; e resumo.txt para conferir."""
import collections, csv, datetime, glob, gzip, hashlib, io, json, math, os, re, struct, subprocess, sys, time, unicodedata
import numpy as np, geopandas as gpd, pyogrio
from rasterio import features
from rasterio.transform import from_origin
from python_calamine import CalamineWorkbook

OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
UFS = {"RJ": 33, "SP": 35, "MG": 31, "PR": 41}
C = 0.01  # celula de ~1,1 km (a mesma do motor de rota)
log = open(OUT + "/resumo.txt", "w", encoding="utf8")
def P(*a, sep=" "):
    print("BUSCA", *a, sep=sep, flush=True); print(*a, sep=sep, file=log, flush=True)
def curl(u, f, minimo=1000, precisa=True):
    # ja baixado nos ultimos 10 dias (cache do Actions): nao baixa de novo
    if os.path.exists(f) and os.path.getsize(f) >= minimo and time.time() - os.path.getmtime(f) < 10 * 86400: return f
    for _ in range(3):
        subprocess.run(["curl", "-gsSfkL", "--retry", "3", "-A", "Mozilla/5.0 Chrome/126", "-o", f + ".tmp", u])
        if os.path.exists(f + ".tmp"): os.replace(f + ".tmp", f)
        if os.path.exists(f) and os.path.getsize(f) >= minimo: return f
        time.sleep(10)
    if not precisa: P("sem esse arquivo:", u); return None  # arquivo do ano novo, em janeiro
    raise SystemExit("nao baixou " + u)
def norm(s): return re.sub(r"[^A-Z]", "", unicodedata.normalize("NFD", str(s).upper()).encode("ascii", "ignore").decode())
def num(x):
    try: return float(str(x).replace(",", "."))
    except ValueError: return 0.0
def linhas(f):
    b = open(f, "rb").read()
    try: t = b.decode("utf-8-sig")
    except UnicodeDecodeError: t = b.decode("latin1")
    return csv.DictReader(io.StringIO(t), delimiter=";")

# ---------- cidades, contorno e populacao ----------
ufs = ",".join(map(str, UFS.values()))
cid = {}; APP = os.environ.get("GITHUB_WORKSPACE", ".") + "/app/src/main/assets/"
def cidade(k, nome, uf, pop_): cid[k] = dict(cod=k, nome=nome, uf=uf, pop=pop_, roubo=0.0, veic=0.0, mortes=0.0, fonte="")
if curl(f"https://servicodados.ibge.gov.br/api/v3/agregados/6579/periodos/-1/variaveis/9324?localidades=N6[N3[{ufs}]]", "pop.json", 10**4, False):
    for r in json.load(open("pop.json"))[0]["resultados"][0]["series"]:
        nome, uf = re.match(r"(.*?)\s*(?:-\s*|\()([A-Z]{2})\)?$", r["localidade"]["nome"]).groups()
        cidade(int(r["localidade"]["id"]), nome, uf, int(list(r["serie"].values())[-1]))
else:  # a API do IBGE recusa de vez em quando: usa a populacao que ja esta no app
    for l in open(APP + "risco_cidades.csv", encoding="utf8"):
        c = l.split(";")
        if c[0].isdigit() and c[2] in UFS: cidade(int(c[0]), c[1], c[2], int(c[8]))
assert len(cid) == 1989, len(cid)
malha = []
for uf, n in UFS.items():
    curl(f"https://servicodados.ibge.gov.br/api/v3/malhas/estados/{n}?formato=application/vnd.geo%2Bjson&intrarregiao=municipio&qualidade=intermediaria", f"m{uf}.json")
    malha.append(gpd.read_file(f"m{uf}.json"))
import pandas as pd
malha = gpd.GeoDataFrame(pd.concat(malha, ignore_index=True)); malha["cod"] = malha["codarea"].astype(int)
P("cidades", len(cid), "contornos", len(malha), "sem contorno", sorted(set(cid) - set(malha["cod"])))
por_nome = {(c["uf"], norm(c["nome"])): k for k, c in cid.items()}
por_nome[("MG", norm("Barão de Monte Alto"))] = 3105509  # o MJ escreve "de", o IBGE "do"
W, S, E_, N = malha.total_bounds
la0, lo0 = math.floor(S / C) - 1, math.floor(W / C) - 1
H, L = math.ceil(N / C) + 1 - la0, math.ceil(E_ / C) + 1 - lo0
T = from_origin(lo0 * C, (la0 + H) * C, C, C)
ordem = sorted(cid); idx = {k: i + 1 for i, k in enumerate(ordem)}
def raster(formas, dt): return features.rasterize(formas, (H, L), transform=T, dtype=dt)[::-1]  # linha 0 = sul
mun = raster([(g, idx[c]) for g, c in zip(malha.geometry, malha["cod"])], "int32")
P("grade", H, "x", L, "celulas com cidade", int((mun > 0).sum()))

curl("https://geoftp.ibge.gov.br/recortes_para_fins_estatisticos/grade_estatistica/censo_2022/grade_1km/BR1KM_20251002.zip", "g.zip", 10**6)
subprocess.run(["unar", "-q", "-f", "-o", "g", "g.zip"]); fs = [f for e in ("shp", "gpkg", "parquet") for f in glob.glob(f"g/**/*.{e}", recursive=True)]
inf = pyogrio.read_info(fs[0]); P("grade 1km", fs, inf["features"], list(inf["fields"]), str(inf["crs"])[:60])
import pyproj
campo = next(c for c in inf["fields"] if c.upper() in ("TOTAL", "POP", "POPULACAO", "TOTAL_POP", "V0001", "POP_TOTAL"))
tr = pyproj.Transformer.from_crs(inf["crs"], 4326, always_xy=True); inv = pyproj.Transformer.from_crs(4326, inf["crs"], always_xy=True)
bx, by = inv.transform([W, W, E_, E_, (W + E_) / 2, (W + E_) / 2], [S, N, S, N, S, N])
g = pyogrio.read_dataframe(fs[0], columns=[campo], bbox=(min(bx), min(by), max(bx), max(by)))
g = g[g[campo] > 0]; b = g.geometry.bounds; p = g[campo].to_numpy(float) / 9
pop = np.zeros((H, L))
for fx in (1/6, 1/2, 5/6):       # espalha cada km2 em 9 pontos: as duas grades nao se alinham
    for fy in (1/6, 1/2, 5/6):
        lon, lat = tr.transform((b.minx + (b.maxx - b.minx) * fx).to_numpy(), (b.miny + (b.maxy - b.miny) * fy).to_numpy())
        i = np.floor(lat / C).astype(int) - la0; j = np.floor(lon / C).astype(int) - lo0
        ok = (i >= 0) & (i < H) & (j >= 0) & (j < L); np.add.at(pop, (i[ok], j[ok]), p[ok])
P("populacao na grade", int(pop[mun > 0].sum()), "IBGE", sum(c["pop"] for c in cid.values()))

# ---------- ultimos 12 meses ----------
hoje = datetime.date.today()
ANOS = [a for a in range(hoje.year - (2 if hoje.month < 4 else 1), hoje.year + 1)]  # no comeco do ano a janela de 12 meses pega 3 arquivos
def mes_ok(a, m, fim): return fim - 12 < a * 12 + m <= fim
# mortes violentas (homicidio + latrocinio) por municipio
V = "https://www.gov.br/mj/pt-br/assuntos/sua-seguranca/seguranca-publica/estatistica/download/dnsp-base-de-dados/bancovde-%d.xlsx/@@download/file"
vde = []
for a in ANOS:
    f = curl(V % a, f"v{a}.xlsx", 10**6, a < hoje.year)
    if not f: continue
    it = CalamineWorkbook.from_path(f).get_sheet_by_index(0).iter_rows(); h = next(it)
    iu, im, ie, idt, tv = (h.index(x) for x in ("uf", "municipio", "evento", "data_referencia", "total_vitima"))
    vde += [(r[iu], r[im], r[idt], num(r[tv])) for r in it if r[iu] in UFS and r[ie] in ("Homicídio doloso", "Roubo seguido de morte (latrocínio)")]
fim = max(d.year * 12 + d.month for _, _, d, v in vde if v > 0); perdidas = collections.Counter()
for uf, m, d, v in vde:
    if not mes_ok(d.year, d.month, fim) or not v: continue
    k = por_nome.get((uf, norm(m)))
    if k: cid[k]["mortes"] += v
    else: perdidas[(uf, m)] += v
P("mortes ate", (fim - 1) // 12, (fim - 1) % 12 + 1, "total", sum(c["mortes"] for c in cid.values()), "sem cidade", perdidas.most_common(12))

# campos de risco por celula (ocorrencias/ano)
rob = np.zeros((H, L)); vei = np.zeros((H, L))
def espalha(mask, r, v):
    w = pop * mask; t = w.sum()
    if t <= 0: w = mask.astype(float); t = w.sum()
    if t > 0: rob[:] += r * w / t; vei[:] += v * w / t
    return t > 0

# ---------- RJ por delegacia ----------
curl("https://www.ispdados.rj.gov.br/Arquivos/BaseDPEvolucaoMensalCisp.csv", "rj.csv", 10**6)
rows = [r for r in linhas("rj.csv") if int(r["ano"]) >= hoje.year - 2]; fim = max(int(r["ano"]) * 12 + int(r["mes"]) for r in rows)
dp = collections.defaultdict(lambda: [0.0, 0.0, 0])
for r in rows:
    if mes_ok(int(r["ano"]), int(r["mes"]), fim):
        d = dp[int(r["cisp"])]; d[0] += num(r["total_roubos"]); d[1] += num(r["roubo_veiculo"]); d[2] = int(r["mcirc"])
# total da cidade: base municipal do ISP (ha delegacia que atende varias cidades, codigo 99999xx na base por delegacia)
for r in linhas(curl("https://www.ispdados.rj.gov.br/Arquivos/BaseMunicipioMensal.csv", "rjm.csv", 10**5)):
    if mes_ok(int(r["ano"]), int(r["mes"]), fim): c = cid[int(r["fmun_cod"])]; c["roubo"] += num(r["total_roubos"]); c["veic"] += num(r["roubo_veiculo"])
curl("https://www.ispdados.rj.gov.br/Arquivos/CISPshp.rar", "c.rar", 10**5); subprocess.run(["unar", "-q", "-f", "-o", "c", "c.rar"])
sh = gpd.read_file(glob.glob("c/**/CISP.shp", recursive=True)[0]).to_crs(4326); cisp = raster([(g, int(n)) for g, n in zip(sh.geometry, sh["CISP"])], "int32")
falta = []
for k, (r, v, m) in dp.items():
    if m in cid: ok = espalha((cisp == k) & (mun == idx[m]), r, v) or espalha(mun == idx[m], r, v)
    else: ok = espalha((cisp == k) & (mun > 0), r, v)
    if not (cisp == k).any(): falta.append(k)
    assert ok, k
for c in cid.values():
    if c["uf"] == "RJ": c["fonte"] = "D"
P("RJ ate", (fim - 1) // 12, (fim - 1) % 12 + 1, "roubos por delegacia", sum(d[0] for d in dp.values()), "por cidade", sum(c["roubo"] for c in cid.values()), "delegacias", len(dp), "sem contorno", falta)

# ---------- MG por municipio ----------
curl("https://dados.mg.gov.br/api/3/action/package_show?id=crimes-violentos", "mgp.json")
MG = {int(x["name"][-4:]): x["url"] for x in json.load(open("mgp.json"))["result"]["resources"] if re.fullmatch(r"Crimes Violentos \d{4}", x["name"])}
MG = {a: u for a, u in MG.items() if a in ANOS}
rows = []; seis = {k // 10: k for k in cid}  # o arquivo de 2025 traz o codigo sem o digito final
for a, u in MG.items():
    curl(u, f"mg{a}.csv", 10**5)
    rows += [r for r in linhas(f"mg{a}.csv") if r["natureza"] == "ROUBO CONSUMADO"]
fim = max(int(r["ano"]) * 12 + int(r["mes"]) for r in rows if num(r["registros"]) > 0)
for r in rows:
    if mes_ok(int(r["ano"]), int(r["mes"]), fim): cid[seis[int(str(r["cod_municipio"])[:6])]]["roubo"] += num(r["registros"])
for k, c in cid.items():
    if c["uf"] == "MG":
        c["fonte"] = "M"; c["veic"] = c["roubo"] * 0.12  # MG nao abre roubo de veiculo por cidade: parcela parecida com a do PR/SP
        espalha(mun == idx[k], c["roubo"], c["veic"])
P("MG ate", (fim - 1) // 12, (fim - 1) % 12 + 1, "roubos", sum(c["roubo"] for c in cid.values() if c["uf"] == "MG"))

cen = malha.set_index("cod").geometry.representative_point()
# ---------- PR por regiao, repartido pela populacao ----------
D = "https://www.seguranca.pr.gov.br/sites/default/arquivos_restritos/files/documento/"
curl(D + "2026-03/relatorio_oficial_cape_2025_-_estatistico_criminal_2025_1.pdf", "pr.pdf", 10**5); curl(D + "2019-10/aisps_0.pdf", "ai.pdf")
for f in ("pr", "ai"): subprocess.run(["pdftotext", "-layout", f + ".pdf", f + ".txt"])
def tabela(titulo):
    pg = next(p for p in open("pr.txt", errors="replace").read().split("\f") if titulo in p); o = {}
    for m in re.finditer(r"^\s*(\d+) AISP\s+(.*)$", pg, re.M): o[int(m[1])] = int(m[2].split()[25])  # 13a coluna de 2025 = total
    tot = int(re.search(r"^\s*TOTAL\s+(.*)$", pg, re.M)[1].split()[25]); assert sum(o.values()) == tot, (titulo, sum(o.values()), tot)
    return o
tr_, tv_ = tabela("COMPARATIVO DE ROUBOS CONSUMADOS"), tabela("COMPARATIVO DE ROUBOS DE VEÍCULOS")
reg = {}
for m in re.finditer(r"(?<!\S)(\d{1,2})ª?\s+([A-Z][A-Z' \-]+?)(?=\s{2,}|\s*$)", open("ai.txt", errors="replace").read(), re.M):
    reg[norm(m[2]).replace("DOOESTE", "DOESTE")] = int(m[1])
# roubo cresce mais que a populacao: o expoente e medido em MG, que tem o dado por cidade
mgs = sorted((c for c in cid.values() if c["uf"] == "MG"), key=lambda c: c["pop"])
fx = [mgs[i:i + 60] for i in range(0, len(mgs), 60)]  # em faixas de 60 cidades: olhar so as que tiveram caso inflaria as pequenas
xs = [(math.log(sum(c["pop"] for c in f) / len(f)), math.log(sum(c["roubo"] for c in f) / len(f))) for f in fx if sum(c["roubo"] for c in f)]
P("MG roubos por 100 mil, por faixa de tamanho", [(round(sum(c["pop"] for c in f) / len(f)), round(sum(c["roubo"] for c in f) / sum(c["pop"] for c in f) * 1e5)) for f in fx])
beta = float(np.polyfit(*zip(*xs), 1)[0]); P("expoente medido em MG", round(beta, 2)); beta = min(max(beta, 1.0), 1.6)
sem = []; grupos = collections.defaultdict(list)
for k, c in cid.items():
    if c["uf"] != "PR": continue
    c["fonte"] = "R"; a = reg.get(norm(c["nome"]).replace("DOOESTE", "DOESTE"))
    if a is None:  # fora da lista da Sesp: regiao da cidade vizinha mais perto
        pt = cen[k]; viz = min((x for x in cid if cid[x]["uf"] == "PR" and x != k and norm(cid[x]["nome"]) in reg), key=lambda x: cen[x].distance(pt))
        a = reg[norm(cid[viz]["nome"])]; sem.append((c["nome"], "usou regiao de", cid[viz]["nome"], a))
    grupos[a].append(k)
for a, ks in grupos.items():
    t = sum(cid[k]["pop"] ** beta for k in ks)
    for k in ks:
        f = cid[k]["pop"] ** beta / t; cid[k]["roubo"] = tr_[a] * f; cid[k]["veic"] = tv_[a] * f; espalha(mun == idx[k], tr_[a] * f, tv_[a] * f)
P("PR 2025 roubos", sum(tr_.values()), "regioes", len(grupos), "cidades sem regiao", sem)

# ---------- SP ponto a ponto ----------
SP = "https://www.ssp.sp.gov.br/assets/estatistica/transparencia/spDados/SPDadosCriminais_%d.xlsx"
oc = {}; ult = 0; sem_cod = collections.Counter()
for a in ANOS:
    f = curl(SP % a, f"sp{a}.xlsx", 10**7, a < hoje.year)
    if not f: continue
    wb = CalamineWorkbook.from_path(f)
    for s in wb.sheet_names:
        it = wb.get_sheet_by_name(s).iter_rows(); h = [str(x) for x in next(it)]
        if "NATUREZA_APURADA" not in h: continue
        q = {c: h.index(c) for c in h}
        if "CD_IBGE" in q: q["COD IBGE"] = q["CD_IBGE"]  # 2025 usa outro nome de coluna
        falta = [c for c in ("COD IBGE", "NOME_MUNICIPIO", "DESCR_TIPOLOCAL", "DESC_PERIODO", "HORA_OCORRENCIA_BO", "NOME_DELEGACIA", "NUMERO_LOGRADOURO") if c not in q]
        if falta: P("SP", a, s, "sem as colunas", falta, h)
        def v(r, c): return r[q[c]] if c in q else ""
        for r in it:
            nat = str(r[q["NATUREZA_APURADA"]])
            if not nat.startswith("ROUBO"): continue
            t = int(num(r[q["ANO_ESTATISTICA"]])) * 12 + int(num(r[q["MES_ESTATISTICA"]])); ult = max(ult, t)
            nm = str(v(r, "NOME_MUNICIPIO")).strip(); k = int(num(v(r, "COD IBGE")))
            if k not in cid: k = por_nome.get(("SP", norm(nm)), 0); sem_cod[nm] += 1
            oc[(v(r, "NOME_DELEGACIA"), str(num(v(r, "ANO_BO"))), v(r, "NUM_BO"), nat)] = (t, k, "VE" in nat[6:12], num(v(r, "LATITUDE")), num(v(r, "LONGITUDE")),
                str(v(r, "LOGRADOURO")).upper(), num(v(r, "NUMERO_LOGRADOURO")), str(v(r, "DESCR_TIPOLOCAL")), str(v(r, "DESC_PERIODO")), v(r, "HORA_OCORRENCIA_BO"))
P("SP nomes sem codigo", sum(sem_cod.values()), sem_cod.most_common(10))
oc = [o for o in oc.values() if ult - 12 < o[0] <= ult]
rep = collections.Counter((o[3], o[4]) for o in oc if o[6] <= 0)  # sem numero: o ponto e o meio da rua inteira, nao o local
pts = collections.defaultdict(list); rod = []; fora = 0; gen = 0
for o in oc:
    if o[1] not in cid: fora += 1; continue
    c = cid[o[1]]; c["roubo"] += 1; c["veic"] += o[2]; bom = -26 < o[3] < -19 and -54 < o[4] < -44
    if bom and o[6] <= 0 and rep[(o[3], o[4])] >= 5: gen += 1; bom = False
    if bom:
        pts[o[1]].append(o)
        i, j = int(math.floor(o[3] / C)) - la0, int(math.floor(o[4] / C)) - lo0  # ponto longe da cidade do boletim = endereco mal localizado
        if (0 < i < H - 1 and 0 < j < L - 1) and (mun[i-1:i+2, j-1:j+2] == idx[o[1]]).any() and (o[7].startswith("Rodovia") or re.match(r"(ROD\b|RODOVIA|RODOANEL|ACESSO.*RODOVIA|MARGINAL.*RODOVIA)", o[5])): rod.append(o)
for k, c in cid.items():
    if c["uf"] != "SP": continue
    c["fonte"] = "P"; m = np.zeros((H, L)); mv = np.zeros((H, L)); mask = mun == idx[k]
    for o in pts[k]:
        i, j = int(math.floor(o[3] / C)) - la0, int(math.floor(o[4] / C)) - lo0
        if 0 <= i < H and 0 <= j < L and mask[max(i-1,0):i+2, max(j-1,0):j+2].any(): m[i, j] += 1; mv[i, j] += o[2]
    n = m.sum()
    if n < max(5, c["roubo"] * 0.3): espalha(mask, c["roubo"], c["veic"]); continue
    for dst, src, tot in ((rob, m, c["roubo"]), (vei, mv, c["veic"])):
        ii, jj = np.nonzero(src); f = tot / max(src.sum(), 1)
        for i, j in zip(ii, jj):  # suaviza um pouco: 60% na celula, 40% nas 8 vizinhas
            dst[i, j] += src[i, j] * f * 0.6; dst[i-1:i+2, j-1:j+2] += src[i, j] * f * 0.05; dst[i, j] -= src[i, j] * f * 0.05
dentro = [mun[int(math.floor(o[3] / C)) - la0, int(math.floor(o[4] / C)) - lo0] == idx[k] for k, v in pts.items() for o in v if S < o[3] < N and W < o[4] < E_]
P("SP ponto cai na cidade informada", round(100 * sum(dentro) / len(dentro), 1), "%")
P("SP por mes", sorted(collections.Counter(o[0] for o in oc).items()))
P("SP ate", (ult - 1) // 12, (ult - 1) % 12 + 1, "roubos", len(oc), "sem cidade", fora, "ponto generico (meio da rua)", gen, "com ponto bom", sum(map(len, pts.values())), "em rodovia", len(rod))

# ---------- indice e nivel da cidade ----------
# roubo + peso extra para roubo de veiculo (e o que mira quem esta na moto) + mortes violentas, por 100 mil hab.
def cru(c): return c["roubo"] + 2 * c["veic"] + 3 * c["mortes"]
for uf in UFS:
    cs = [c for c in cid.values() if c["uf"] == uf]
    for c in cs:
        viz = [x for x in cs if c["pop"] / 2 <= x["pop"] <= c["pop"] * 2]; r0 = sum(map(cru, viz)) / sum(x["pop"] for x in viz)
        c["ind"] = (cru(c) + 8000 * r0) / (c["pop"] + 8000) * 1e5  # cidade pequena: 1 caso nao pode virar "a mais perigosa"
CORTE = (80, 200, 450, 900)
# trava: cidade grande com indice muito acima das outras do mesmo porte e erro de leitura, nao crime
for c in cid.values():
    if c["pop"] > 100000: assert c["roubo"] / c["pop"] < 0.02, ("indice absurdo", c)
for c in cid.values(): c["nivel"] = 1 + sum(c["ind"] >= x for x in CORTE)
for uf in UFS:
    cs = sorted((c for c in cid.values() if c["uf"] == uf), key=lambda c: -c["ind"])
    P("==", uf, "niveis", sorted(collections.Counter(c["nivel"] for c in cs).items()), "percentis", [round(float(np.percentile([c["ind"] for c in cs], q))) for q in (10, 50, 75, 90, 97)])
    P("   piores", [(c["nome"], round(c["ind"]), round(c["roubo"]), round(c["veic"]), round(c["mortes"]), c["pop"]) for c in cs[:22]])
    P("   melhores >50 mil", [(c["nome"], round(c["ind"])) for c in reversed(cs) if c["pop"] > 50000][:8])

# ---------- nivel da celula: ocorrencias por km2 por ano ----------
mor = np.zeros((H, L))
for k, c in cid.items():
    if c["mortes"]:
        w = pop * (mun == idx[k]); mor += c["mortes"] * w / max(w.sum(), 1e-9)
km2 = (C * 111.32) * (C * 111.32 * np.cos(np.radians((np.arange(H) + la0 + 0.5) * C)))[:, None]
den = (rob + 2 * vei + 3 * mor) / km2; den[mun == 0] = 0
# so densidade deixaria Belford Roxo (espalhada) em nivel medio; so taxa puniria bairro vazio. O nivel usa as duas:
# raiz(ocorrencias por km2 x ocorrencias por 100 mil hab. da area). Area = delegacia no RJ, cidade nos outros.
taxa = np.zeros((H, L)); bruto = rob + 2 * vei + 3 * mor
for k, c in cid.items(): taxa[mun == idx[k]] = c["ind"]
for k in dp:
    m = (cisp == k) & (mun > 0) & (taxa > 0); pp = pop[m].sum()
    if pp: taxa[m] = min((bruto[m].sum() + 20000 * taxa[m].mean() / 1e5) / (pp + 20000) * 1e5, 3000)
sc = np.sqrt(den * taxa); vals = sc[(pop > 300) & (mun > 0)]
P("nota das celulas habitadas", len(vals), "percentis", [(q, round(float(np.percentile(vals, q)), 1)) for q in (25, 50, 75, 85, 90, 95, 98, 99.5)])
KC = (15, 40, 90, 180)
niv = 1 + sum((sc >= x).astype(int) for x in KC); niv[mun == 0] = 0
P("celulas por nivel", {n: int((niv == n).sum()) for n in range(1, 6)})
def onde(nome, la, lo):
    i, j = int(math.floor(la / C)) - la0, int(math.floor(lo / C)) - lo0; m = mun[i, j]; P("  ponto", nome, "->", cid[ordem[m-1]]["nome"] if m else "?", "densidade", round(float(den[i, j]), 1), "taxa", round(float(taxa[i, j])), "nota", round(float(sc[i, j])), "nivel", int(niv[i, j]))
for t in (("Caxias centro", -22.7858, -43.3117), ("Belford Roxo", -22.764, -43.399), ("Pavuna", -22.81, -43.36), ("Leblon", -22.984, -43.223), ("Tijuca", -22.925, -43.235), ("Barra", -23.0, -43.365), ("Sao Goncalo", -22.827, -43.054),
          ("Petropolis", -22.51, -43.18), ("Teresopolis", -22.412, -42.966), ("Cabo Frio", -22.879, -42.018), ("Se SP", -23.55, -46.634), ("Capao Redondo", -23.66, -46.77), ("Campinas", -22.905, -47.06), ("Campos do Jordao", -22.739, -45.59),
          ("Madureira", -22.875, -43.337), ("Osasco", -23.532, -46.79), ("Santos", -23.96, -46.33), ("BH centro", -19.92, -43.94), ("Juiz de Fora", -21.76, -43.35), ("Tiradentes", -21.11, -44.17), ("Curitiba centro", -25.43, -49.27), ("Foz", -25.54, -54.585), ("Serra da Graciosa", -25.33, -48.88)): onde(*t)

# ---------- grava ----------
with open(OUT + "/risco_cidades.csv", "w", encoding="utf8", newline="\n") as f:
    f.write("# Gerado por scripts/risco/gerar.py em %s. Fontes: ISP-RJ, SSP-SP, Sejusp-MG, Sesp-PR/CAPE, Sinesp/MJ, IBGE.\n" % hoje)
    f.write("# fonte: D delegacia, P ponto da ocorrencia, M municipio, R estimado pela regiao. roubos/veiculos/mortes: 12 meses\nibge;nome;uf;nivel;indice;roubos;veiculos;mortes;pop;fonte;lat;lon\n")
    for k in ordem:
        c = cid[k]; m = (mun == idx[k]); w = pop * m
        if w.sum() > 0: i, j = np.unravel_index(np.argmax(w), w.shape); la, lo = (i + la0 + .5) * C, (j + lo0 + .5) * C
        else: la, lo = cen[k].y, cen[k].x
        f.write(f"{k};{c['nome']};{c['uf']};{c['nivel']};{c['ind']:.0f};{c['roubo']:.0f};{'' if c['uf']=='MG' else round(c['veic'])};{c['mortes']:.0f};{c['pop']};{c['fonte']};{la:.3f};{lo:.3f}\n")
def varint(n):
    o = b""
    while True:
        o += bytes([n & 127 | (128 if n > 127 else 0)]); n >>= 7
        if not n: return o
val = mun * 8 + niv; o = bytearray(b"RSC1" + struct.pack(">iiii", la0, lo0, H, L))
for i in range(H):
    r = val[i]; q = np.flatnonzero(np.diff(r)) + 1; ini = np.concatenate(([0], q)); tam = np.diff(np.concatenate((ini, [L])))
    o += varint(len(ini))
    for a, t in zip(ini, tam): o += varint(int(t)) + varint(int(r[a]))
z = gzip.compress(bytes(o), 9, mtime=0); open(OUT + "/risco_grade.bin", "wb").write(z); P("grade gravada", len(z) // 1024, "KB")

# ---------- rodovias de SP: onde os assaltos se concentram ----------
cel = collections.defaultdict(list)
for o_ in rod: cel[(math.floor(o_[3] / 0.02), math.floor(o_[4] / 0.02))].append(o_)
quente = {k: v for k, v in cel.items() if len(v) >= 6}; P("rodovias: quadros de 2 km", len(cel), "com 6+ roubos", len(quente))
vias = {}
ks = sorted(quente)
for n in range(0, len(ks), 40):
    q = "[out:json][timeout:120];(" + "".join(f'way["highway"~"^(motorway|trunk|primary)$"]({a*0.02:.3f},{b*0.02:.3f},{a*0.02+0.02:.3f},{b*0.02+0.02:.3f});' for a, b in ks[n:n+40]) + ");out tags geom;"
    f = "ov_" + hashlib.md5(q.encode()).hexdigest() + ".json"
    for i in range(10):
        if not os.path.exists(f): subprocess.run(["curl", "-sS", "-A", "MotoRota/1.0", "-o", f, "--data-urlencode", "data=" + q, "https://overpass-api.de/api/interpreter"])
        try: [vias.__setitem__(e["id"], e) for e in json.load(open(f))["elements"]]; break
        except Exception: os.path.exists(f) and os.remove(f); time.sleep(20 + 15 * i)
    else: raise SystemExit("Overpass nao respondeu um lote: faltariam rodovias")
def dist(p, a, b):
    k = math.cos(math.radians(p[0])); ax, ay = (a[1]-p[1])*k*111320, (a[0]-p[0])*111320; bx, by = (b[1]-p[1])*k*111320, (b[0]-p[0])*111320
    dx, dy = bx-ax, by-ay; l2 = dx*dx+dy*dy; t = max(0, min(1, -(ax*dx+ay*dy)/l2)) if l2 else 0; return math.hypot(ax+t*dx, ay+t*dy)
trechos = collections.defaultdict(lambda: dict(n=0, noite=0, h=0, linhas=[], cid=collections.Counter()))
for (a, b), ocs in quente.items():
    dentro = []
    for e in vias.values():
        ln = []
        for p_ in e["geometry"]:
            if a*0.02-0.001 <= p_["lat"] <= a*0.02+0.021 and b*0.02-0.001 <= p_["lon"] <= b*0.02+0.021: ln.append((round(p_["lat"], 5), round(p_["lon"], 5)))
            elif len(ln) > 1: dentro.append((e, ln)); ln = []
            else: ln = []
        if len(ln) > 1: dentro.append((e, ln))
    voto = collections.Counter()
    for o_ in ocs:
        m = min(((dist(o_[3:5], l[i], l[i+1]), e["tags"].get("ref") or e["tags"].get("name", "")) for e, l in dentro for i in range(len(l)-1)), default=(9e9, ""))
        if m[0] < 200 and m[1]: voto[m[1]] += 1
    for ref, n in voto.items():
        if n < 6: continue
        t = trechos[(ref, a // 4, b // 4)]; t["n"] += n; t["linhas"] += [l for e, l in dentro if (e["tags"].get("ref") or e["tags"].get("name", "")) == ref]
        nms = collections.Counter(e["tags"]["name"] for e, l in dentro if e["tags"].get("ref") == ref and e["tags"].get("name"))
        t["nome"] = max(nms, key=lambda x: (x.startswith("Rodo"), nms[x]), default=ref)
        for o_ in ocs:
            t["cid"][o_[1]] += 1; hr = o_[9]
            if isinstance(hr, datetime.time): t["h"] += 1; t["noite"] += hr.hour >= 19 or hr.hour < 6
saida = []
for (ref, _, _), t in trechos.items():
    km = sum(math.dist((x[0]*111.32, x[1]*102.5), (y[0]*111.32, y[1]*102.5)) for l in t["linhas"] for x, y in zip(l, l[1:])) / 2  # duas pistas
    nome = t["nome"] if ref in t["nome"] else f"{t['nome']} ({next((x for x in ref.split(';') if x.startswith('BR')), ref.split(';')[0])})"
    saida.append(dict(nome=nome, cidade=cid[t["cid"].most_common(1)[0][0]]["nome"], motivo=f"{t['n']} assaltos registrados em 12 meses", peso=round(min(0.15, 0.04 + 0.01 * t["n"] / max(km, 0.5)), 3),
        noite=t["h"] < 5 or t["noite"] / t["h"] > 0.55, linhas=t["linhas"], n=t["n"], km=round(km, 1)))
saida.sort(key=lambda s: -s["n"])
for s in saida[:40]: P("  rodovia", s["nome"], "|", s["cidade"], "|", s["n"], "em", s["km"], "km | peso", s["peso"], "| noite", s["noite"])
json.dump(saida, open(OUT + "/risco_rodovias.json", "w", encoding="utf8"), ensure_ascii=False, separators=(",", ":")); P("trechos de rodovia", len(saida), os.path.getsize(OUT + "/risco_rodovias.json") // 1024, "KB")

# ---------- contornos para o MAPA: a area perigosa como ela e (setores do Censo), nao um circulo ----------
from shapely.geometry import Point, Polygon, MultiPolygon, mapping
from shapely.ops import unary_union
from shapely import make_valid, STRtree
SETOR = "https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_de_setores_censitarios__divisoes_intramunicipais/censo_2022/"
M = 5880  # projecao em metros
ss = []
for uf in UFS:
    curl(SETOR + f"setores/shp/UF/{uf}_setores_CD2022.zip", f"s{uf}.zip", 10**6)
    ss.append(gpd.read_file(f"zip://s{uf}.zip").to_crs(M))
st = gpd.GeoDataFrame(pd.concat(ss, ignore_index=True), crs=M); del ss
st.columns = [c.upper() if c != "geometry" else c for c in st.columns]
P("setores", len(st), [c for c in st.columns])
st["POPS"] = 600.0; st["KM2"] = st.geometry.area / 1e6; st["MUN"] = st["CD_MUN"].astype(int)
fav = st[st["CD_FCU"].astype(str).str.len() > 5]  # antes do filtro: favela tem setor sem morador
# o IBGE desenha o setor com ~200 casas (600 pessoas): setor urbano pequeno = bairro cheio; grande = mata, fabrica, pasto
st = st[(st["CD_SIT"].astype(str) == "1") & (st["KM2"] < 0.7)].copy()
ct = gpd.GeoSeries(st.geometry.representative_point(), crs=M).to_crs(4326); st["LA"], st["LO"] = ct.y, ct.x
# nota do setor = raiz(ocorrencias por km2 habitado x por 100 mil hab.); morte violenta pesa 10 (aqui o que importa e "da medo passar")
let = collections.Counter()
rows = [r for r in linhas("rj.csv") if int(r["ano"]) >= hoje.year - 2]; fim = max(int(r["ano"]) * 12 + int(r["mes"]) for r in rows); nome_dp = {}
for r in rows:
    if mes_ok(int(r["ano"]), int(r["mes"]), fim): let[int(r["cisp"])] += num(r["letalidade_violenta"]); nome_dp[int(r["cisp"])] = r["munic"]
i = np.floor(st["LA"] / C).astype(int).clip(la0, la0 + H - 1) - la0; j = np.floor(st["LO"] / C).astype(int).clip(lo0, lo0 + L - 1) - lo0
# divisa real da delegacia (a grade de 1 km deixava o desenho em degraus); em SP a grade entra suavizada pelo mesmo motivo
pt = gpd.GeoDataFrame(geometry=gpd.points_from_xy(st["LO"], st["LA"]), index=st.index, crs=4326)
dpr = gpd.sjoin(pt, sh[["CISP", "geometry"]], predicate="within")["CISP"]; dpr = dpr[~dpr.index.duplicated()].astype(int)
st["DP"] = dpr.reindex(st.index).fillna(pd.Series(cisp[i, j], index=st.index)).astype(int)
from scipy.ndimage import gaussian_filter, map_coordinates
liso = lambda a: map_coordinates(gaussian_filter(np.asarray(a, "float64"), 0.7), [st["LA"] / C - la0 - 0.5, st["LO"] / C - lo0 - 0.5], order=1, mode="nearest")
st["GR"] = liso(rob + 2 * vei) / np.maximum(liso(km2), 0.05); st["NOTA"] = 0.0
tab = []
for k, d in dp.items():
    m = st["DP"] == k; a, p_ = st.loc[m, "KM2"].sum(), pop[cisp == k].sum()
    if p_ < 3000: continue
    s_ = d[0] + 2 * d[1] + 10 * let[k]; n_ = math.sqrt(s_ / a * min(s_ / p_ * 1e5, 4000)); st.loc[m, "NOTA"] = n_
    b_ = st.loc[m].groupby("NM_BAIRRO")["POPS"].sum().sort_values(ascending=False).index[:3] if "NM_BAIRRO" in st else []
    tab.append((round(n_), k, nome_dp[k], "/".join(map(str, b_)), round(d[0]), round(d[1]), round(let[k]), int(p_), round(a, 1)))
for x in sorted(tab, reverse=True): P("  DP", *x, sep=" | ")
for k, c in cid.items():
    if c["uf"] == "RJ": continue
    m = st["MUN"] == k; a = st.loc[m, "KM2"].sum()
    if not a: continue
    s_ = c["roubo"] + 2 * c["veic"] + 10 * c["mortes"]; tx = min(s_ / c["pop"] * 1e5, 4000)
    dens = st.loc[m, "GR"] * 1.0 + 10 * c["mortes"] / a if c["uf"] == "SP" else s_ / a
    st.loc[m, "NOTA"] = np.sqrt(dens * tx)
for uf, n in (("SP", 35), ("MG", 31), ("PR", 41)):
    g_ = st[st["MUN"] // 100000 == n].groupby("MUN").apply(lambda x: (x["NOTA"] * x["POPS"]).sum() / x["POPS"].sum(), include_groups=False).sort_values(ascending=False)
    P("  cidades", uf, [(cid[k]["nome"], round(v)) for k, v in g_.head(25).items()])
def limpa(g, solda, minimo):
    g = make_valid(unary_union(g.values)).buffer(solda).buffer(-solda).simplify(18)
    ps = [p for p in (g.geoms if hasattr(g, "geoms") else [g]) if isinstance(p, Polygon) and p.area > minimo]
    return [Polygon(p.exterior, [h for h in p.interiors if Polygon(h).area > 150000]) for p in ps]
def aneis(p): return [[[round(y, 5), round(x, 5)] for y, x in r.coords] for r in [p.exterior, *p.interiors]]
def ll(ps): return list(gpd.GeoSeries(ps, crs=M).to_crs(4326))
CT = (200, 350, 750)
feats = []
for n, cut in enumerate(CT, 1):  # cada nivel inclui os de cima: as cores se somam e nao sobra fresta entre eles
    ps = limpa(st.loc[st["NOTA"] >= cut, "geometry"], 60, 150000)
    P("contorno nivel", n, "areas", len(ps), "km2", round(sum(p.area for p in ps) / 1e6))
    feats += [dict(type="Feature", properties=dict(n=n), geometry=dict(type="Polygon", coordinates=aneis(p))) for p in ll(ps)]
json.dump(dict(type="FeatureCollection", features=feats), open(OUT + "/risco_areas.json", "w"), separators=(",", ":")); P("risco_areas", os.path.getsize(OUT + "/risco_areas.json") // 1024, "KB")

# favelas: contorno do IBGE. So entram as da lista de tiroteio (areas_risco.csv) e as que ficam em area do nivel mais alto
fv = fav[["CD_FCU", "NM_FCU", "MUN", "geometry"]].dissolve("CD_FCU", aggfunc="first").reset_index()
nt = st[st["CD_FCU"].astype(str).str.len() > 5].groupby("CD_FCU")["NOTA"].max(); fv["NOTA"] = fv["CD_FCU"].map(nt).fillna(0)
curl(SETOR + "bairros/shp/BR/BR_bairros_CD2022.zip", "bairros.zip", 10**6); ba = gpd.read_file("zip://bairros.zip").to_crs(M)
P("favelas", len(fv), "bairros", len(ba), list(ba.columns))
lista = [l.strip().split(";") for l in open(APP + "areas_risco.csv", encoding="utf8") if l[:2] in ("E;", "A;")]
usadas = set(); saida = []
for q in lista:
    ce = gpd.GeoSeries([Point(float(q[2]), float(q[1]))], crs=4326).to_crs(M)[0]; raio = float(q[3]); cir = ce.buffer(raio); alvo = norm(re.sub(r"\(.*", "", q[4])); como = ""
    perto = fv[fv.intersects(cir)]; perto = perto[perto.intersection(cir).area / perto.area > 0.4]
    b_ = ba[(ba["NM_BAIRRO"].map(norm) == re.sub("^(COMPLEXODA|COMPLEXODO)", "", alvo)) | (ba["NM_BAIRRO"].map(norm) == alvo)]; b_ = b_[b_.distance(ce) < 1500]
    if q[0] == "E" and perto.area.sum() > cir.area * 0.12: ps = limpa(perto.geometry, 40, 4000); usadas |= set(perto["CD_FCU"]); como = "favela: " + ", ".join(perto["NM_FCU"].head(6))
    elif len(b_): ps = limpa(b_.geometry, 1, 4000); como = "bairro"
    elif len(perto): ps = limpa(perto.geometry, 40, 4000); usadas |= set(perto["CD_FCU"]); como = "favela pequena: " + ", ".join(perto["NM_FCU"].head(4))
    else:  # pelo nome ali perto; senao, os quarteiroes de dentro do circulo
        n_ = fv[(fv["NM_FCU"].map(norm).str.contains(alvo, regex=False)) & (fv.distance(ce) < 2500)]
        q_ = st[st.distance(ce) < raio * 0.7] if not len(n_) else n_
        ps = limpa(q_.geometry, 40, 4000); como = "nome perto: " + ", ".join(n_["NM_FCU"].head(4)) if len(n_) else "quarteiroes"
    P("  ", q[0], q[4], "|", como or "SEM CONTORNO", "| km2", round(sum(p.area for p in ps) / 1e6, 2), "circulo", round(cir.area / 1e6, 2))
    if ps: saida.append(dict(nome=q[4], lista=True, aneis=[aneis(p)[0] for p in ll(ps)]))
extra = fv[(fv["NOTA"] >= CT[2]) & ~fv["CD_FCU"].isin(usadas) & (fv.area > 8000)]
P("favelas em area do nivel mais alto", len(extra), collections.Counter(cid[m]["nome"] for m in extra["MUN"]).most_common(12))
for nm, g_ in zip(extra["NM_FCU"], extra.geometry):
    ps = limpa(gpd.GeoSeries([g_]), 15, 4000)
    if ps: saida.append(dict(nome=nm.title() if nm.isupper() else nm, lista=False, aneis=[aneis(p)[0] for p in ll(ps)]))
json.dump(saida, open(OUT + "/risco_contornos.json", "w", encoding="utf8"), ensure_ascii=False, separators=(",", ":")); P("risco_contornos", len(saida), os.path.getsize(OUT + "/risco_contornos.json") // 1024, "KB")
# contornos
