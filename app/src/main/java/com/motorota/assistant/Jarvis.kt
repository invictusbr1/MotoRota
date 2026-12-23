package com.motorota.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.motorota.data.Keys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

enum class JarvisStatus { OFF, PREPARING, WAITING, LISTENING, THINKING, SPEAKING }

/**
 * Assistente de voz: "Jarvis" (ou o botão do microfone) -> ouve a pergunta -> Gemini
 * decide e usa as ações do app -> responde falando.
 */
class Jarvis(
    private val ctx: Context,
    private val scope: CoroutineScope,
    tools: List<Tool>,
    private val systemPrompt: () -> String,
    /** o que o app resolve sozinho, na hora (destino, confirmação); null = precisa da IA */
    private val quick: suspend (text: String, alternatives: List<String>) -> String?,
    /** o Jarvis fez uma pergunta: "é", "ok" são resposta, não ruído */
    private val asking: () -> Boolean = { false },
    private val speak: suspend (String) -> Unit,
    private val notify: (String) -> Unit,
    /** nomes próprios que o piloto costuma falar (lugares guardados, amigos): ajudam o microfone a acertar */
    private val names: () -> List<String> = { emptyList() },
    /** chamada do intercomunicador em andamento (o microfone é dela) */
    private val inCall: () -> Boolean = { false },
    /** antes de ouvir: pausa o microfone da chamada e liga o microfone do capacete */
    private val beforeListen: suspend () -> Unit = {},
    private val afterListen: () -> Unit = {},
) {
    private val prefs = ctx.getSharedPreferences("preferencias", Context.MODE_PRIVATE)
    private val brain = Brain(tools)
    private val groq = GroqBrain(tools)
    private val input = SpeechInput(ctx)
    private val wake = WakeWord(ctx) { scope.launch { converse(fromWake = true) } }

    var status by mutableStateOf(JarvisStatus.OFF); private set
    var wakeOn by mutableStateOf(prefs.getBoolean("jarvis_escuta", true)); private set
    var prepareProgress by mutableStateOf(0); private set
    /** o que o piloto falou por último */
    var heard by mutableStateOf(""); private set
    /** a última resposta do Jarvis (mostrada no balão) */
    var reply by mutableStateOf(""); private set
    /** muda a cada interação, para o balão saber quando sumir */
    var replyVersion by mutableStateOf(0); private set

    private var foreground = true
    private var busy: Job? = null
    private var prepareJob: Job? = null

    val busyNow: Boolean get() = status == JarvisStatus.LISTENING || status == JarvisStatus.THINKING || status == JarvisStatus.SPEAKING

    fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Liga/desliga a escuta contínua da palavra "Jarvis". */
    fun setWake(on: Boolean) {
        wakeOn = on
        prefs.edit().putBoolean("jarvis_escuta", on).apply()
        if (on) startWake() else {
            prepareJob?.cancel()
            wake.stop()
            if (!busyNow) status = JarvisStatus.OFF
        }
    }

    /** App visível ou não (o microfone só fica ligado com o app na tela). */
    fun setForeground(fg: Boolean) {
        foreground = fg
        if (fg) {
            if (wakeOn && !busyNow) startWake()
        } else {
            wake.stop()
            if (!busyNow && status == JarvisStatus.WAITING) status = JarvisStatus.OFF
        }
    }

    private fun startWake() {
        if (!wakeOn || !foreground || !hasMic() || inCall()) return
        if (prepareJob?.isActive == true) return
        prepareJob = scope.launch {
            try {
                if (!wake.modelReady()) {
                    status = JarvisStatus.PREPARING
                    notify("Baixando o reconhecedor do \"Jarvis\" (40 MB, só desta vez)…")
                    wake.ensureModel { p -> scope.launch { prepareProgress = p } }
                }
                wake.load()
                if (!wakeOn || !foreground || busyNow || inCall()) return@launch
                if (wake.start()) status = JarvisStatus.WAITING
                else {
                    status = JarvisStatus.OFF
                    notify("Não consegui ligar o microfone para o Jarvis.")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MotoRota", "Jarvis: preparo falhou: $e")
                status = JarvisStatus.OFF
                notify("Não deu para baixar o reconhecedor do Jarvis. Tente com internet.")
            }
        }
    }

    /** Botão do microfone: fala com o Jarvis agora (ou cancela se ele já estiver ouvindo). */
    fun trigger() {
        if (busyNow) {
            cancel(); return
        }
        scope.launch { converse(fromWake = false) }
    }

    fun cancel() {
        busy?.cancel()
        busy = null
        status = JarvisStatus.OFF
        resumeWake()
    }

    /** Do melhor para o reserva (medido em scripts/jarvis): Groq grande, Gemini, Groq pequeno. */
    private suspend fun think(prompt: String, text: String): String {
        val brains = buildList<suspend () -> String> {
            if (Keys.groq.isNotBlank()) add { groq.ask(Keys.groq, prompt, text, GroqBrain.BEST) }
            if (Keys.gemini.isNotBlank()) add { brain.ask(Keys.gemini, prompt, text) }
            if (Keys.groq.isNotBlank()) add { groq.ask(Keys.groq, prompt, text, GroqBrain.SPARE) }
            // os grandes do Gemini são lentos: só se todo o resto está sem cota
            if (Keys.gemini.isNotBlank()) add { brain.ask(Keys.gemini, prompt, text, slow = true) }
        }
        var err: Exception = BrainException("Sem chave de IA.")
        for (ask in brains) {
            try {
                return ask()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                err = e
            }
        }
        throw err
    }

    /** Relatório do botão "Testar o Jarvis" nos Ajustes. */
    suspend fun diagnose(): String {
        val parts = ArrayList<String>()
        if (Keys.groq.isNotBlank()) parts.add(groq.diagnose(Keys.groq)) else parts.add("Groq: sem chave (opcional, mas deixa o Jarvis bem mais rápido)")
        if (Keys.gemini.isNotBlank()) parts.add(brain.diagnose(Keys.gemini)) else parts.add("Gemini: sem chave")
        return parts.joinToString("\n")
    }

    fun dismissReply() {
        reply = ""
        heard = ""
        replyVersion++
    }

    private fun resumeWake() {
        if (wakeOn && foreground) startWake() else if (!busyNow) status = JarvisStatus.OFF
    }

    private fun converse(fromWake: Boolean) {
        if (busy?.isActive == true) return
        busy = scope.launch {
            wake.stop()
            try {
                val key = Keys.gemini
                if (key.isBlank() && Keys.groq.isBlank()) {
                    reply = "Falta a chave do Groq ou do Gemini. Coloque em Ajustes, Assistente Jarvis."
                    replyVersion++
                    status = JarvisStatus.SPEAKING
                    speak(reply)
                    return@launch
                }
                if (!hasMic() || !input.available()) {
                    notify("Sem permissão de microfone ou sem reconhecimento de voz do Google no celular.")
                    return@launch
                }
                // Conversa contínua: depois de cada resposta ele continua ouvindo, sem precisar
                // chamar "Jarvis" de novo. Se o piloto ficar quieto, ele sai sozinho.
                var rounds = 0
                while (rounds < 12) {
                    rounds++
                    status = JarvisStatus.LISTENING
                    heard = ""
                    if (rounds == 1) {
                        reply = ""
                        replyVersion++
                    }
                    beep(followUp = rounds > 1)
                    delay(180)
                    beforeListen()
                    val text = try {
                        input.listen(names()) { partial -> heard = partial }?.trim().orEmpty()
                    } finally {
                        afterListen()
                    }
                    if (text.isBlank() || isNoise(text) && !(asking() && Quick.answer(text) != null)) {
                        // silêncio ou só um "hum": provavelmente não era com ele. Sai quieto, sem perguntar nada.
                        heard = ""
                        endTone()
                        break
                    }
                    heard = text
                    if (isGoodbye(text)) {
                        reply = "Beleza, tô aqui se precisar."
                        replyVersion++
                        status = JarvisStatus.SPEAKING
                        speak(reply)
                        break
                    }
                    status = JarvisStatus.THINKING
                    val answer = try {
                        // roda à parte: se o Google travar, o Jarvis desiste em vez de ficar "pensando" para sempre
                        val prompt = systemPrompt()
                        // na continuação (sem dizer "Jarvis") a IA decide se a frase era mesmo para ele
                        // ou se o piloto estava conversando com a garupa / outra pessoa
                        // pelo "Jarvis" falado: [chamado] (o detector pode ter se enganado); botão na tela: direto
                        val asked = when {
                            rounds > 1 -> "[seguimento] $text"
                            fromWake -> "[chamado] $text"
                            else -> text
                        } + input.alternatives.takeIf { it.isNotEmpty() }?.joinToString(" / ", " (também ouvi: ", ")").orEmpty()
                        val t0 = System.currentTimeMillis()
                        val job = scope.async(kotlinx.coroutines.Dispatchers.IO) { quick(text, input.alternatives) ?: think(prompt, asked) }
                        (kotlinx.coroutines.withTimeoutOrNull(MAX_WAIT_MS) { job.await() } ?: run {
                            job.cancel()
                            "A inteligência artificial não respondeu a tempo. Para ir a um lugar, fale: me leva para, e o nome."
                        }).also { com.motorota.data.Http.report("jarvis-tempo", "${System.currentTimeMillis() - t0} ms") }
                    } catch (e: BrainException) {
                        e.message ?: "Deu erro."
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "Deu um erro inesperado: ${e.message ?: e.javaClass.simpleName}."
                    }
                    if (answer.contains("IGNORAR")) {
                        // não era com ele: sai quietinho, sem interromper a conversa
                        heard = ""
                        endTone()
                        break
                    }
                    reply = clean(answer)
                    replyVersion++
                    status = JarvisStatus.SPEAKING
                    speak(reply)
                }
            } finally {
                status = JarvisStatus.OFF
                busy = null
                resumeWake()
            }
        }
    }

    /** Chamada do intercomunicador começou: o microfone passa a ser da chamada. */
    fun pauseForCall() {
        prepareJob?.cancel()
        wake.stop()
        if (status == JarvisStatus.WAITING) status = JarvisStatus.OFF
    }

    /** Chamada acabou: volta a esperar o "Jarvis". */
    fun resumeAfterCall() {
        if (!busyNow) resumeWake()
    }

    /** Detector do "Jarvis" que escuta pelo microfone da chamada (null se o modelo não estiver pronto). */
    fun feederForCall(): WakeWord.Feeder? = wake.feeder()

    /**
     * Faz uma pergunta em voz alta e ouve a resposta: true = sim, false = não,
     * null = não entendeu / não deu para ouvir (o chamado continua tocando na tela).
     */
    suspend fun askYesNo(question: String): Boolean? {
        if (busyNow) return null
        wake.stop()
        try {
            reply = question
            replyVersion++
            status = JarvisStatus.SPEAKING
            speak(question)
            if (!hasMic() || !input.available()) return null
            repeat(2) { attempt ->
                status = JarvisStatus.LISTENING
                heard = ""
                beep()
                delay(180)
                beforeListen()
                val t = try {
                    input.listen { partial -> heard = partial }
                } finally {
                    afterListen()
                }
                val ans = t?.let { yesNo(it) }
                if (t != null) heard = t
                if (ans != null) return ans
                if (attempt == 0) {
                    status = JarvisStatus.SPEAKING
                    speak("Atendo? Sim ou não?")
                }
            }
            return null
        } finally {
            status = JarvisStatus.OFF
            resumeWake()
        }
    }

    private fun yesNo(t: String): Boolean? {
        val s = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        val words = s.split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
        val no = listOf("nao", "recusa", "recuse", "depois", "ocupado", "negativo", "deixa")
        val yes = listOf("sim", "pode", "atende", "atenda", "atender", "manda", "bora", "claro", "ok", "beleza", "fala", "quero", "positivo", "liga")
        return when {
            words.any { it in no } -> false
            words.any { it in yes } -> true
            else -> null
        }
    }


    /** Tira marcações que ficariam estranhas faladas (asteriscos, listas...). */
    private fun clean(s: String) = s.replace(Regex("[*#_`]"), "").replace(Regex("\\s+"), " ").trim()

    /** bip de "pode falar" (mais curto e baixo quando é continuação da conversa) */
    /** "é", "hum", "ah", "ok"... nada que seja pedido. */
    private fun isNoise(t: String): Boolean {
        val w = t.lowercase().replace(Regex("[^a-zà-ú ]"), " ").split(' ').filter { it.isNotBlank() }
        if (w.isEmpty()) return true
        val fill = setOf("é", "e", "eh", "hum", "hm", "ah", "aham", "uhum", "oi", "ok", "tá", "ta", "o", "a", "né", "então", "jarvis")
        return w.all { it in fill } && w.size <= 3
    }

    private fun beep(followUp: Boolean = false) {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, if (followUp) 45 else 70)
            tg.startTone(if (followUp) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_BEEP2, if (followUp) 90 else 160)
            scope.launch { delay(400); tg.release() }
        }
    }

    /** som de "encerrei a conversa" */
    private fun endTone() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 40)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            scope.launch { delay(400); tg.release() }
        }
    }

    fun release() {
        busy?.cancel()
        prepareJob?.cancel()
        wake.release()
    }

    companion object {
        /** passou disso ele desiste e avisa: ninguém espera um minuto em cima da moto */
        private const val MAX_WAIT_MS = 20_000L

        private val BYE = Regex(
            "(nada( não)?|deixa( pra lá| quieto| isso)?|cancela|esquece( isso)?|(muito )?obrigado|valeu|tchau|(é )?só isso)( jarvis)?",
        )

        /** Só a despedida inteira encerra: "cancela a rota" e "deixa eu ligar pro meu pai" são pedidos. */
        internal fun isGoodbye(t: String): Boolean = BYE.matches(t.lowercase().replace(Regex("[.,!?]"), "").trim())
    }
}
