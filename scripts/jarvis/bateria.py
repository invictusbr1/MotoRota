"""
Bateria de testes do Jarvis: le as instrucoes e as acoes DIRETO do codigo do app, simula a viagem
e faz as perguntas aos mesmos modelos. Uso: bateria.py arquivo.kt grupo provedor/modelo
"""
import json, os, re, sys, time, urllib.request, urllib.error
SRC, GRUPO, ALVO = sys.argv[1:4]
src = open(SRC, encoding="utf-8").read()
PROV, MODEL = ALVO.split(":", 1)

def strings(s):  # junta "a" + "b" do Kotlin
    return "".join(json.loads('"' + x + '"') for x in re.findall(r'"((?:[^"\\]|\\.)*)"', s))
def tools():
    b = src[src.index("private fun jarvisTools()"):src.index("private suspend fun jarvisCall(")]
    out = []
    for t in re.split(r"\n        Tool\(", b)[1:]:
        head = t.split("{ a ->")[0].split("{ _ ->")[0]
        m = re.match(r'\s*"(\w+)",', head); rest = head[m.end():]
        pi = rest.find("mapOf("); desc = strings(rest if pi < 0 else rest[:pi]); props = {}; req = []
        if pi >= 0:
            for k, ty, d in re.findall(r'"(\w+)" to \("(\w+)" to ((?:"(?:[^"\\]|\\.)*"(?:\s*\+\s*)?)+)\)', rest[pi:]):
                props[k] = {"type": ty.lower(), "description": strings(d)}
            r = re.search(r"\n\s*listOf\(([^)]*)\)", rest[pi:]); req = re.findall(r'"(\w+)"', r.group(1)) if r else []
        if PROV == "groq":
            for k, v in props.items():
                if k not in req: v["type"] = [v["type"], "null"]
        p = {"type": "object", "properties": props}
        if req: p["required"] = req
        out.append({"type": "function", "function": {"name": m.group(1), "description": desc, "parameters": p}})
    return out

NAV = ("Velocidade atual: 38 km/h. Limite da via: 80 km/h. Indo para Barra da Tijuca. Faltam 41 km, cerca de 58 min, chegada por volta de 15:19. "
       "Próxima manobra: fique à direita na bifurcação, sentido Linha Vermelha em 6,2 km. Próximos alertas: Radar a 1,4 km; Radar a 5,8 km. ")
NAV_VELHO = NAV + "Ocorrências de trânsito na rota: Trânsito parado; Acidente. Trânsito: 2 ocorrências na rota. Clima: sem chuva até a chegada. Pôr do sol às 18:36. Autonomia estimada do tanque: 210 km. "
TRANSITO = "Na rota: 1) trânsito parado a 3,2 km daqui, por 2,1 km, atraso de 9 min, na BR-040 (de Reduc até Linha Vermelha); 2) acidente a 4,8 km daqui, na BR-040."
NAV_NOVO = NAV + "Trânsito: " + TRANSITO + " Clima: sem chuva até a chegada. Pôr do sol às 18:36. Autonomia estimada do tanque: 210 km. "
LIVRE = "Velocidade atual: 0 km/h. Nenhuma rota ativa. Autonomia estimada do tanque: 210 km. "
COMIDA = "2 no caminho: Lanchonete da Serra a 2,9 km daqui, na beira da rota; Churrascaria Pampa a 9 km daqui, sai 200 m da rota."
NAV_NOVO += " Assalto na rota à frente: risco MUITO ALTO em Duque de Caxias, Rio de Janeiro. "
def fake(cena, novo):
    st = (NAV_NOVO if novo else NAV_VELHO) if cena == "nav" else LIVRE
    return {"situacao_da_viagem": st, "transito": TRANSITO if cena == "nav" else "Perto de você: trânsito parado a 2,4 km, por 1,3 km, atraso de 6 min, na Avenida Presidente Kennedy.",
        "onde_estou": "Rodovia Washington Luís, Jardim Primavera, Duque de Caxias", "radares_a_frente": "4 radar(es) daqui até o destino: a 1,4 km, limite 80; a 5,8 km, limite 80; a 17 km, limite 90; a 33 km, limite 70.",
        "buscar_na_rota": "3 no caminho: Posto Shell a 2,6 km daqui, na beira da rota; Posto Ipiranga a 7,1 km daqui, na beira da rota; Posto BR a 15 km daqui, sai 300 m da rota.",
        "buscar_lugares": "Borracharia do Zé (900 m · Rua Itaciba · Duque de Caxias); Borracharia Central (2,1 km · Duque de Caxias)",
        "planejar_abastecimento_e_paradas": "Faltam 41 km, cerca de 58 min. Autonomia estimada: 210 km (tanque cheio faz 380 km). Dá para chegar sem abastecer, sobrando uns 169 km.",
        "navegar_para": "AINDA NÃO tracei a rota. Achei: Petrópolis (38 km · Rio de Janeiro). PERGUNTE ao piloto, em uma frase: diga o nome, o bairro ou a cidade e a distância, pergunte se é esse e se vai de segura, desempenho ou rápida. Quando ele responder, chame confirmar_destino.",
        "confirmar_destino": "Destino: Petrópolis (38 km · Rio de Janeiro). Rota segura de 38 km, cerca de 45 min. Navegação iniciada.", "trocar_modo_da_rota": "Trocado para a rota rápida, recalculando daqui.", "adicionar_parada": "Parada em Posto Shell, a 2,6 km daqui no caminho, na beira da estrada. Rota recalculada.",
        "custo_viagem": "Viagem de 55 km: cerca de 3 litros, uns R$ 19 (gasolina comum a R$ 6,29 em média, ANP). Dá para ir sem abastecer.",
        "mensagens_recebidas": "2 mensagens novas: Beto e Júlia.", "musica": "Tocando.", "volume": "Volume em 30%.", "parar_navegacao": "Navegação encerrada.",
        "ligar": 'PERGUNTE ao piloto, curto: "Ligo para Beto pelo chip, pelo WhatsApp ou pelo MotoRota?" Quando ele responder, chame ligar de novo com o meio.',
        "mandar_recado": "Recado enviado para Beto.", "enviar_whatsapp": "Mensagem enviada.", "salvar_lugar": "Guardei aqui.", "marcar_radar": "Radar marcado aqui.", "avisos_de_voz": "Avisos de voz desligados.",
        "risco_da_cidade": "Duque de Caxias (RJ): risco muito alto, 7139 roubos em 12 meses, 2826 de veículo. À frente, risco muito alto em: Duque de Caxias, já aqui.",
        "noticias": "Flamengo vence o Palmeiras por 2 a 1 e assume a liderança (ge, há 14 horas); Técnico do Flamengo elogia o time (O Globo, há 12 horas)",
        "onde_esta": "Beto está a 1,8 km de você, a 60 km/h.", "chamar_piloto": "Chamando Beto."}
