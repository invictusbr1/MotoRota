package com.motorota.data

import android.content.Context
import com.motorota.routing.GeoPoint
import com.motorota.routing.RouteResult
import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import kotlin.math.floor

/** Uma cidade com o índice de assalto e violência dos últimos 12 meses (dado oficial, por 100 mil hab.). */
data class CityRisk(
    val name: String,
    val uf: String,
    /** 1 muito baixo ... 5 muito alto */
    val level: Int,
    val index: Int,
    val robberies: Int,
    /** null = o estado não divulga por cidade */
    val vehicles: Int?,
    val deaths: Int,
    /** o estado só divulga por região: o valor da cidade é estimado */
    val estimated: Boolean,
    val point: GeoPoint,
) {
    val levelText get() = LEVELS[level.coerceIn(1, 5)]

    companion object {
        val LEVELS = listOf("", "muito baixo", "baixo", "médio", "alto", "muito alto")
    }
}

/** A passagem da rota por uma cidade: quantos km nela e quantos em área de risco alto. */
data class CityCrossing(val city: CityRisk, val km: Double, val hotKm: Double)

/**
 * Mapa de risco gerado por scripts/risco/gerar.py: a cidade e o nível de cada quadrado de 0,01 grau (~1 km).
 * O nível do quadrado (assaltos por km² por ano) é o que pesa na rota: dentro da mesma cidade há bairro
 * tranquilo e bairro perigoso, e a estrada na zona rural não paga pelo centro.
 */
class RiskGrid(input: InputStream, val cities: List<CityRisk>) {
    private val lat0: Int
    private val lon0: Int
    private val width: Int
    private val rowStart: IntArray
    private val ends: IntArray // coluna onde cada trecho termina
    private val vals: IntArray // cidade * 8 + nível

    init {
        val d = DataInputStream(GZIPInputStream(input).buffered(1 shl 16))
        require(d.readInt() == 0x52534331) { "arquivo de risco inválido" }
        lat0 = d.readInt(); lon0 = d.readInt()
        val rows = d.readInt(); width = d.readInt()
        rowStart = IntArray(rows + 1)
        var e = IntArray(1 shl 16); var v = IntArray(1 shl 16); var n = 0
        for (r in 0 until rows) {
            var col = 0
            repeat(varint(d)) {
                if (n == e.size) { e = e.copyOf(n * 2); v = v.copyOf(n * 2) }
                col += varint(d); e[n] = col; v[n] = varint(d); n++
            }
            rowStart[r + 1] = n
        }
        ends = e.copyOf(n); vals = v.copyOf(n)
    }

    private fun varint(d: DataInputStream): Int {
        var x = 0; var shift = 0
        while (true) {
            val b = d.readUnsignedByte()
            x = x or ((b and 127) shl shift)
            if (b < 128) return x
            shift += 7
        }
    }

    private fun value(p: GeoPoint): Int {
        val r = floor(p.lat / CELL).toInt() - lat0; val c = floor(p.lon / CELL).toInt() - lon0
        if (r < 0 || r >= rowStart.size - 1 || c < 0 || c >= width) return 0
        val i = java.util.Arrays.binarySearch(ends, rowStart[r], rowStart[r + 1], c + 1)
        return vals.getOrElse(if (i >= 0) i else -i - 1) { 0 }
    }

    /** nível do quadrado onde está o ponto; 0 = fora dos estados mapeados */
    fun level(p: GeoPoint): Int = value(p) and 7

    fun city(p: GeoPoint): CityRisk? = cities.getOrNull((value(p) shr 3) - 1)

    /** quadrados de nível alto ou muito alto: centro e nível (vão para o cálculo da rota) */
    val hot: List<Pair<GeoPoint, Int>> by lazy {
        val out = ArrayList<Pair<GeoPoint, Int>>()
        for (r in 0 until rowStart.size - 1) {
            var c = 0
            for (i in rowStart[r] until rowStart[r + 1]) {
                val l = vals[i] and 7
                if (l >= 4) for (x in c until ends[i]) out.add(GeoPoint((lat0 + r + 0.5) * CELL, (lon0 + x + 0.5) * CELL) to l)
                c = ends[i]
            }
        }
        out
    }

