package com.motorota.data

/**
 * O lugar achado é mesmo o que o piloto pediu? Separa o NOME ("Sabenauto") do que só localiza ("Duque de
 * Caxias") e do que só descreve ("distribuidora"). Sem isso, "Distribuidora Alta Duque de Caxias" virava
 * uma viagem para o centro de Duque de Caxias.
 */
object PlaceMatch {
    private val FILLER = setOf(
        "de", "da", "do", "das", "dos", "a", "o", "as", "os", "e", "em", "na", "no", "la", "ali", "para", "pra", "um", "uma",
        "rua", "av", "avenida", "estrada", "estr", "rodovia", "rod", "praca", "travessa", "rj", "sp", "mg", "es", "pr", "sc", "rs",
    )
    private val GENERIC = setOf(
        "distribuidora", "distribuidor", "concessionaria", "loja", "empresa", "oficina", "autopecas", "auto", "pecas", "posto", "restaurante",
        "mercado", "supermercado", "farmacia", "hotel", "pousada", "shopping", "padaria", "lanchonete", "bar", "hospital", "clinica", "banco",
        "borracharia", "escola", "academia",
    )
    private val STATES = mapOf(
        "acre" to "ac", "alagoas" to "al", "amapa" to "ap", "amazonas" to "am", "bahia" to "ba", "ceara" to "ce", "distrito federal" to "df",
        "espirito santo" to "es", "goias" to "go", "maranhao" to "ma", "mato grosso do sul" to "ms", "mato grosso" to "mt", "minas gerais" to "mg",
        "paraiba" to "pb", "parana" to "pr", "pernambuco" to "pe", "piaui" to "pi", "rio de janeiro" to "rj", "rio grande do norte" to "rn",
        "rio grande do sul" to "rs", "rondonia" to "ro", "roraima" to "rr", "santa catarina" to "sc", "sao paulo" to "sp", "sergipe" to "se",
        "tocantins" to "to",
    )
    private val STREET = Regex("^(rua|r|avenida|av|estrada|estr|rodovia|rod|praca|travessa|alameda)\\b")

    fun norm(s: String) = Geocoder.norm(s).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun words(s: String) = norm(s).split(' ').filter { it.length > 1 && it !in FILLER }

    /** 0 = não é; 1 = todas as palavras que dão nome ao lugar bateram (aceitando erro de voz de 1 ou 2 letras). */
    fun score(query: String, name: String, detail: String, area: Boolean = false): Double {
        val q = norm(query)
        val asked = STATES.keys.firstOrNull { " $q ".contains(" $it ") }
        val state = stateOf(detail)
        if (asked != null && !STREET.containsMatchIn(q) && state != null && state != STATES[asked]) return 0.0
        var ask = words(query)
        // "Gramado, Rio Grande do Sul": o estado já foi conferido, não faz parte do nome
        if (asked != null && state != null && !STREET.containsMatchIn(q)) ask = words(q.replace(asked, " ")).ifEmpty { ask }
        if (!area && norm(name) == q) return 1.0
        val nameW = words(name); val placeW = words(detail)
        if (ask.isEmpty() || nameW.isEmpty()) return 0.0
        // pediu um comércio: bairro ou cidade não serve
        if (area) return if (ask.all { a -> (nameW + placeW).any { same(a, it) } } && ask.any { a -> nameW.any { same(a, it) } }) 1.0 else 0.0
        val hit = BooleanArray(ask.size) { i -> nameW.any { same(ask[i], it) } }
        // "Forte Lub" = "Fortlub", "CF Moto" = "CFMOTO" (e o contrário)
        for (i in 0 until ask.size - 1) if (nameW.any { same(ask[i] + ask[i + 1], it) }) { hit[i] = true; hit[i + 1] = true }
        for (i in ask.indices) if (nameW.zipWithNext().any { (a, b) -> same(ask[i], a + b) }) hit[i] = true
        val naming = ask.indices.filter { i -> hit[i] || (ask[i] !in GENERIC && placeW.none { same(ask[i], it) }) }
        // só bateu palavra genérica ou de endereço ("distribuidora", "Caxias"): ninguém disse o nome
        if (naming.none { hit[it] && ask[it] !in GENERIC && placeW.none { p -> same(ask[it], p) } }) return 0.0
        return naming.count { hit[it] }.toDouble() / naming.size
    }

    private fun stateOf(detail: String): String? {
        val d = norm(detail)
        val tail = d.split(' ').filter { w -> w.toIntOrNull() == null }
        return tail.lastOrNull { it in STATES.values && it !in setOf("se", "to", "es", "ma", "pa", "al") }
            ?: STATES.entries.firstOrNull { d.endsWith(it.key) }?.value
    }

    internal fun same(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length, b.length) < 5 || a.any { it.isDigit() } || b.any { it.isDigit() }) return false
        return distance(a, b) <= if (minOf(a.length, b.length) >= 9) 2 else 1
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }
}