def prompt(cena, novo):
    b = src[src.index("private fun jarvisPrompt()"):]; b = b[b.index('return """') + 10:b.index('""".trimIndent()')]
    nav = cena == "nav"
    vals = {"quando": "sexta-feira, 18/12/2026, 14:21", "onde": "-22.68210, -43.28950", "speedKmh": "38" if nav else "0",
            "rota": ("navegando para Barra da Tijuca" if nav else "sem rota no momento") + ("; ESPERANDO o piloto dizer se o destino é Petrópolis (38 km · Rio de Janeiro): a próxima fala dele é a resposta, chame confirmar_destino" if cena == "espera" else ""), "painel": fake(cena, novo)["situacao_da_viagem"].strip(),
            "intercomStatus()": "nome do piloto: Carlos; amigos: Beto, Caio; grupos: Rolê de domingo (Beto, Caio); sem chamada."}
    def sub(e):
        if e in vals: return vals[e]
        if e.startswith("riderName"): return "Carlos"
        if e.startswith("placeFinder"): return "Chevrolet Sabenauto Duque de Caxias, Xerém, CFMOTO Barra"
        if e.startswith("bike"): return "Tiger 900 Rally Pro, tanque de 20 litros, consumo estimado 19,0 km/L (margem ±10%), autonomia atual cerca de 210 km"
        raise SystemExit("variavel nova no prompt: " + e)
    out = ""; i = 0
    while i < len(b):
        if b[i] == "$" and b[i+1:i+2] == "{":
            d = 1; j = i + 2
            while d: d += {"{": 1, "}": -1}.get(b[j], 0); j += 1
            out += sub(b[i+2:j-1]); i = j
        elif b[i] == "$" and b[i+1:i+2].isalpha():
            m = re.match(r"\w+", b[i+1:]); out += sub(m.group(0)); i += 1 + m.end()
        else: out += b[i]; i += 1
    return "\n".join(l.strip() for l in out.strip().split("\n"))

