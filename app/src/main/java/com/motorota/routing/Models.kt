package com.motorota.routing

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Os 3 perfis de rota. `code` é o valor passado para o perfil moto.brf. */
enum class Mode(val code: Int, val label: String, val emoji: String, val colorHex: String, val hint: String) {
    SEGURA(
        0, "Segura", "🛡️", "#10B981",
        "Prioriza rodovias externas e desvia com força de áreas urbanas densas e de risco."
    ),
    DESEMPENHO(
        1, "Desempenho", "🏍️", "#3B82F6",
        "Equilíbrio ideal: pista livre e contorno de cidades para render melhor."
    ),
    RAPIDA(
        2, "Rápida", "⚡", "#F59E0B",
        "Menor tempo estimado. Mantém desvios de áreas bloqueadas e avisa trechos críticos."
    );

    companion object {
        /** modo que a pessoa falou ("vai pela mais segura", "a rápida"); null se não falou nenhum */
        fun spoken(text: String): Mode? {
            val t = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            return listOf(SEGURA to "\\bsegur[ao]\\b", DESEMPENHO to "desempenh", RAPIDA to "\\brapid[ao]\\b")
                .mapNotNull { (m, r) -> Regex(r).find(t)?.let { m to it.range.first } }.maxByOrNull { it.second }?.first
        }
    }
}

data class GeoPoint(val lat: Double, val lon: Double) {
    fun distanceTo(o: GeoPoint): Double = haversine(lat, lon, o.lat, o.lon)
}

data class Waypoint(val point: GeoPoint, val name: String)

/** Área de risco: um círculo que a rota nunca atravessa. */
data class RiskArea(
    val id: Long,
    val point: GeoPoint,
    val radiusM: Int,
    val label: String,
    val createdAt: Long,
)

data class RouteHint(
    /** Índice do ponto da rota onde a manobra acontece */
    val index: Int,
    /** Comando do BRouter (1=siga, 2=esquerda, 5=direita, 13=rotatória ...) */
    val cmd: Int,
    val exit: Int,
    /** placa/rua da manobra (mapa da TomTom): "Linha Amarela / Barra", "BR-040" ... */
    val sign: String = "",
    /** ângulo da pista certa em relação a quem chega (0 = reto, + = direita) */
    val angle: Int = 0,
    /** as OUTRAS pistas por onde se poderia seguir ali (as erradas) */
    val others: List<Branch> = emptyList(),
)

/** Uma pista que sai do cruzamento. [prio] é o tipo da via no BRouter (30 rodovia ... 20 vicinal, 6 rua). */
data class Branch(val angle: Int, val prio: Int)

/** Cruzamento por onde a rota passa: a pista certa e as outras. */
data class Junction(val index: Int, val angle: Int, val prio: Int, val others: List<Branch>)

/** Uma faixa da pista: para onde a seta pintada aponta (mesmo código das manobras) e se serve para a rota. */
data class Lane(val cmd: Int, val follow: Boolean)

data class LaneSection(val atM: Double, val lanes: List<Lane>)

data class RouteResult(
    val mode: Mode,
    /** Aviso sobre como a rota foi calculada (ex.: sem as zonas urbanas porque demorou demais) */
    val note: String? = null,
    val points: List<GeoPoint>,
    /** Distância acumulada (m) até cada ponto */
    val cumDist: DoubleArray,
    /** Tempo acumulado (s) até cada ponto, estimado pelo motor */
    val cumTime: FloatArray,
    val distanceM: Int,
    val timeS: Int,
    /** % da distância em rodovia (motorway / trunk / primary) */
    val highwayPct: Int,
    /** Metros sem asfalto */
    val unpavedM: Int,
    /** Metros em paralelepípedo / bloquete */
    val badPavingM: Int,
    val hints: List<RouteHint>,
    /** Limite de velocidade por trecho (só onde o mapa informa) */
    val speedLimits: List<SpeedSegment> = emptyList(),
    /** "TomTom" (mapa online, atualizado toda semana) ou "OSM" (mapa offline do BRouter) */
    val source: String = "OSM",
    /** street[i] = o trecho i-1 → i é rua (nem rodovia, nem avenida). Vazio = não se sabe. */
    val street: BooleanArray = BooleanArray(0),
    /** todos os cruzamentos do caminho (mapa offline), para contar as entradas antes da certa */
    val junctions: List<Junction> = emptyList(),
    /** faixas da pista (TomTom), pela distância em que a faixa decide */
    val lanes: List<LaneSection> = emptyList(),
)

