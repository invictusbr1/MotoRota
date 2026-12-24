package com.motorota.assistant

import com.motorota.data.Geocoder
import com.motorota.routing.Mode

/**
 * O que o app entende SEM a IA: pedir um destino, confirmar e trocar o modo. É o que mais se usa na moto,
 * responde na hora e continua funcionando quando a cota grátis da IA acaba. Na dúvida devolve null e a IA decide.
 */
object Quick {
    /** A ação já devolve a frase pronta: o Jarvis fala direto, sem gastar outra ida à IA. */
    const val SAY = "DIGA: "

    private fun norm(s: String) = Geocoder.norm(s).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val START = Regex(
        "^(?:(?:jarvis|ei|oi|ó|então|agora|por favor|cara|aí|pode|você pode|consegue|eu|preciso que você|quero que você)[, ]+)*" +
            "(?:me lev[ae]r?|lev[ae] a gente|leva eu|quero ir|preciso ir|vou|bora|vamos|vambora|partiu|naveg(?:a|ar|ue)|" +
            "(?:(?:tra[çc]a|tra[çc]ar|trace|faz|fazer|faça|coloca|colocar|bota|põe|calcula|monta|cria|inicia|seleciona|selecionar)r? )?(?:a |uma |o )?(?:rota|caminho|trajeto)|" +
            "(?:coloca|bota|põe) (?:o )?destino)" +
            " (?:l[áa] )?(?:para|pra|pro|até|ate|ao|à) (?:o |a |os |as )?(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val TAIL = Regex(
        "[, ]+(?:e )?(?:(?:vai|indo|quero|pode ir|ir) )?(?:(?:pel[ao]|n[ao]|em|de|com|modo|rota|caminho|a|o|mais) )*(?:segur[ao]|r[áa]pid[ao]|desempenho)$",
        RegexOption.IGNORE_CASE,
    )
    private val POLITE = Regex("[, ]+(?:por favor|aí|jarvis|agora|pra mim|para mim)$", RegexOption.IGNORE_CASE)

    /** pedido que não é o nome de um lugar: só a IA resolve ("um posto", "o mais perto", "casa do Beto passando por…") */
    private val NOT_A_NAME = Regex(
        "^(um|uma|num|numa|algum|alguma|qualquer|onde|la|ali|aqui|cima|baixo|frente|de volta|voltar|evitar|fugir|ver|comer|abastecer|parar)\\b|" +
            "\\b(mais perto|mais proxim[ao]|passando|passar|parando|parada|depois|antes|evitando|sem pedagio|ou|onde|que)\\b",
    )
    private val KIND = setOf("posto", "banheiro", "restaurante", "mercado", "hospital", "farmacia", "borracharia", "lanchonete", "padaria", "oficina", "mecanico", "hotel", "praia", "centro", "gasolina")

    private fun place(raw: String): String? {
        var d = raw.trim().trimEnd('.', '!', '?', ',')
        repeat(2) { d = d.replace(POLITE, "").replace(TAIL, "").trim().trimEnd(',') }
        val n = norm(d)
        return d.takeIf { n.length >= 3 && n !in KIND && !NOT_A_NAME.containsMatchIn(n) && Mode.spoken(n) == null && n.split(' ').size <= 9 }
    }

    /** "me leva pra Xerém pela mais segura" -> "Xerém" */
    fun destination(text: String): String? = START.find(text.trim())?.let { place(it.groupValues[1]) }

    private val STOP = Regex(
        "^(?:(?:jarvis|agora|por favor|aí|então)[, ]+)*(?:" +
            "(?:adiciona|coloca|bota|põe|inclui|faz|marca|quero)r? (?:uma |a )?parada (?:em|no|na|num|numa|para|pra|pro) |" +
            "(?:(?:vamos|quero|preciso|dá pra|pode) )?(?:para|parar|passa|passar) (?:em|no|na|num|numa) )(?:um |uma |o |a |algum |alguma )?(.+)$",
        RegexOption.IGNORE_CASE,
    )

