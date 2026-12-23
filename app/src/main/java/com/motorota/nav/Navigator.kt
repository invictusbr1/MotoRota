package com.motorota.nav

import com.motorota.routing.GeoPoint
import com.motorota.routing.RouteHint
import com.motorota.routing.RouteResult
import com.motorota.routing.formatDistance
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class NavState(
    val nextHint: RouteHint?,
    val distToHintM: Double,
    val remainingM: Double,
    val remainingS: Int,
    val offRouteM: Double,
    val progressIndex: Int,
    val arrived: Boolean,
    /** Metros percorridos desde o início da rota */
    val alongM: Double = 0.0,
    /** Posição da moto projetada sobre a rota (onde a linha azul começa) */
    val snapped: GeoPoint? = null,
    /** Última manobra feita e há quantos metros */
    val lastHint: RouteHint? = null,
    val sinceLastM: Double = Double.MAX_VALUE,
)

/**
 * Acompanha a posição do GPS ao longo da rota: qual a próxima manobra,
 * quanto falta e se saímos da rota.
 */
class Navigator(val route: RouteResult, before: Navigator? = null) {
    private var idx = 0
    private var segT = 0.0
    private var hasSnapped = false
    private val announced = HashMap<Int, Int>() // hint index -> último nível anunciado
    private val alertLevels = HashMap<String, Int>()

    init {
        // recalculou a rota: a área de risco já avisada não é avisada de novo
        before?.alertLevels?.filterKeys { it.startsWith("rc-") || it.startsWith("kr-") }?.let { alertLevels.putAll(it) }
    }

    fun update(p: GeoPoint): NavState {
        val pts = route.points
        if (pts.size < 2) return NavState(null, 0.0, 0.0, 0, 0.0, 0, arrived = true)

        // Procura o trecho mais próximo numa janela à frente da posição atual
        val from = max(0, idx - 10)
        val to = min(pts.size - 2, idx + 400)
        var bestD = Double.MAX_VALUE
        var bestScore = Double.MAX_VALUE
        var bestI = idx
        var bestT = 0.0
        val hereM = route.cumDist[idx.coerceIn(0, pts.size - 1)]
        for (i in from..to) {
            val (d, t) = distToSegment(p, pts[i], pts[i + 1])
            // cotovelo de serra: a perna de cima passa a 20 m. Trecho muito à frente paga +5 m a cada 100 m,
            // senão um erro do GPS pula a rota (e as manobras) para a frente
            val score = d + 0.05 * (route.cumDist[i] - hereM - 100).coerceAtLeast(0.0)
            if (score < bestScore) {
                bestScore = score; bestD = d; bestI = i; bestT = t
            }
        }
        // Se ficou longe, procura na rota inteira (ex.: GPS pulou ou pegou atalho)
        if (bestD > 150 && pts.size > 2) {
            for (i in 0 until pts.size - 1) {
                val (d, t) = distToSegment(p, pts[i], pts[i + 1])
                if (d < bestD) {
                    bestD = d; bestI = i; bestT = t
                }
            }
        }

        // Atualiza segmento e fração juntos apenas quando dentro da margem (evita interpolação inválida)
        if (bestD < 80 || (!hasSnapped && bestD < 200)) {
            idx = bestI.coerceIn(0, pts.size - 2)
            segT = bestT
            hasSnapped = true
        }

        val safeIdx = idx.coerceIn(0, pts.size - 2)
        val along = route.cumDist[safeIdx] + (route.cumDist[safeIdx + 1] - route.cumDist[safeIdx]) * segT
        val total = route.cumDist.last()
        val remaining = (total - along).coerceAtLeast(0.0)

        val totalTime = route.cumTime.last()
        val remainingS = if (totalTime > 0) {
            val tHere = route.cumTime[safeIdx] + (route.cumTime[safeIdx + 1] - route.cumTime[safeIdx]) * segT
            (totalTime - tHere).toInt().coerceAtLeast(0)
        } else (remaining / 22).toInt()

        val next = route.hints.firstOrNull { it.index > safeIdx }
        val distHint = next?.let { route.cumDist[it.index.coerceAtMost(route.cumDist.size - 1)] - along } ?: remaining

        val done = route.hints.lastOrNull { it.index <= safeIdx }
        return NavState(
            lastHint = done,
            sinceLastM = done?.let { along - route.cumDist[it.index.coerceAtMost(route.cumDist.size - 1)] } ?: Double.MAX_VALUE,
            nextHint = next,
            distToHintM = distHint.coerceAtLeast(0.0),
            remainingM = remaining,
            remainingS = remainingS,
            offRouteM = bestD,
            progressIndex = safeIdx,
            // Perto do ponto final só conta como chegada depois de rodar boa parte da rota
            // (em "ida e volta" a partida e o destino são o mesmo lugar)
            // "remaining < 40" só vale com a moto de fato na rota (sem projeção, along fica 0 e uma rota curta "chegava" de longe)
            arrived = (remaining < 40 && hasSnapped && bestD < 80) || (p.distanceTo(pts.last()) < 40 && along > total * 0.6),
            alongM = along,
            snapped = GeoPoint(
                pts[safeIdx].lat + (pts[safeIdx + 1].lat - pts[safeIdx].lat) * segT,
                pts[safeIdx].lon + (pts[safeIdx + 1].lon - pts[safeIdx].lon) * segT,
            ),
        )
    }