/** Pedaço da rota entre duas distâncias (m), cortado exatamente nelas. */
fun RouteResult.between(fromM: Double, toM: Double): List<GeoPoint> {
    val a = fromM.coerceIn(0.0, cumDist.last()); val b = toM.coerceIn(0.0, cumDist.last())
    if (b - a < 1) return emptyList()
    fun at(m: Double): GeoPoint {
        val i = (cumDist.indexOfFirst { it >= m }).coerceAtLeast(1)
        val t = if (cumDist[i] > cumDist[i - 1]) (m - cumDist[i - 1]) / (cumDist[i] - cumDist[i - 1]) else 0.0
        val p = points[i - 1]; val q = points[i]
        return GeoPoint(p.lat + (q.lat - p.lat) * t, p.lon + (q.lon - p.lon) * t)
    }
    return listOf(at(a)) + points.indices.filter { cumDist[it] > a && cumDist[it] < b }.map { points[it] } + at(b)
}

data class SpeedSegment(val startM: Double, val endM: Double, val kmh: Int)

fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}

/**
 * Só para DESENHAR: troca cada quina da linha por um arco (Bézier quadrática com controle na quina),
 * para a rota fazer curva como a estrada em vez de "pedaços retos". O arco nunca passa a mais de
 * [maxDevM] do ponto original, então não sai da pista em cruzamento. A navegação usa os pontos crus.
 */
/** Trecho lento da rota, em metros desde o início. level: 1 lento, 2 muito lento, 3 parado. */
data class JamSegment(val fromM: Double, val toM: Double, val level: Int)

fun smoothForDrawing(pts: List<GeoPoint>, maxDevM: Double = 1.5): List<GeoPoint> {
    if (pts.size < 3) return pts
    val out = ArrayList<GeoPoint>(pts.size * 3)
    out.add(pts[0])
    for (i in 1 until pts.size - 1) {
        val a = pts[i - 1]; val p = pts[i]; val b = pts[i + 1]
        val k = cos(Math.toRadians(p.lat)) * 111_320.0
        val ax = (a.lon - p.lon) * k; val ay = (a.lat - p.lat) * 110_540.0
        val bx = (b.lon - p.lon) * k; val by = (b.lat - p.lat) * 110_540.0
        val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
        val turn = if (la < 0.5 || lb < 0.5) 0.0 else acos((-(ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0))
        // quase reta: não precisa; retorno (>150°): fica a ponta, senão o arco vira um "bico" fora da rua
        if (turn < Math.toRadians(2.0) || turn > Math.toRadians(150.0)) { out.add(p); continue }
        // metade de cada trecho: arcos vizinhos se encontram no meio e a linha fica contínua
        val cut = minOf(la * 0.5, lb * 0.5, 2 * maxDevM / sin(turn / 2))
        val sx = ax / la * cut; val sy = ay / la * cut
        val ex = bx / lb * cut; val ey = by / lb * cut
        val n = 2 + (Math.toDegrees(turn) / 8).toInt()
        for (j in 0..n) {
            val t = j.toDouble() / n; val u = 1 - t
            val q = GeoPoint(p.lat + (u * u * sy + t * t * ey) / 110_540.0, p.lon + (u * u * sx + t * t * ex) / k)
            val last = out.last() // o fim de um arco pode cair no começo do próximo: não repete o ponto
            if (abs(q.lat - last.lat) > 1e-7 || abs(q.lon - last.lon) > 1e-7) out.add(q)
        }
    }
    out.add(pts.last())
    return out
}

fun formatDistance(m: Double): String = when {
    m >= 10000 -> "${(m / 1000).toInt()} km"
    m >= 1000 -> String.format(java.util.Locale.US, "%.1f km", m / 1000).replace('.', ',')
    m >= 100 -> "${((m / 50).toInt() * 50)} m"
    else -> "${((m / 10).toInt() * 10).coerceAtLeast(0)} m"
}

fun formatDuration(s: Int): String {
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "${h}h${m.toString().padStart(2, '0')}" else "$m min"
}
