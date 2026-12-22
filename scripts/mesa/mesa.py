import json, os, sys, urllib.request, urllib.error, time
ctx = open("scripts/mesa/contexto.md", encoding="utf-8").read()
def chama(url, key, model, msgs, **kw):
    for _ in range(6):
        try:
            r = urllib.request.Request(url, json.dumps({"model": model, "messages": msgs, **kw}).encode(), {"Content-Type": "application/json", "Authorization": "Bearer " + key, "User-Agent": "MotoRota/1.0"})
            return json.load(urllib.request.urlopen(r, timeout=120))["choices"][0]["message"]["content"]
        except urllib.error.HTTPError as e:
            t = e.read().decode("utf8", "replace")[:300]; print("(espera)", e.code, t[:160]); time.sleep(25)
    return "(não respondeu)"
gpt = lambda m: chama("https://api.groq.com/openai/v1/chat/completions", os.environ["GROQ_KEY"], "openai/gpt-oss-120b", m, max_completion_tokens=2600, reasoning_effort="medium")
def gem(m):
    for mod in ("gemini-3.8-flash", "gemini-flash-latest", "gemini-3.5-flash-lite"):
        r = chama("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", os.environ["GEMINI_KEY"], mod, m, max_tokens=6000)
        if r and not r.startswith("(não"): return f"[{mod}]\n{r}"
    return r
P1 = ctx + "\n\nVocê é especialista em interface de navegação e segurança de motociclista. Proponha NO MÁXIMO 6 melhorias, da mais para a menos importante, para que seja quase impossível errar uma bifurcação. Para cada uma: o que o piloto vê/ouve, quando aparece e some (distância/tempo), que dado usa, e o risco de atrapalhar. Seja concreto, com números. Português, até 450 palavras."
a, b = gpt([{"role": "user", "content": P1}]), gem([{"role": "user", "content": P1}])
print("##### GPT-OSS 120B (OpenAI)\n" + a + "\n\n##### GEMINI\n" + b, flush=True)
P2 = lambda o: P1 + "\n\nOutro especialista propôs:\n" + o + "\n\nCritique com franqueza: o que ele propôs que é perigoso, inútil ou difícil de acertar para MOTO? O que é melhor que o seu? Termine com a lista final de até 5 itens que você faria, em ordem. Até 300 palavras."
print("\n\n##### GPT-OSS comenta o GEMINI\n" + gpt([{"role": "user", "content": P2(b)}]), flush=True)
print("\n\n##### GEMINI comenta o GPT-OSS\n" + gem([{"role": "user", "content": P2(a)}]))