    /** cidades na ordem em que a rota passa (juntando idas e vindas na divisa) */
    fun crossings(route: RouteResult): List<CityCrossing> {
        val km = LinkedHashMap<CityRisk, DoubleArray>()
        eachStep(route) { p, m, _, _ ->
            val v = value(p); val c = cities.getOrNull((v shr 3) - 1) ?: return@eachStep
            val a = km.getOrPut(c) { DoubleArray(2) }
            a[0] += m / 1000; if (v and 7 >= 4) a[1] += m / 1000
        }
        return km.filter { it.value[0] >= 0.3 }.map { CityCrossing(it.key, it.value[0], it.value[1]) }
    }

    /** metros da rota em RUA dentro de quadrado de risco alto (4 vale metade do 5); rodovia não conta, como no motor */
    fun exposure(route: RouteResult): Double {
        var s = 0.0
        eachStep(route) { p, m, _, i -> if (route.street.getOrElse(i) { true }) when (level(p)) { 5 -> s += m; 4 -> s += m / 2 } }
        return s
    }

    /**
     * Onde a rota entra em área de risco MUITO alto que dure pelo menos 1 km, uma vez por cidade
     * (na Baixada seriam avisos a cada esquina). A partir de [fromM]: já dentro da área, a entrada é ali mesmo.
     */
    fun entries(route: RouteResult, fromM: Double = 0.0): List<Pair<Double, CityRisk>> {
        val out = ArrayList<Pair<Double, CityRisk>>()
        var from = 0.0; var len = 0.0; var where: CityRisk? = null
        eachStep(route) { p, m, at, _ ->
            if (at < fromM) return@eachStep
            val c = if (level(p) == 5) city(p) else null
            if (c !== where) { where = c; from = at; len = 0.0 } // de uma cidade perigosa para outra conta de novo
            len += m
            if (c != null && len >= 1000 && out.none { it.second === c }) out.add(from to c)
        }
        return out
    }

    /** a rota em passos de até 300 m: num trecho reto de rodovia os pontos ficam a quilômetros um do outro */
    private inline fun eachStep(route: RouteResult, f: (GeoPoint, Double, Double, Int) -> Unit) {
        val pts = route.points
        for (i in 1 until pts.size) {
            val m = route.cumDist[i] - route.cumDist[i - 1]
            val n = (m / 300).toInt() + 1
            for (k in 0 until n) {
                val t = (k + 0.5) / n; val a = pts[i - 1]; val b = pts[i]
                f(GeoPoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t), m / n, route.cumDist[i - 1] + m * t, i)
            }
        }
    }

    /** cidade pelo nome dito ("Caxias" acha "Duque de Caxias"); no empate, a maior em número de casos */
    fun find(q: String): CityRisk? {
        val k = norm(q); if (k.length < 3) return null
        return cities.filter { norm(it.name) == k }.maxByOrNull { it.robberies }
            ?: cities.filter { " ${norm(it.name)} ".contains(" $k ") }.maxByOrNull { it.robberies }
            ?: cities.filter { " $k ".contains(" ${norm(it.name)} ") }.maxByOrNull { it.name.length }
    }

    /** Cidades cujo nome começa como o texto (busca sem internet), as maiores primeiro. */
    fun startingWith(q: String): List<CityRisk> {
        val k = norm(q); if (k.length < 3) return emptyList()
        return cities.filter { norm(it.name).startsWith(k) }.sortedWith(compareByDescending<CityRisk> { norm(it.name) == k }.thenByDescending { it.robberies }).take(8)
    }

    companion object {
        const val CELL = 0.01

        fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
            .replace(Regex("[^a-z0-9]+"), " ").trim()

        fun parseCities(lines: Sequence<String>): List<CityRisk> = lines
            .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("ibge") }
            .map { l ->
                val c = l.split(';')
                CityRisk(c[1], c[2], c[3].toInt(), c[4].toInt(), c[5].toInt(), c[6].toIntOrNull(), c[7].toInt(), c[9] == "R",
                    GeoPoint(c[10].toDouble(), c[11].toDouble()))
            }.toList()
    }
}

object RiskMap {
    @Volatile var grid: RiskGrid? = null; private set

    fun load(ctx: Context) {
        val cities = ctx.assets.open("risco_cidades.csv").bufferedReader().useLines { RiskGrid.parseCities(it) }
        grid = ctx.assets.open("risco_grade.bin").use { RiskGrid(it, cities) }
    }
}
