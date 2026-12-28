package com.motorota.routing

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * A linha da TomTom é desenhada no mapa DELA, que difere alguns metros do OpenStreetMap, de onde vêm as ruas
 * da tela: a rota azul corria ao lado da rua. Aqui o mesmo caminho é posto em cima das ruas do OpenStreetMap.
 */
object StreetFit {
    /** Mais longe que isto é outra pista ou via nova: fica a linha da TomTom. */
    private const val MAX_M = 12.0

    /**
     * Pontos para o motor offline refazer o mesmo caminho: o meio do trecho mais comprido de cada janela
     * (longe de cruzamento, onde o ponto poderia grudar na rua errada).
     */
    fun guides(r: RouteResult): List<GeoPoint> {
        val step = maxOf(400.0, r.cumDist.last() / 150)
        val out = arrayListOf(r.points.first())
        var from = 1
        while (from < r.points.size) {
            var to = from
            while (to < r.points.size - 1 && r.cumDist[to] - r.cumDist[from - 1] < step) to++
            val i = (from..to).maxBy { r.cumDist[it] - r.cumDist[it - 1] }
            val a = r.points[i - 1]; val b = r.points[i]
            out.add(GeoPoint((a.lat + b.lat) / 2, (a.lon + b.lon) / 2))
            from = to + 1
        }
        out.add(r.points.last())
        return out
    }

    /** Parte (0 a 1) do caminho [r] que corre em cima de [osm]. */
    fun covered(r: RouteResult, osm: RouteResult): Double {
        val at = match(r, osm)
        return (1 until at.size).sumOf { if (follows(r, at, it)) r.cumDist[it] - r.cumDist[it - 1] else 0.0 } / r.cumDist.last().coerceAtLeast(1.0)
    }

    /** O caminho, as manobras, os tempos e os limites de [r], com o desenho de [osm] onde os dois são a mesma rua. */
    fun onStreets(r: RouteResult, osm: RouteResult): RouteResult {
        val at = match(r, osm)
        val pts = ArrayList<GeoPoint>(r.points.size + osm.points.size)
        val idx = IntArray(r.points.size)
        fun add(p: GeoPoint) { if (pts.isEmpty() || pts.last().distanceTo(p) > 0.3) pts.add(p) }
        for (i in r.points.indices) {
            if (i > 0 && follows(r, at, i)) {
                var j = osm.cumDist.binarySearch(at[i - 1]).let { if (it < 0) -it - 1 else it }
                while (j < osm.points.size && osm.cumDist[j] < at[i]) add(osm.points[j++])
            }
            add(if (at[i] < 0) r.points[i] else pointAt(osm, at[i]))
            idx[i] = pts.size - 1
        }
        if (pts.size < 2) return r
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        val time = FloatArray(pts.size)
        val street = BooleanArray(if (r.street.isEmpty()) 0 else pts.size)
        for (i in 1 until idx.size) {
            val a = idx[i - 1]; val b = idx[i]
            for (j in a + 1..b) {
                time[j] = r.cumTime[i - 1] + ((r.cumTime[i] - r.cumTime[i - 1]) * (cum[j] - cum[a]) / (cum[b] - cum[a])).toFloat()
                if (street.isNotEmpty()) street[j] = r.street[i]
            }
        }
        time[pts.size - 1] = r.cumTime.last()
        fun metre(d: Double): Double {
            val i = r.cumDist.binarySearch(d).let { if (it < 0) -it - 1 else it }.coerceIn(1, idx.size - 1)
            val len = r.cumDist[i] - r.cumDist[i - 1]
            val f = if (len > 0) ((d - r.cumDist[i - 1]) / len).coerceIn(0.0, 1.0) else 0.0
            return cum[idx[i - 1]] + (cum[idx[i]] - cum[idx[i - 1]]) * f
        }
        fun moved(i: Int) = idx[i.coerceIn(0, idx.size - 1)]
        return r.copy(
            points = pts, cumDist = cum, cumTime = time, street = street,
            hints = r.hints.map { it.copy(index = moved(it.index)) },
            junctions = r.junctions.map { it.copy(index = moved(it.index)) },
            lanes = r.lanes.map { it.copy(atM = metre(it.atM)) },
            speedLimits = r.speedLimits.map { it.copy(startM = metre(it.startM), endM = metre(it.endM)) },
        )
    }