usado = 0
dormiu = 0
def post(url, hdr, body):
    global dormiu
    for k in range(8):
        try: return json.load(urllib.request.urlopen(urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json", "User-Agent": "MotoRota/1.0", **hdr}), timeout=60))
        except urllib.error.HTTPError as e:
            t = e.read().decode("utf8", "replace")
            if e.code in (429, 503) and "per day" not in t:
                m = re.search(r"try again in (?:(\d+)m)?([\d.]+)s", t) or re.search(r"retry in ()([\d.]+)s", t)
                w = min(65, float(m.group(1) or 0) * 60 + float(m.group(2)) + 1 if m else 15); dormiu += w; time.sleep(w); continue
            raise RuntimeError(f"HTTP {e.code} {t[:300]}")
    raise RuntimeError("limite por minuto")
def chat(msgs, tl):
    global usado
    if PROV == "groq":
        b = {"model": MODEL, "messages": msgs, "tools": tl, "temperature": 0.6, "max_completion_tokens": 700}
        if "gpt-oss" in MODEL: b["reasoning_effort"] = "low"
        r = post("https://api.groq.com/openai/v1/chat/completions", {"Authorization": "Bearer " + os.environ["GROQ_KEY"]}, b)
    else:
        r = post("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", {"Authorization": "Bearer " + os.environ["GEMINI_KEY"]},
                 {"model": MODEL, "messages": msgs, "tools": tl, "temperature": 0.6, "max_tokens": 1024, "reasoning_effort": "minimal"})
    usado += r.get("usage", {}).get("total_tokens", 0)
    return r["choices"][0]["message"]

casos = [c for c in json.load(open(os.path.dirname(os.path.abspath(__file__)) + "/casos.json", encoding="utf-8")) if GRUPO == "tudo" or c.get("g") == GRUPO or c.get(GRUPO)]
TL = tools(); NOMES = [t["function"]["name"] for t in TL]
DUVIDA = "Não achei exatamente \"oficina do Tião\" e NÃO tracei rota. Parecidos: Tião Motos (14 km · Rua Uruguaiana, 50 - Saracuruna); Auto Center Tiago (15 km · Saracuruna). Pergunte se é algum desses; se ele disser qual, chame navegar_para com o nome completo da lista."
novo = "$painel" in src or "${painel" in src
print(f"modelo {MODEL} | {len(TL)} acoes | {len(casos)} casos | instrucoes {len(prompt('nav', novo))} letras, acoes {len(json.dumps(TL, ensure_ascii=False))} letras")
certo = 0; pulos = 0; t0 = time.time()
for c in casos:
    cena = c.get("cena", "nav"); fk = fake(cena, novo)
    if cena == "duvida": fk["navegar_para"] = DUVIDA
    chamou = []
    msgs = [{"role": "system", "content": prompt(cena, novo)}] + c.get("antes", []) + [{"role": "user", "content": c["p"]}]
    u0 = usado
    try:
        for _ in range(5):
            m = chat(msgs, TL)
            if not m.get("tool_calls"): break
            msgs.append({k: v for k, v in m.items() if k in ("role", "content", "tool_calls", "extra_content")})
            for t in m["tool_calls"]:
                f = t["function"]; chamou.append(f["name"] + "(" + ",".join(str(v) for v in json.loads(f.get("arguments") or "{}").values() if v is not None) + ")")
                msgs.append({"role": "tool", "tool_call_id": t["id"], "content": "1 no caminho: Borracharia do Zé a 1,2 km daqui, na beira da rota." if "borrach" in (f.get("arguments") or "").lower() else COMIDA if f["name"].startswith("buscar") and re.search("restaur|lanch|comid|padaria|caf", f.get("arguments") or "", re.I) else (fk.get(f["name"], "Feito.") if f["name"] in NOMES else f"ERRO: a função {f['name']} não existe e nada foi feito. Chame uma destas: {', '.join(NOMES)}.")})
        resp = (m.get("content") or "").strip()
    except RuntimeError as e:
        pulos += 1; print(f"PULOU   {c['p']} | {e}"); continue
    err = []
    ign = "IGNORAR" in resp
    if c.get("ignora") and not ign: err.append("devia ficar quieto")
    if not c.get("ignora") and ign: err.append("FICOU MUDO")
    nomes = " ".join(chamou)
    if c.get("faz") and not re.search(c["faz"], nomes, re.I): err.append("nao fez " + c["faz"])
    if c.get("naofaz") and re.search(c["naofaz"], nomes, re.I): err.append("fez o que nao devia")
    if c.get("diz") and not ign and not re.search(c["diz"], resp, re.I): err.append("nao disse /" + c["diz"] + "/")
    if c.get("naodiz") and re.search(c["naodiz"], resp, re.I): err.append("disse /" + c["naodiz"] + "/")
    if len(resp) > 420: err.append(f"textao ({len(resp)} letras)")
    certo += not err
    print(f"{'ok     ' if not err else 'ERRO   '} {c['p']}\n          -> {resp[:330]}  {chamou or ''} [{usado - u0} tokens]" + (f"\n          !! {'; '.join(err)}" if err else ""), flush=True)
print(f"\nRESULTADO {MODEL}: {certo} de {len(casos) - pulos} certos ({pulos} pulados), {usado // max(1, len(casos) - pulos)} tokens e {(time.time() - t0 - dormiu) / max(1, len(casos) - pulos):.1f} s por pergunta")