    /**
     * Devolve a frase a ser falada agora (ou null). Avisa em 3 momentos: longe, perto e na hora.
     * Perto e na hora são por TEMPO: a 100 km/h, 70 m são 2,5 s, tarde demais para mudar de faixa.
     */
    fun speechFor(state: NavState, speedMs: Float): String? {
        confirm(state)?.let { return it }
        val hint = state.nextHint ?: return null
        val d = state.distToHintM
        val farDist = if (speedMs > 22) 1500.0 else if (speedMs > 14) 800.0 else 450.0
        val level = when {
            d <= maxOf(70.0, speedMs * 4.5) -> 3
            d <= maxOf(280.0, speedMs * 14.0) -> 2
            d <= farDist && hint.cmd != 1 -> 1
            else -> 0
        }
        if (level == 0) return null
        val last = announced[hint.index] ?: 0
        if (level <= last) return null
        announced[hint.index] = level
        val then = chained(hint, speedMs)
        if (level == 3) return "Agora, ${Instructions.short(hint)}$then."
        if (level == 1) return "Em ${spokenDistance(d)}, ${Instructions.text(hint)}."
        val pass = Forks.toPass(route, hint, state.alongM)
        val side = if (Forks.side(hint) < 0) "à esquerda" else "à direita"
        val count = when (pass) {
            0 -> ""
            1 -> " Passe a primeira entrada. É a segunda $side."
            2 -> " Passe duas entradas. É a terceira $side."
            else -> "" // contar mais que isso pilotando confunde: aí vale o mapa
        }
        val lanes = Forks.lanesFor(route, hint)?.let { Forks.lanesText(it) }?.let { " ${it.replaceFirstChar { c -> c.uppercase() }}." }.orEmpty()
        return "Em ${spokenDistance(d)}, ${Instructions.text(hint)}$then.$count$lanes"
    }

    /** ", e logo depois ..." quando a manobra seguinte vem colada (menos de 8 s) */
    private fun chained(h: RouteHint, speedMs: Float): String {
        val after = route.hints.firstOrNull { it.index > h.index && it.cmd != 1 } ?: return ""
        val gap = route.cumDist[after.index.coerceAtMost(route.cumDist.size - 1)] - route.cumDist[h.index.coerceAtMost(route.cumDist.size - 1)]
        return if (gap < maxOf(120.0, speedMs * 8.0)) ", e logo depois ${Instructions.short(after)}" else ""
    }

