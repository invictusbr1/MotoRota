package com.motorota.assistant

import com.motorota.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cérebro do Jarvis pelo Groq (formato OpenAI). Muito rápido e com plano grátis por dia.
 * Usa as mesmas ações (Tool) do Gemini.
 */
class GroqBrain(private val tools: List<Tool>) {
    private val history = ArrayList<JSONObject>()
    /** modelo que bateu no limite (ou saiu do ar) descansa até esta hora; depois o melhor volta a ser o primeiro */
    private val restUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun reset() = history.clear()

    suspend fun ask(key: String, systemPrompt: String, userText: String, model: String): String = withContext(Dispatchers.IO) {
        val msgs = ArrayList<JSONObject>()
        msgs.add(JSONObject().put("role", "system").put("content", systemPrompt))
        msgs.addAll(history)
        msgs.add(JSONObject().put("role", "user").put("content", userText))

        repeat(6) {
            val resp = call(key, msgs, model)
            val msg = resp.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?: throw BrainException("O Groq não respondeu.")
            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val text = msg.optString("content").trim()
                remember(userText, text)
                return@withContext text.ifBlank { "Pronto." }
            }
            // devolve a mensagem do modelo (com as chamadas) e as respostas de cada ação
            val assistant = JSONObject().put("role", "assistant").put("tool_calls", calls)
            if (msg.has("content") && !msg.isNull("content")) assistant.put("content", msg.optString("content"))
            msgs.add(assistant)
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val fn = c.optJSONObject("function") ?: continue
                val name = fn.optString("name")
                val args = runCatching { JSONObject(fn.optString("arguments").ifBlank { "{}" }) }.getOrDefault(JSONObject())
                args.keys().asSequence().toList().filter { args.isNull(it) }.forEach { args.remove(it) }
                val tool = tools.firstOrNull { it.name == name }
                val result = try {
                    tool?.run?.invoke(args) ?: unknownTool(name, tools)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Erro ao executar: ${e.message ?: e.javaClass.simpleName}"
                }
                if (calls.length() == 1 && result.startsWith(Quick.SAY)) {
                    val say = result.removePrefix(Quick.SAY)
                    remember(userText, say)
                    return@withContext say
                }
                msgs.add(JSONObject().put("role", "tool").put("tool_call_id", c.optString("id")).put("content", result))
            }
        }
        "Não consegui terminar isso agora."
    }

    private fun remember(user: String, reply: String) {
        // marca a hora: o modelo sabe que a resposta antiga pode estar velha (radares, distância...)
        history.add(JSONObject().put("role", "user").put("content", "[às ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())}] $user"))
        history.add(JSONObject().put("role", "assistant").put("content", reply.ifBlank { "ok" }))
        while (history.size > 16) history.removeAt(0)
    }

    private fun toolsJson(): JSONArray {
        val arr = JSONArray()
        for (t in tools) {
            val props = JSONObject()
            t.params.forEach { (k, v) ->
                // o Groq recusa a resposta inteira (400) se o modelo mandar null num campo opcional que não aceita null
                val type: Any = v.first.lowercase().let { if (k in t.required) it else JSONArray(listOf(it, "null")) }
                props.put(k, JSONObject().put("type", type).put("description", v.second))
            }
            val params = JSONObject().put("type", "object").put("properties", props)
            if (t.required.isNotEmpty()) params.put("required", JSONArray(t.required))
            arr.put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject().put("name", t.name).put("description", t.description).put("parameters", params),
                ),
            )
        }
        return arr
    }

    private fun call(key: String, msgs: List<JSONObject>, model: String, retry: Boolean = true): JSONObject {
        if ((restUntil[model] ?: 0) > System.currentTimeMillis()) throw BrainException("Groq no limite por agora.")
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray(msgs))
            .put("tools", toolsJson())
            .put("tool_choice", "auto")
            .put("temperature", 0.6)
            .put("max_completion_tokens", 700)
            .put("reasoning_effort", "low")
        val r = Http.request(
            "https://api.groq.com/openai/v1/chat/completions", "POST",
            mapOf("Authorization" to "Bearer $key"), body.toString(), readTimeoutMs = 7_000,
        )
        if (r.ok) return JSONObject(r.text)
        if (r.code == 400 && retry) return call(key, msgs, model, retry = false) // chamada de função malfeita: de novo costuma acertar
        if (r.code == 401) throw BrainException("A chave do Groq não é válida. Confira nos Ajustes.")
        if (r.code > 0) {
            Http.report("jarvis-groq", "$model -> ${r.code} ${r.reason()} | ${r.text.take(400)}")
            val msg = runCatching { JSONObject(r.text).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
            if (r.code != 400) restUntil[model] = System.currentTimeMillis() + restMs(r.code, msg)
        }
        throw BrainException("Groq indisponível (${r.reason()}).")
    }

    /** Teste rápido do botão "Testar o Jarvis". */
    suspend fun diagnose(key: String): String = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext "Groq: sem chave."
        for (model in listOf(BEST, SPARE)) {
            val t0 = System.currentTimeMillis()
            val body = JSONObject().put("model", model)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Responda só: ok")))
                .put("max_completion_tokens", 20)
            val r = Http.request(
                "https://api.groq.com/openai/v1/chat/completions", "POST",
                mapOf("Authorization" to "Bearer $key"), body.toString(), readTimeoutMs = 15_000,
            )
            val s = (System.currentTimeMillis() - t0) / 1000.0
            if (r.ok) {
                return@withContext "✓ Groq · $model funcionou (${s}s)"
            }
            if (r.code == 401) return@withContext "✗ Groq: chave recusada (401)"
        }
        "✗ Groq: nenhum modelo respondeu"
    }

    companion object {
        /** quanto o modelo descansa: o Groq diz "try again in 14m12.7s" */
        internal fun restMs(code: Int, msg: String): Long {
            if (code != 429) return 10 * 60_000L
            Regex("try again in ([\\d.]+)ms").find(msg)?.let { return it.groupValues[1].toDouble().toLong() + 500 }
            val m = Regex("try again in (?:(\\d+)h)?(?:(\\d+)m(?!s))?(?:([\\d.]+)s)?").find(msg) ?: return 30_000L
            val (h, min, s) = m.destructured
            return (((h.toLongOrNull() ?: 0) * 3600 + (min.toLongOrNull() ?: 0) * 60 + (s.toDoubleOrNull() ?: 0.0)) * 1000).toLong() + 500
        }

        // o qwen saiu: na bateria ele dizia que tocou a música ou achou o amigo sem chamar função nenhuma
        const val BEST = "openai/gpt-oss-120b"
        const val SPARE = "openai/gpt-oss-20b"
    }
}
