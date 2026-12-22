package com.motorota.nav

import com.motorota.routing.Junction
import com.motorota.routing.Lane
import com.motorota.routing.RouteHint
import com.motorota.routing.RouteResult
import kotlin.math.abs

/** Tudo o que tira a dúvida numa bifurcação: qual das pistas, quantas passar antes, qual faixa usar. */
object Forks {
    /** -1 esquerda, 1 direita, 0 nenhum lado (reto, retorno, rotatória) */
    fun side(h: RouteHint): Int = when (h.cmd) {
        2, 3, 4, 8, 17 -> -1
        5, 6, 7, 9, 18 -> 1
        else -> 0
    }

    /**
     * Junta a manobra do motor com as pistas do cruzamento e corrige o LADO: numa curva para a direita com
     * uma saída mais à direita ainda, o motor diz "direita" e o certo é a pista da ESQUERDA. Também separa
     * "pegue a saída" (deixa a via principal por uma alça) de "fique na pista".
     */
    fun resolve(h: RouteHint, j: Junction?): RouteHint {
        // o motor às vezes soma duas manobras coladas: aí o cruzamento achado não é o da manobra
        if (j == null || h.exit > 0 || abs(j.angle - h.angle) > 45) return h
        val x = h.copy(angle = j.angle, others = j.others)
        if (h.cmd !in setOf(3, 6, 8, 9) || isMiddle(x)) return x
        val near = rivals(x)
        if (near.isEmpty()) return x
        val right = near.all { it.angle < j.angle }
        // sai da via principal: ela segue mais reta e é maior. Prioridade ímpar = alça (29, 27...); de rodovia
        // (28+) para via menor também é saída (pista lateral, avenida)
        val leaves = near.any { it.prio % 2 == 0 && it.prio > j.prio && abs(it.angle) <= abs(j.angle) && (j.prio % 2 == 1 || it.prio >= 28) }
        return x.copy(cmd = if (leaves) (if (right) 18 else 17) else if (right) 9 else 8)
    }

    /** as outras pistas que confundem: seguem para a frente e são do porte da certa (rua não disputa com rodovia) */
    private fun rivals(h: RouteHint) =
        h.others.filter { abs(it.angle) < 75 && abs(it.angle - h.angle) < 70 }
            .let { all -> all.filter { it.prio > 6 }.ifEmpty { all } }

    /** Tem pista dos dois lados da certa? Então é "a do meio", e dizer "à direita" levaria para a errada. */
    fun isMiddle(h: RouteHint): Boolean =
        h.cmd in setOf(1, 3, 6, 8, 9, 17, 18) && rivals(h).let { r -> r.any { it.angle < h.angle } && r.any { it.angle > h.angle } }

    /**
     * Quantas entradas do MESMO lado a moto ainda passa antes da certa (é nelas que se entra por engano).
     * Só olha os últimos 350 m antes da manobra.
     */
    fun toPass(r: RouteResult, h: RouteHint, alongM: Double): Int {
        val side = side(h)
        if (side == 0) return 0
        val at = r.cumDist[h.index.coerceIn(0, r.cumDist.size - 1)]
        // numa bifurcação ou saída só conta alça/pista que abre em ângulo parecido; rua de 90 graus não confunde
        val turn = h.cmd in setOf(2, 4, 5, 7)
        var last = Double.NEGATIVE_INFINITY
        return r.junctions.count { j ->
            val m = r.cumDist[j.index.coerceIn(0, r.cumDist.size - 1)]
            val exit = j.index < h.index && m > alongM && m >= at - 350 && m <= at - 25 && m - last > 12 &&
                j.others.any { o -> (o.angle - j.angle) * side in 12..140 && o.angle * side in 5..(if (turn) 140 else 60) && (turn || o.prio > 6) }
            if (exit) last = m
            exit
        }
    }

    /** "Use as 2 faixas da direita" */
    fun lanesText(lanes: List<Lane>): String? {
        val ok = lanes.indices.filter { lanes[it].follow }
        if (ok.isEmpty() || ok.size == lanes.size || ok.last() - ok.first() != ok.size - 1) return null
        val where = when {
            ok.first() == 0 -> "da esquerda"
            ok.last() == lanes.size - 1 -> "da direita"
            else -> "do meio"
        }
        return if (ok.size == 1) "use a faixa $where" else "use as ${if (ok.size == 2) "duas" else ok.size.toString()} faixas $where"
    }

    /** faixas que decidem nesta manobra (até 60 m do ponto dela) */
    fun lanesFor(r: RouteResult, h: RouteHint): List<Lane>? {
        val at = r.cumDist[h.index.coerceIn(0, r.cumDist.size - 1)]
        return r.lanes.minByOrNull { abs(it.atM - at) }?.takeIf { abs(it.atM - at) < 60 }?.lanes
    }

    /**
     * Ângulos para DESENHAR: numa saída de rodovia as pistas abrem só 5 a 10 graus e no desenho ficariam
     * uma em cima da outra. Mantém a ordem e abre no mínimo [gap] graus. O primeiro é a pista certa.
     */
    fun drawAngles(h: RouteHint, gap: Float = 36f): Pair<Float, List<Float>> {
        val all = (listOf(h.angle to true) + h.others.filter { abs(it.angle) < 150 }.distinctBy { it.angle }.map { it.angle to false })
            .sortedBy { it.first }
        val out = FloatArray(all.size)
        for (i in all.indices) out[i] = if (i == 0) all[0].first.toFloat() else maxOf(all[i].first.toFloat(), out[i - 1] + gap)
        val shift = (all.sumOf { it.first } - out.sum()) / all.size
        val good = all.indexOfFirst { it.second }
        return (out[good] + shift) to out.indices.filter { it != good }.map { out[it] + shift }
    }
}