    /** O trecho que termina no ponto [i] anda na rua o mesmo tanto que na linha original (senão a rua dá uma volta que ele não dá). */
    private fun follows(r: RouteResult, at: DoubleArray, i: Int): Boolean {
        if (at[i] < 0 || at[i - 1] < 0) return false
        val d = r.cumDist[i] - r.cumDist[i - 1]
        return abs(at[i] - at[i - 1] - d) <= maxOf(2 * MAX_M, d * 0.1)
    }

    private fun pointAt(r: RouteResult, d: Double): GeoPoint {
        val i = r.cumDist.binarySearch(d).let { if (it < 0) -it - 1 else it }.coerceIn(1, r.points.size - 1)
        val len = r.cumDist[i] - r.cumDist[i - 1]
        val f = if (len > 0) ((d - r.cumDist[i - 1]) / len).coerceIn(0.0, 1.0) else 0.0
        val a = r.points[i - 1]; val b = r.points[i]
        return GeoPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
    }

    /** Para cada ponto de [r], a quantos metros do início de [osm] ele cai (sempre para a frente); -1 = fora da rua. */
    private fun match(r: RouteResult, osm: RouteResult): DoubleArray {
        val out = DoubleArray(r.points.size) { -1.0 }
        val o = osm.points
        if (o.size < 2) return out
        val kx = 111_320 * cos(Math.toRadians(o[0].lat)); val ky = 110_540.0
        var pos = 0.0; var since = 0.0; var first = 0
        for (i in r.points.indices) {
            val p = r.points[i]
            val gap = r.cumDist[i] - since
            // perdido há mais de 300 m: a rua pode ter dado uma volta maior, procura mais à frente
            val reach = pos + gap * 1.3 + 40 + if (gap > 300) 20_000 else 0
            var best = Double.MAX_VALUE; var bestAt = -1.0; var bestJ = first
            var j = first
            while (j < o.size - 1 && osm.cumDist[j] <= reach) {
                val len = osm.cumDist[j + 1] - osm.cumDist[j]
                val ax = (o[j].lon - p.lon) * kx; val ay = (o[j].lat - p.lat) * ky
                val dx = (o[j + 1].lon - o[j].lon) * kx; val dy = (o[j + 1].lat - o[j].lat) * ky
                val l2 = dx * dx + dy * dy
                val min = if (len > 0) ((pos - osm.cumDist[j]) / len).coerceIn(0.0, 1.0) else 0.0
                val t = if (l2 > 0) (-(ax * dx + ay * dy) / l2).coerceIn(min, 1.0) else 0.0
                val d = sqrt((ax + dx * t) * (ax + dx * t) + (ay + dy * t) * (ay + dy * t))
                val here = osm.cumDist[j] + len * t
                val score = d + 0.05 * abs(here - pos - gap)
                if (d <= MAX_M && score < best && sameDirection(r, i, dx, dy, kx, ky)) { best = score; bestAt = here; bestJ = j }
                j++
            }
            if (bestAt >= 0) { out[i] = bestAt; pos = bestAt; since = r.cumDist[i]; first = bestJ }
        }
        return out
    }

    /** A rua (dx, dy) vai para o mesmo lado (até 45°) que o trecho antes ou depois do ponto [i]. */
    private fun sameDirection(r: RouteResult, i: Int, dx: Double, dy: Double, kx: Double, ky: Double): Boolean {
        val l = sqrt(dx * dx + dy * dy)
        for (k in intArrayOf(i, i + 1)) {
            if (k < 1 || k >= r.points.size) continue
            val x = (r.points[k].lon - r.points[k - 1].lon) * kx; val y = (r.points[k].lat - r.points[k - 1].lat) * ky
            if (x * dx + y * dy >= 0.7 * l * sqrt(x * x + y * y)) return true
        }
        return false
    }
}