    /** "para num posto", "adiciona uma parada na Conecta Autopeças" -> o lugar da parada */
    fun stop(text: String): String? {
        var d = STOP.find(text.trim())?.groupValues?.get(1)?.trimEnd('.', '!', '?', ',') ?: return null
        repeat(2) { d = d.replace(POLITE, "").trim() }
        d = d.replace(Regex("^(?:próxim[oa]|proxim[oa]|primeir[oa]) ", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[, ]+(?:(?:mais (?:perto|próxim[oa]))|no caminho|na rota|antes)$", RegexOption.IGNORE_CASE), "")
        val n = norm(d)
        return d.takeIf {
            n.length >= 3 && n !in setOf("caminho", "rota", "proxima", "proximo", "frente", "meio", "carro", "moto") &&
                (n in KIND || n.split(' ').first() in KIND || !NOT_A_NAME.containsMatchIn(n)) && !n.startsWith("meio ") && n.split(' ').size <= 7
        }
    }

    enum class Ask { REMAINING, RADARS, TRAFFIC, WHERE, END }

    private val ASKS = listOf(
        Ask.REMAINING to "(quanto|quantos km|quantos quilometros|quanto tempo)( tempo)?( ainda)? faltam?( ainda)?( (pra|para)( (eu|a gente|nos))? chegar(mos)?)?( la)?|" +
            "(que|a que) horas( (eu|a gente|nos))? (chego|chega|chegamos|vou chegar|vai chegar|vamos chegar)( la)?|falta muito( (pra|para) chegar)?",
        Ask.RADARS to "((tem|quantos|qual( e)?|onde( e| tem| ta| esta)?|cade)( o| os| algum| mais)?( proximos?)? radar(es)?|radar(es)?)( tem)?( (a|na|pela) frente| no caminho| na rota)?",
        Ask.TRAFFIC to "(como (ta|esta|que ta)( o)? transito|(tem|onde tem|onde ta|onde esta)( o| algum)? (transito|engarrafamento|congestionamento)|transito)( ta| esta)?( (a|na|pela|la na) frente| no caminho| na rota| agora)?",
        Ask.WHERE to "(onde( que)?( (eu|a gente))? (to|tou|estou|ta|esta|estamos|tamo)|que (lugar|rua|bairro|cidade) (e|eh) (esse|essa|este|esta))( agora| aqui)?",
        Ask.END to "(cancela|cancelar|encerra|encerrar|termina|terminar|finaliza|finalizar|para|parar|desliga)( a| o)? (rota|navegacao|trajeto|viagem|gps)",
    ).map { it.first to Regex(it.second) }

    /** as perguntas mais comuns em cima da moto; a frase inteira tem de ser a pergunta */
    fun ask(text: String): Ask? {
        val n = norm(text).replace(Regex("^((jarvis|me (fala|diz)|fala|ai|agora) )+"), "").replace(Regex(" (por favor|ai|jarvis)$"), "")
        return ASKS.firstOrNull { it.second.matches(n) }?.first
    }

    /** "não, é Paty do Alferes" -> "Paty do Alferes" */
    fun correction(text: String): String? =
        Regex("^(?:não|nao)(?:[, ]+(?:não|nao))*[, ]+(?:é|eh|era|quero ir)(?: (?:para|pra|pro|em|no|na|o|a))* (.+)$", RegexOption.IGNORE_CASE)
            .find(text.trim())?.let { place(it.groupValues[1]) }
            ?.takeIf { d -> norm(d).split(' ').none { it in setOf("esse", "essa", "isso", "ai") } }

    private val YES = setOf("sim", "isso", "e", "eh", "esse", "essa", "este", "esta", "certo", "exato", "correto", "positivo", "beleza", "ok", "ta", "bom", "aham", "uhum",
        "pode", "bora", "vai", "vamos", "manda", "confirma", "confirmado", "claro", "perfeito", "certeza", "segura", "seguro", "rapida", "rapido", "desempenho")
    private val NO = setOf("nao", "negativo", "errado", "errada")
    private val GLUE = setOf("mesmo", "mesma", "ai", "ser", "ir", "na", "no", "pela", "pelo", "de", "em", "a", "o", "mais", "rota", "modo", "por", "favor", "jarvis", "com", "quero",
        "prefiro", "ver", "la", "nada", "tracar", "traca", "entao", "agora", "cara", "caminho", "lugar", "ele", "ela", "nessa", "nesse")

    /** resposta a "é esse?": true, false ou null (falou outra coisa) */
    fun answer(text: String): Boolean? {
        val w = norm(text).split(' ').filter { it.isNotBlank() }
        if (w.isEmpty() || w.any { it !in YES && it !in NO && it !in GLUE }) return null
        if (w.any { it in NO }) return if (Mode.spoken(text) == null) false else null
        return if (w.any { it in YES }) true else null
    }

    /** "muda pra rápida" */
    fun change(text: String): Mode? {
        val w = norm(text).split(' ')
        if (w.none { it in setOf("muda", "mudar", "mude", "troca", "trocar", "troque", "coloca", "bota") }) return null
        return Mode.spoken(text)?.takeIf { w.all { it in YES || it in GLUE || it in setOf("muda", "mudar", "mude", "troca", "trocar", "troque", "coloca", "bota", "para", "pra", "minha", "essa") } }
    }

    /** "o segundo", "o de Padre Miguel": qual da lista falada; null se não der para saber */
    fun pick(text: String, options: List<String>): Int? {
        val w = norm(text).split(' ')
        val nth = listOf(setOf("primeiro", "primeira", "um", "1"), setOf("segundo", "segunda", "dois", "2"), setOf("terceiro", "terceira", "tres", "3"))
            .indexOfFirst { n -> w.any { it in n } }
        if (nth >= 0) return nth.takeIf { it < options.size && w.size <= 4 }
        if (options.size == 1 && answer(text) == true) return 0
        val said = w.filter { it.length > 3 && it !in GLUE && it !in YES }
        val hits = options.map { o -> norm(o).split(' ').let { ow -> said.count { it in ow } } }
        val best = hits.max()
        return hits.indexOf(best).takeIf { best > 0 && best == said.size && hits.count { it == best } == 1 }
    }

    /** "12 km · Rod. Washington Luiz, 6685 - Gramacho, Duque de Caxias - RJ, 25265-008" -> "Gramacho, Duque de Caxias" */
    fun where(name: String, detail: String): String =
        detail.replace(Regex("^[\\d.,]+ k?m( · |$)"), "").split(" · ", ", ", " - ").map { it.trim() }
            .filter { it.length > 2 && !it[0].isDigit() && norm(it) != norm(name) && !STREET.containsMatchIn(it) }
            .distinct().takeLast(2).joinToString(", ")

    private val STREET = Regex("^(rua|r\\.|av\\.?|avenida|rod\\.?|rodovia|estr\\.?|estrada|tv\\.?|travessa|al\\.?|alameda|pra[çc]a|p[çc]a\\.?|loja|lojas|sala|km|quadra|lote|br|rj|sp|mg)\\b", RegexOption.IGNORE_CASE)
}