    /**
     * Depois de uma bifurcação, tira a dúvida: "Isso mesmo". Só a 200 m dela, quando as pistas já se
     * afastaram o bastante para o GPS saber em qual a moto está.
     */
    private fun confirm(st: NavState): String? {
        val h = st.lastHint ?: return null
        if (h.cmd !in setOf(3, 6, 8, 9, 17, 18) || (announced[h.index] ?: 0) !in 1..3) return null
        if (st.sinceLastM !in 200.0..500.0 || st.offRouteM > 15 || st.distToHintM < 1500) return null
        announced[h.index] = 4
        return "Isso mesmo, caminho certo. Siga por ${spokenDistance(st.distToHintM)}."
    }

    /** Aviso falado de radar / alerta que está à frente na rota. */
    fun alertSpeech(alert: AlongAlert, distM: Double, speedMs: Float): String? {
        val far = if (speedMs > 22) 800.0 else 500.0
        val level = when {
            alert.isRadar && distM <= 180 -> 2
            distM <= far -> 1
            else -> 0
        }
        if (level == 0) return null
        val last = alertLevels[alert.key] ?: 0
        if (level <= last) return null
        alertLevels[alert.key] = level
        return if (level == 2) "Radar agora." + (if (alert.limitKmh > 0) " Limite ${alert.limitKmh}." else "")
        // a distância vem antes: no fim, "Evite parar" virava "Evite parar em 500 metros"
        else "Atenção, em ${spokenDistance(distM)}: ${alert.speech.removePrefix("atenção, ").trimEnd('.')}."
    }

    fun limitAt(alongM: Double): Int? =
        route.speedLimits.firstOrNull { alongM >= it.startM && alongM < it.endM }?.kmh

    private fun spokenDistance(m: Double): String =
        formatDistance(m)
            .replace(",0 km", " quilômetros")
            .replace(" km", " quilômetros")
            .replace(",", " vírgula ")
            .replace(" m", " metros")

    private fun distToSegment(p: GeoPoint, a: GeoPoint, b: GeoPoint): Pair<Double, Double> {
        val k = cos(Math.toRadians(p.lat))
        val ax = (a.lon - p.lon) * k * 111320.0
        val ay = (a.lat - p.lat) * 110540.0
        val bx = (b.lon - p.lon) * k * 111320.0
        val by = (b.lat - p.lat) * 110540.0
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 > 0) (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0) else 0.0
        val x = ax + t * dx
        val y = ay + t * dy
        return Pair(sqrt(x * x + y * y), t)
    }
}

object Instructions {
    /** frase da manobra + placa (sentido/rua) quando o mapa informa */
    fun text(h: RouteHint): String = base(h) + if (h.sign.isNotBlank() && h.cmd != 1) ", ${h.sign}" else ""

    /** só a manobra, sem a placa: para a hora de virar */
    fun short(h: RouteHint): String = base(h)

    private fun base(h: RouteHint): String = if (Forks.isMiddle(h)) "siga pela pista do meio" else when (h.cmd) {
        1 -> "siga em frente"
        2 -> "vire à esquerda"
        3 -> "fique na pista da esquerda"
        4 -> "curva acentuada à esquerda"
        5 -> "vire à direita"
        6 -> "fique na pista da direita"
        7 -> "curva acentuada à direita"
        8 -> "fique à esquerda na bifurcação"
        9 -> "fique à direita na bifurcação"
        10, 11, 15 -> "faça o retorno"
        13, 14 -> if (h.exit > 0) "na rotatória, pegue a ${h.exit}ª saída" else "entre na rotatória"
        17 -> "pegue a saída à esquerda"
        18 -> "pegue a saída à direita"
        else -> "siga a rota"
    }

    fun arrow(h: RouteHint?): String = when (h?.cmd) {
        null -> "🏁"
        1, 16 -> "⬆"
        2, 4 -> "⬅"
        3, 8, 17 -> "↖"
        5, 7 -> "➡"
        6, 9, 18 -> "↗"
        10, 11, 15 -> "↩"
        13, 14 -> "⟳"
        else -> "⬆"
    }
}
