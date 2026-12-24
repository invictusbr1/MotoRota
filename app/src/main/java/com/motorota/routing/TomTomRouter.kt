package com.motorota.routing

import com.motorota.data.Http
import com.motorota.data.KnownRisk
import com.motorota.data.Keys
import com.motorota.data.UrbanZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.cos

/**
 * Rotas pelo mapa da TomTom (online). O mapa deles é atualizado toda semana com dados de
 * frota/GPS, então pega obra nova, rotatória nova e mão invertida bem antes do OpenStreetMap.
 * Sem internet, o app volta para o BRouter (mapa offline).
 */
object TomTomRouter {
    private const val MAX_AREAS = 10 // limite da TomTom

    /**
     * Sempre "car": o modo moto da TomTom (beta) trata trechos da BR-040 como proibidos para motos. Medido em 23/12/2026:
     * Caxias-Petrópolis dava 341 km de moto e 54 km de carro. As ruas são as mesmas.
     */
    private const val TRAVEL = "car"

    /** A chave grátis aceita poucas consultas por segundo; os 3 modos juntos passavam do limite (429). */
    private fun ask(url: String, method: String = "GET", body: String? = null, connectTimeoutMs: Int = 10_000, readTimeoutMs: Int = 15_000): com.motorota.data.HttpResult {
        fun go() = Http.request(url, method, body = body, connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs)
        return go().let { if (it.code == 429) { Thread.sleep(700); go() } else it }
    }

    val available get() = Keys.tomtom.isNotBlank()

    suspend fun route(
        points: List<GeoPoint>,
        mode: Mode,
        risks: List<RiskArea>,
        known: List<KnownRisk>,
        zones: List<UrbanZone>,
    ): RouteResult = withContext(Dispatchers.IO) {
        val circles = ArrayList<Triple<GeoPoint, Double, Int>>() // centro, raio, prioridade
        risks.forEach { circles.add(Triple(it.point, it.radiusM.toDouble(), 0)) }
        if (mode != Mode.RAPIDA) known.filter { it.avoid }.forEach { circles.add(Triple(it.point, it.radiusM.toDouble(), 1)) }
        if (mode == Mode.SEGURA) zones.filter { it.dense }.forEach { circles.add(Triple(it.point, it.radiusM, 2)) }
        val areas = pickAreas(points, circles)

        val avoid = when (mode) {
            Mode.RAPIDA -> emptyList()
            else -> listOf("unpavedRoads")
        }
        val res = call(points, avoid, listOf("speedLimit", "motorway", "unpaved", "lanes"), areas)
        if (!res.ok) {
            Http.report("rota-tomtom", "HTTP ${res.code} ${res.reason()} ${res.text.take(300)}")
            throw RouteException("TomTom: ${res.reason()}")
        }
        parse(mode, res.text)
    }

    /**
     * Segurança primeiro: o caminho vem do motor de segurança (BRouter, que desvia de favelas,
     * zonas urbanas densas e trechos de risco). Aqui a TomTom só "redesenha" ESSE MESMO caminho no
     * mapa novo dela (pega rotatória nova, obra, mão invertida). Se o desenho dela sair do caminho
     * seguro, ou passar mais por área de risco, é descartado e fica o do BRouter.
     */
    suspend fun refine(
        points: List<GeoPoint>,
        base: RouteResult,
        risks: List<RiskArea>,
        known: List<KnownRisk>,
        zones: List<UrbanZone>,
    ): RouteResult? = withContext(Dispatchers.IO) {
        if (base.points.size < 2) return@withContext null
        val total = base.cumDist.last()
        // viagem longa: a TomTom não segue bem o caminho (desvia dezenas de km); o mapa novo importa mais na cidade
        if (total > 200_000) return@withContext null
        val step = maxOf(150.0, total / 350)
        val sup = ArrayList<GeoPoint>()
        var next = 0.0
        for (i in base.points.indices) {
            if (base.cumDist[i] >= next) { sup.add(base.points[i]); next = base.cumDist[i] + step }
        }
        if (sup.last() != base.points.last()) sup.add(base.points.last())
        val body = JSONObject().put(
            "supportingPoints",
            JSONArray().apply { sup.forEach { put(JSONObject().put("latitude", it.lat).put("longitude", it.lon)) } },
        ).toString()
        // com pontos de apoio a TomTom não aceita paradas no meio; o caminho já passa por elas
        val locs = listOf(points.first(), points.last()).joinToString(":") { String.format(Locale.US, "%.6f,%.6f", it.lat, it.lon) }
        val res = ask(
            "https://api.tomtom.com/routing/1/calculateRoute/$locs/json?key=${Keys.tomtom}" +
                "&travelMode=$TRAVEL&routeType=fastest&traffic=true&instructionsType=coded&language=pt-BR" +
                "&routeRepresentation=polyline&computeTravelTimeFor=none&sectionType=speedLimit&sectionType=motorway&sectionType=unpaved&sectionType=lanes",
            "POST", body = body, connectTimeoutMs = 4_000, readTimeoutMs = 6_000,
        )
        if (!res.ok) {
            Http.report("rota-tomtom", "refino HTTP ${res.code} ${res.reason()} ${res.text.take(300)}")
            return@withContext null
        }
        val r = parse(base.mode, res.text)
        val why = if (crosses(r, risks)) "passa por área bloqueada" else if (moreStreets(base, r)) "entra em rua" else rejectReason(base, r, known, zones)
        if (why != null) {
            Http.report("rota-tomtom", "refino descartado (${base.mode.label}): $why")
            return@withContext null
        }
        // mantém as estatísticas de piso do motor seguro (paralelepípedo etc.) quando a TomTom não informa
        withJunctions(r, base).copy(badPavingM = base.badPavingM, unpavedM = maxOf(r.unpavedM, base.unpavedM), note = base.note)
    }

    /**
     * Conserta "volta esquisita": quando o mapa offline está desatualizado (ex.: pista nova da Serra
     * das Araras, viaduto novo, obra), o BRouter acha que a rodovia está interrompida e manda sair
     * por estrada vicinal e voltar mais à frente. Aqui o app procura esses laços (anda muito para
     * chegar perto de onde já estava), pergunta à TomTom o caminho direto só naquele trecho e troca,
     * se for bem mais curto e não passar mais por área de risco.
     */
    suspend fun fixDetours(
        points: List<GeoPoint>,
        base: RouteResult,
        risks: List<RiskArea>,
        known: List<KnownRisk>,
        zones: List<UrbanZone>,
        corridors: List<com.motorota.data.Corridor>,
    ): RouteResult = withContext(Dispatchers.IO) {
        if (base.points.size < 10) return@withContext base
        val t0 = System.currentTimeMillis()
        // 1) caminho da própria TomTom (mapa novo) para comparar
        val locs = points.joinToString(":") { String.format(Locale.US, "%.6f,%.6f", it.lat, it.lon) }
        val res = ask(
            "https://api.tomtom.com/routing/1/calculateRoute/$locs/json?key=${Keys.tomtom}" +
                "&travelMode=$TRAVEL&routeType=fastest&traffic=false&instructionsType=coded&language=pt-BR" +
                "&routeRepresentation=polyline&computeTravelTimeFor=none&sectionType=speedLimit&sectionType=motorway&sectionType=lanes",
            connectTimeoutMs = 4_000, readTimeoutMs = 6_000,
        )
        if (!res.ok) {
            Http.report("rota-desvio", "TomTom HTTP ${res.code} ${res.reason()}")
            return@withContext base
        }
        val tt = parse(base.mode, res.text)

        val stopIdx = points.drop(1).dropLast(1).map { st -> base.points.indices.minBy { base.points[it].distanceTo(st) } }

        // 2) se o caminho do mapa novo for tão seguro quanto o do motor de segurança, usa ele inteiro
        //    (mapa atualizado: obra, pista nova, viaduto). Se passar mais por área de risco, fica o seguro.
        val margin = when (base.mode) { Mode.SEGURA -> 150.0; Mode.DESEMPENHO -> 600.0; Mode.RAPIDA -> 2500.0 }
        val rBase = risky(base, known, zones, corridors)
        val rTt = risky(tt, known, zones, corridors)
        val blockedHit = crosses(tt, risks)
        // os dois caminhos são praticamente iguais: fica o do mapa offline (desenhado em cima das mesmas
        // ruas do mapa da tela, sem linha "fora da pista"), só com as placas da TomTom nas manobras
        if (sameWay(base, tt)) {
            Http.report("rota-desvio", "${base.mode.label}: caminhos iguais, mantém o desenho do mapa com as placas da TomTom")
            return@withContext enrichHints(base, tt)
        }
        val streets = moreStreets(base, tt)
        if (!blockedHit && !streets && rTt <= rBase + margin && tt.cumDist.last() <= base.cumDist.last() * 1.15) {
            Http.report(
                "rota-desvio",
                "${base.mode.label}: usou mapa novo inteiro (${tt.distanceM / 1000} km, risco ${rTt.toInt()} m) " +
                    "no lugar do offline (${base.distanceM / 1000} km, risco ${rBase.toInt()} m)",
            )
            return@withContext withJunctions(tt, base).copy(note = base.note)
        }

        // 3) janelas de ~25 km: onde o caminho offline "enrola" (anda bem mais que a distância em linha reta),
        //    pergunta à TomTom o caminho entre o início e o fim da janela e troca se for bem mais curto e não mais arriscado.
        val n = base.points.size
        val starts = ArrayList<Int>()
        var nextStart = 0.0
        for (i in 0 until n) if (base.cumDist[i] >= nextStart) { starts.add(i); nextStart = base.cumDist[i] + 8_000 }
        data class Fix(val a: Int, val b: Int, val seg: RouteResult, val saved: Double)
        val fixes = ArrayList<Fix>()
        var asked = 0
        // as janelas que mais "enrolam" primeiro (no máximo 12 consultas por rota)
        val cands = starts.mapNotNull { a ->
            var b = a
            while (b < n - 1 && base.cumDist[b] - base.cumDist[a] < 25_000) b++
            val along = base.cumDist[b] - base.cumDist[a]
            val straight = base.points[a].distanceTo(base.points[b])
            if (along < 3_000 || along < straight * 1.22) null else Triple(a, b, along / straight.coerceAtLeast(1.0))
        }.sortedByDescending { it.third }.take(12)
        for ((a, b, _) in cands) {
            if (System.currentTimeMillis() - t0 > 8_000) break // internet ruim: o piloto não espera 12 consultas
            val along = base.cumDist[b] - base.cumDist[a]
            if (fixes.any { a < it.b && b > it.a }) continue
            if (stopIdx.any { it in a..b }) continue // atalho da janela pularia a parada
            asked++
            val seg = windowRoute(base.mode, base.points[a], base.points[b]) ?: continue
            val newLen = seg.cumDist.last()
            val saved = along - newLen
            if (newLen > along * 0.85 || saved < 1_500) continue
            val worse = risky(seg, known, zones, corridors) > risky(slice(base, a, b), known, zones, corridors) + 200 ||
                crosses(seg, risks) || moreStreets(slice(base, a, b), seg)
            Http.report(
                "rota-desvio",
                String.format(Locale.US, "janela em %.5f,%.5f: offline %.1f km x novo %.1f km%s",
                    base.points[a].lat, base.points[a].lon, along / 1000, newLen / 1000, if (worse) " (mais risco ou rua: mantida)" else " (trocada)"),
            )
            if (!worse) fixes.add(Fix(a, b, seg, saved))
        }
        var out = base
        for (f in fixes.sortedByDescending { it.a }) out = splice(out, f.a, f.b, f.seg)
        Http.report("rota-desvio", "${base.mode.label}: mapa novo inteiro recusado (risco ${rTt.toInt()} x ${rBase.toInt()} m, " +
            "${tt.distanceM / 1000} x ${base.distanceM / 1000} km${if (streets) ", entra em rua" else ""}); " +
            "$asked janelas conferidas, ${fixes.size} trocadas")
        enrichHints(out, tt) // onde os dois passam pela mesma pista, a placa e as faixas valem
    }

    /**
     * Trechos lentos AGORA em cima da rota, a partir de [fromM] e por até 60 km. A TomTom refaz o mesmo caminho
     * (pontos de apoio) e diz de onde até onde está lento, já no sentido certo da pista. null = sem resposta.
     */
    suspend fun jams(route: RouteResult, fromM: Double): List<JamSegment>? = withContext(Dispatchers.IO) {
        val total = route.cumDist.last()
        val toM = minOf(total, fromM + 60_000)
        if (!available || toM - fromM < 500) return@withContext emptyList()
        val way = route.between(fromM, toM)
        val sup = ArrayList<GeoPoint>(); var acc = 0.0; var next = 0.0
        for (i in way.indices) {
            if (i > 0) acc += way[i - 1].distanceTo(way[i])
            if (acc >= next) { sup.add(way[i]); next = acc + 200 }
        }
        val body = JSONObject().put("supportingPoints", JSONArray().apply {
            sup.forEach { put(JSONObject().put("latitude", it.lat).put("longitude", it.lon)) }
        }).toString()
        val (a, b) = way.first() to way.last()
        val res = ask(
            "https://api.tomtom.com/routing/1/calculateRoute/" +
                String.format(Locale.US, "%.6f,%.6f:%.6f,%.6f", a.lat, a.lon, b.lat, b.lon) +
                "/json?key=${Keys.tomtom}&travelMode=car&routeType=fastest&traffic=true&sectionType=traffic&computeTravelTimeFor=none",
            "POST", body = body, readTimeoutMs = 12_000,
        )
        if (!res.ok) { Http.report("transito-rota", "HTTP ${res.code} ${res.reason()}"); return@withContext null }
        runCatching {
            val r = JSONObject(res.text).getJSONArray("routes").getJSONObject(0)
            val pts = ArrayList<GeoPoint>(); val legs = r.getJSONArray("legs")
            for (l in 0 until legs.length()) {
                val lp = legs.getJSONObject(l).getJSONArray("points")
                for (i in 0 until lp.length()) lp.getJSONObject(i).let { pts.add(GeoPoint(it.getDouble("latitude"), it.getDouble("longitude"))) }
            }
            val ss = r.optJSONArray("sections") ?: JSONArray()
            val raw = (0 until ss.length()).map { ss.getJSONObject(it) }.filter { it.optString("sectionType") == "TRAFFIC" }
                .map { Triple(it.getInt("startPointIndex"), it.getInt("endPointIndex"), it.optInt("magnitudeOfDelay")) }
            placeJams(route, pts, raw, fromM).also { Http.report("transito-rota", "${raw.size} trechos lentos, ${it.size} na rota") }
        }.getOrElse { Http.report("transito-rota", "resposta estranha: $it"); null }
    }

    /** Leva os trechos (índices de [pts], desenho da TomTom) para metros da rota do app; fora da mesma pista (40 m), descarta. */
    internal fun placeJams(route: RouteResult, pts: List<GeoPoint>, raw: List<Triple<Int, Int, Int>>, fromM: Double): List<JamSegment> {
        var hint = route.cumDist.indexOfFirst { it >= fromM }.coerceAtLeast(0)
        val pos = DoubleArray(pts.size) { i ->
            val (d, at) = nearest(route.points, pts[i], hint)
            if (d > 40) Double.NaN else {
                hint = at
                val j = (at + 1).coerceAtMost(route.points.size - 1)
                (route.cumDist[at] + route.points[at].distanceTo(pts[i])).coerceAtMost(route.cumDist[j])
            }
        }
        val out = ArrayList<JamSegment>()
        for ((a, b, delay) in raw.sortedBy { it.first }) {
            val on = (a..b).mapNotNull { i -> pos.getOrNull(i)?.takeIf { !it.isNaN() } }
            if (delay !in 1..3 || on.size < 2 || on.size < (b - a + 1) * 0.7) continue
            val s = JamSegment(on.min(), on.max(), delay)
            val drawn = (a until b).sumOf { pts[it].distanceTo(pts[it + 1]) }
            if (s.toM - s.fromM > drawn * 1.3 + 100) continue // caiu em outra passagem da rota
            val last = out.lastOrNull()
            if (last != null && last.level == s.level && s.fromM - last.toM < 60) out[out.size - 1] = last.copy(toM = maxOf(last.toM, s.toM))
            else out.add(s)
        }
        return out
    }

    private val windowCache = java.util.concurrent.ConcurrentHashMap<String, RouteResult>()

    /** Caminho da TomTom entre dois pontos (com cache: os 3 modos costumam ter as mesmas janelas). */
    private fun windowRoute(mode: Mode, pa: GeoPoint, pb: GeoPoint): RouteResult? {
        val key = String.format(Locale.US, "%.4f,%.4f:%.4f,%.4f", pa.lat, pa.lon, pb.lat, pb.lon)
        windowCache[key]?.let { return it.copy(mode = mode) }
        val url = "https://api.tomtom.com/routing/1/calculateRoute/" +
            String.format(Locale.US, "%.6f,%.6f:%.6f,%.6f", pa.lat, pa.lon, pb.lat, pb.lon) +
            "/json?key=${Keys.tomtom}&travelMode=car&routeType=fastest&traffic=false&instructionsType=coded" +
            "&language=pt-BR&routeRepresentation=polyline&computeTravelTimeFor=none&sectionType=speedLimit&sectionType=motorway&sectionType=lanes"
        val res = ask(url, connectTimeoutMs = 4_000, readTimeoutMs = 5_000)
        if (!res.ok) return null
        val r = runCatching { parse(mode, res.text) }.getOrNull() ?: return null
        if (windowCache.size > 200) windowCache.clear()
        windowCache[key] = r
        return r
    }

    /** 95% do caminho da TomTom passa a menos de 60 m do caminho offline e a distância difere < 4% */
    private fun sameWay(base: RouteResult, tt: RouteResult): Boolean {
        val lb = base.cumDist.last(); val lt = tt.cumDist.last()
        if (lt < lb * 0.96 || lt > lb * 1.04) return false
        var n = 0; var near = 0; var hint = 0; var next = 0.0
        for (i in tt.points.indices) {
            if (tt.cumDist[i] < next) continue
            next = tt.cumDist[i] + 100
            val (d, at) = nearest(base.points, tt.points[i], hint)
            hint = at; n++
            if (d < 60) near++
        }
        return n > 0 && near >= n * 0.95
    }

    /** O caminho novo troca rodovia/avenida por rua? Compara só onde os dois se separam (tolera 500 m: alças e acessos). */
    internal fun moreStreets(base: RouteResult, new: RouteResult): Boolean =
        streetsAway(new, base) > streetsAway(base, new) + 500

    /** metros de rua de [r] a mais de 60 m do caminho [other] */
    private fun streetsAway(r: RouteResult, other: RouteResult): Double =
        (1 until r.street.size).filter { r.street[it] }.sumOf { i ->
            val a = r.points[i - 1]; val b = r.points[i]
            val mid = GeoPoint((a.lat + b.lat) / 2, (a.lon + b.lon) / 2)
            val near = (1 until other.points.size).any { segDist(mid, other.points[it - 1], other.points[it]) < 60 }
            if (near) 0.0 else r.cumDist[i] - r.cumDist[i - 1]
        }

    private fun risky(r: RouteResult, known: List<KnownRisk>, zones: List<UrbanZone>, corridors: List<com.motorota.data.Corridor>): Double =
        maxOf(exposure(r, known, zones), com.motorota.data.RiskMap.grid?.takeIf { zones.isNotEmpty() }?.exposure(r) ?: 0.0) + runCatching { com.motorota.data.Corridors.hits(r, corridors).sumOf { it.lengthM } }.getOrDefault(0.0)

    private fun slice(r: RouteResult, a: Int, b: Int): RouteResult {
        val pts = r.points.subList(a, b + 1)
        val cum = DoubleArray(pts.size) { r.cumDist[a + it] - r.cumDist[a] }
        return r.copy(points = pts, cumDist = cum, cumTime = FloatArray(pts.size), hints = emptyList(), speedLimits = emptyList(),
            junctions = emptyList(), lanes = emptyList(),
            street = r.street.copyOfRange(a, b + 1))
    }

    /** Troca os pontos a..b da rota pelo trecho novo, refazendo distâncias, tempos, manobras e limites. */
    private fun splice(r: RouteResult, a: Int, b: Int, seg: RouteResult): RouteResult {
        val pts = ArrayList<GeoPoint>(r.points.size)
        pts.addAll(r.points.subList(0, a + 1))
        pts.addAll(seg.points.drop(1))
        val joinB = pts.size - 1
        pts.addAll(r.points.subList(b + 1, r.points.size))
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        val tA = r.cumTime[a]
        val tSeg = seg.cumTime.last()
        val tOld = r.cumTime[b] - r.cumTime[a]
        val time = FloatArray(pts.size)
        for (i in pts.indices) {
            time[i] = when {
                i <= a -> r.cumTime[i]
                i <= joinB -> tA + seg.cumTime[(i - a).coerceAtMost(seg.cumTime.size - 1)]
                else -> r.cumTime[i - joinB + b] - tOld + tSeg
            }
        }
        val idxShift = joinB - b
        val hints = r.hints.filter { it.index <= a } +
            seg.hints.filter { it.index > 0 }.map { it.copy(index = it.index + a) } +
            r.hints.filter { it.index > b }.map { it.copy(index = it.index + idxShift) }
        val dA = r.cumDist[a]
        val dDelta = cum[joinB] - r.cumDist[b]
        val dB = r.cumDist[b]
        // limites que cruzam a borda do trecho trocado: guarda a parte de fora (antes sumiam inteiros)
        val limits = r.speedLimits.filter { it.startM < dA }.map { it.copy(endM = minOf(it.endM, dA)) } +
            seg.speedLimits.map { SpeedSegment(it.startM + dA, it.endM + dA, it.kmh) } +
            r.speedLimits.filter { it.endM > dB }.map { SpeedSegment(maxOf(it.startM, dB) + dDelta, it.endM + dDelta, it.kmh) }
        return r.copy(
            points = pts, cumDist = cum, cumTime = time,
            distanceM = cum.last().toInt(), timeS = time.last().toInt(),
            hints = hints, speedLimits = limits.sortedBy { it.startM },
            junctions = r.junctions.filter { it.index <= a } + r.junctions.filter { it.index > b }.map { it.copy(index = it.index + idxShift) },
            lanes = r.lanes.filter { it.atM < dA } + seg.lanes.map { it.copy(atM = it.atM + dA) } +
                r.lanes.filter { it.atM > dB }.map { it.copy(atM = it.atM + dDelta) },
            street = r.street.copyOfRange(0, a + 1) + seg.street.drop(1) + r.street.drop(b + 1),
        )
    }

    /** null = o desenho novo segue o caminho seguro; senão, o motivo de descartar. */
    private fun rejectReason(base: RouteResult, r: RouteResult, known: List<KnownRisk>, zones: List<UrbanZone>): String? {
        val lb = base.cumDist.last(); val lr = r.cumDist.last()
        if (lr > lb * 1.12 + 500 || lr < lb * 0.85) return "distância ${lr.toInt()} m x ${lb.toInt()} m"
        // amostra o novo traçado a cada ~150 m e mede a distância até o caminho seguro
        var far = 0; var n = 0; var worst = 0.0
        var hint = 0
        var next = 0.0
        for (i in r.points.indices) {
            if (r.cumDist[i] < next) continue
            next = r.cumDist[i] + 150
            val (d, at) = nearest(base.points, r.points[i], hint)
            hint = at
            n++
            if (d > 300) far++
            if (d > worst) worst = d
        }
        if (worst > 1200) return "saiu ${worst.toInt()} m do caminho seguro"
        if (n > 0 && far * 100 / n > 3) return "$far de $n pontos fora do caminho seguro"
        val exp0 = exposure(base, known, zones); val exp1 = exposure(r, known, zones)
        if (exp1 > exp0 + 300) return "mais ${(exp1 - exp0).toInt()} m dentro de área de risco"
        return null
    }

    /** distância até o ponto mais próximo do caminho, procurando perto do último achado (é tudo na mesma ordem) */
    private fun nearest(path: List<GeoPoint>, p: GeoPoint, hint: Int): Pair<Double, Int> {
        var best = Double.MAX_VALUE; var at = hint
        val from = (hint - 400).coerceAtLeast(0); val to = (hint + 3000).coerceAtMost(path.size - 1)
        fun scan(a: Int, b: Int) {
            for (j in a until b) {
                val d = segDist(p, path[j], path[j + 1])
                if (d < best) { best = d; at = j }
            }
        }
        scan(from, to)
        if (best > 2000) scan(0, path.size - 1) // perdeu a referência: procura no caminho todo
        return best to at
    }

    /** A linha entra em alguma área bloqueada? Mede cada trecho: um trecho longo cruza o círculo com as duas pontas fora. */
    private fun crosses(r: RouteResult, risks: List<RiskArea>): Boolean =
        risks.any { a -> (0 until r.points.size - 1).any { i -> segDist(a.point, r.points[i], r.points[i + 1]) < a.radiusM } }

    private fun segDist(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val kx = 111_320 * cos(Math.toRadians(p.lat))
        val ax = (a.lon - p.lon) * kx; val ay = (a.lat - p.lat) * 110_540
        val bx = (b.lon - p.lon) * kx; val by = (b.lat - p.lat) * 110_540
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 > 0) (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0) else 0.0
        val x = ax + t * dx; val y = ay + t * dy
        return kotlin.math.sqrt(x * x + y * y)
    }

    /** metros rodados dentro de áreas críticas conhecidas e zonas urbanas densas */
    fun exposure(r: RouteResult, known: List<KnownRisk>, zones: List<UrbanZone>): Double {
        val areas = known.filter { it.avoid }
        val circles = zones.filter { it.dense }.map { it.point to it.radiusM * 0.6 }
        if (circles.isEmpty() && areas.isEmpty()) return 0.0
        var m = 0.0
        for (i in 1 until r.points.size) {
            val p = r.points[i]
            if (circles.any { (c, rad) -> p.distanceTo(c) < rad } || areas.any { it.near(p) && it.contains(p) }) m += r.cumDist[i] - r.cumDist[i - 1]
        }
        return m
    }

    private fun call(
        points: List<GeoPoint>,
        avoid: List<String>,
        sections: List<String>,
        areas: List<Pair<GeoPoint, GeoPoint>>,
    ): com.motorota.data.HttpResult {
        val locs = points.joinToString(":") { String.format(Locale.US, "%.6f,%.6f", it.lat, it.lon) }
        val q = StringBuilder("https://api.tomtom.com/routing/1/calculateRoute/$locs/json?key=${Keys.tomtom}")
        q.append("&travelMode=$TRAVEL&routeType=fastest&traffic=true&instructionsType=coded&language=pt-BR")
        q.append("&routeRepresentation=polyline&computeTravelTimeFor=none")
        avoid.forEach { q.append("&avoid=$it") }
        sections.forEach { q.append("&sectionType=$it") }
        val body = if (areas.isEmpty()) null else JSONObject().put(
            "avoidAreas",
            JSONObject().put(
                "rectangles",
                JSONArray().apply {
                    areas.forEach { (sw, ne) ->
                        put(
                            JSONObject()
                                .put("southWestCorner", JSONObject().put("latitude", sw.lat).put("longitude", sw.lon))
                                .put("northEastCorner", JSONObject().put("latitude", ne.lat).put("longitude", ne.lon)),
                        )
                    }
                },
            ),
        ).toString()
        return ask(q.toString(), if (body != null) "POST" else "GET", body = body, readTimeoutMs = 20_000)
    }

    /** Até 10 retângulos, os mais próximos do caminho; nunca um que cubra a partida, paradas ou destino. */
    private fun pickAreas(points: List<GeoPoint>, circles: List<Triple<GeoPoint, Double, Int>>): List<Pair<GeoPoint, GeoPoint>> {
        if (circles.isEmpty()) return emptyList()
        fun distToPath(p: GeoPoint): Double {
            var best = Double.MAX_VALUE
            for (i in 0 until points.size - 1) {
                val a = points[i]; val b = points[i + 1]
                // aproximação plana, suficiente para ordenar
                val kx = 111_320 * cos(Math.toRadians(p.lat))
                val ax = (a.lon - p.lon) * kx; val ay = (a.lat - p.lat) * 110_540
                val bx = (b.lon - p.lon) * kx; val by = (b.lat - p.lat) * 110_540
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 > 0) (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                val x = ax + t * dx; val y = ay + t * dy
                best = minOf(best, kotlin.math.sqrt(x * x + y * y))
            }
            return best
        }
        val pathLen = (0 until points.size - 1).sumOf { points[it].distanceTo(points[it + 1]) }
        val maxOff = (pathLen * 0.25).coerceIn(3_000.0, 40_000.0)
        return circles
            .filter { (c, r, _) -> points.none { it.distanceTo(c) < r + 150 } }
            .map { it to distToPath(it.first) - it.second }
            .filter { it.second < maxOff }
            .sortedWith(compareBy({ it.first.third }, { it.second }))
            .take(MAX_AREAS)
            .map { (c, _) ->
                val (p, r) = c.first to c.second
                val dLat = r / 110_540
                val dLon = r / (111_320 * cos(Math.toRadians(p.lat)))
                GeoPoint(p.lat - dLat, p.lon - dLon) to GeoPoint(p.lat + dLat, p.lon + dLon)
            }
    }

    private fun parse(mode: Mode, json: String): RouteResult {
        val route = JSONObject(json).getJSONArray("routes").getJSONObject(0)
        val summary = route.getJSONObject("summary")
        val pts = ArrayList<GeoPoint>()
        val legs = route.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val lp = legs.getJSONObject(l).getJSONArray("points")
            for (i in 0 until lp.length()) {
                val o = lp.getJSONObject(i)
                pts.add(GeoPoint(o.getDouble("latitude"), o.getDouble("longitude")))
            }
        }
        if (pts.size < 2) throw RouteException("A partida e o destino são o mesmo lugar.")
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        val total = cum.last().coerceAtLeast(1.0)
        val timeS = summary.optInt("travelTimeInSeconds")
        // tempo real em cada manobra (a TomTom informa): entre elas, reparte pela distância.
        // Antes era velocidade única na viagem toda: 90 km de rodovia + 10 km de cidade davam ETA errado.
        val anchors = sortedMapOf(0 to 0.0, pts.size - 1 to timeS.toDouble())
        route.optJSONObject("guidance")?.optJSONArray("instructions")?.let { ins ->
            for (i in 0 until ins.length()) {
                val o = ins.getJSONObject(i)
                if (o.has("pointIndex") && o.has("travelTimeInSeconds")) {
                    anchors[o.getInt("pointIndex").coerceIn(0, pts.size - 1)] = o.getDouble("travelTimeInSeconds")
                }
            }
        }
        val times = FloatArray(pts.size)
        val keys = anchors.keys.toList()
        for (k in 0 until keys.size - 1) {
            val a = keys[k]; val b = keys[k + 1]
            val ta = anchors.getValue(a); val tb = maxOf(anchors.getValue(b), ta)
            val span = (cum[b] - cum[a]).takeIf { it > 0 } ?: 1.0
            for (i in a..b) times[i] = (ta + (tb - ta) * (cum[i] - cum[a]) / span).toFloat()
        }

        var motorway = 0.0
        var unpaved = 0.0
        val limits = ArrayList<SpeedSegment>()
        val lanes = ArrayList<LaneSection>()
        // a TomTom não diz o tipo da via: limite até 40 km/h (ou sem limite) fora de rodovia = rua
        val street = BooleanArray(pts.size) { true }
        route.optJSONArray("sections")?.let { s ->
            for (i in 0 until s.length()) {
                val sec = s.getJSONObject(i)
                val a = sec.optInt("startPointIndex").coerceIn(0, pts.size - 1)
                val b = sec.optInt("endPointIndex").coerceIn(0, pts.size - 1)
                val len = cum[b] - cum[a]
                when (sec.optString("sectionType")) {
                    "MOTORWAY" -> { motorway += len; street.fill(false, a + 1, b + 1) }
                    "UNPAVED" -> unpaved += len
                    "LANES" -> lanesOf(sec)?.let { lanes.add(LaneSection(cum[b], it)) }
                    "SPEED_LIMIT" -> {
                        val v = sec.optInt("maxSpeedLimitInKmh", 0)
                        if (v > 0) limits.add(SpeedSegment(cum[a], cum[b], v))
                        if (v > 40) street.fill(false, a + 1, b + 1)
                    }
                }
            }
        }

        val hints = ArrayList<RouteHint>()
        route.optJSONObject("guidance")?.optJSONArray("instructions")?.let { ins ->
            for (i in 0 until ins.length()) {
                val o = ins.getJSONObject(i)
                val cmd = cmdFor(o.optString("maneuver"), o.optInt("turnAngleInDecimalDegrees")) ?: continue
                val idx = o.optInt("pointIndex").coerceIn(0, pts.size - 1)
                hints.add(RouteHint(idx, cmd, if (cmd == 13) o.optInt("roundaboutExitNumber", 0) else 0, signOf(o), o.optInt("turnAngleInDecimalDegrees"), guessOthers(cmd)))
            }
        }

        return RouteResult(
            mode = mode,
            points = pts,
            cumDist = cum,
            cumTime = times,
            distanceM = summary.optInt("lengthInMeters", total.toInt()),
            timeS = timeS,
            highwayPct = ((motorway * 100) / total).toInt(),
            unpavedM = unpaved.toInt(),
            badPavingM = 0,
            hints = hints,
            speedLimits = limits.sortedBy { it.startM },
            source = "TomTom",
            street = street,
            lanes = lanes.sortedBy { it.atM },
        )
    }

    /** "sentido Barra da Tijuca" / "pela Linha Amarela" a partir da placa e do nome da via */
    private fun signOf(o: JSONObject): String {
        val sign = o.optString("signpostText").trim()
        val roads = o.optJSONArray("roadNumbers")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val street = o.optString("street").trim()
        val exit = o.optString("exitNumber").trim()
        val parts = ArrayList<String>()
        if (exit.isNotBlank()) parts.add("saída $exit")
        if (sign.isNotBlank()) parts.add("sentido $sign")
        val via = (roads.firstOrNull()?.let { r -> if (street.isNotBlank() && !street.contains(r)) "$r $street" else r } ?: street).trim()
        if (via.isNotBlank() && !sign.contains(via)) parts.add("pela $via")
        return parts.joinToString(", ").take(70)
    }

    /** as duas rotas CHEGAM nesses pontos na mesma direção? (a mão contrária da rodovia passa a 20 m) */
    private fun sameHeading(a: RouteResult, i: Int, b: RouteResult, j: Int): Boolean {
        fun head(r: RouteResult, k: Int): Double {
            val to = k.coerceIn(1, r.points.size - 1); val p = r.points[to - 1]; val q = r.points[to]
            return Math.toDegrees(kotlin.math.atan2((q.lon - p.lon) * cos(Math.toRadians(p.lat)), q.lat - p.lat))
        }
        val d = kotlin.math.abs(head(a, i) - head(b, j)) % 360
        return minOf(d, 360 - d) < 60
    }

    /** setas pintadas em cada faixa; null = todas servem (não ajuda em nada) */
    private fun lanesOf(sec: JSONObject): List<Lane>? {
        val arr = sec.optJSONArray("lanes") ?: return null
        val out = (0 until arr.length()).map { i ->
            val l = arr.getJSONObject(i)
            val f = l.optString("follow")
            Lane(laneCmd(f.ifBlank { l.optJSONArray("directions")?.optString(0).orEmpty() }), f.isNotBlank())
        }
        return out.takeIf { it.size > 1 && it.any { l -> l.follow } && it.any { l -> !l.follow } }
    }

    private fun laneCmd(d: String) = when (d) {
        "SLIGHT_LEFT" -> 3
        "LEFT" -> 2
        "SHARP_LEFT" -> 4
        "SLIGHT_RIGHT" -> 6
        "RIGHT" -> 5
        "SHARP_RIGHT" -> 7
        "LEFT_U_TURN", "RIGHT_U_TURN" -> 10
        else -> 1
    }

    /** A TomTom não diz as outras pistas, mas "fique à esquerda" só existe se há uma à direita. */
    private fun guessOthers(cmd: Int): List<Branch> = when (cmd) {
        8 -> listOf(Branch(30, 26))
        9 -> listOf(Branch(-30, 26))
        17, 18 -> listOf(Branch(0, 26))
        else -> emptyList()
    }

    /**
     * A rota do mapa offline ganha o que só a TomTom sabe: placa ("sentido Barra") nas manobras do mesmo
     * lugar, faixas da pista e as bifurcações que o motor offline deixou passar caladas.
     */
    fun enrichHints(base: RouteResult, tt: RouteResult): RouteResult {
        val withSign = tt.hints.filter { it.sign.isNotBlank() }
        val signed = base.hints.map { h ->
            if (h.sign.isNotBlank() || h.cmd == 1) return@map h
            val p = base.points[h.index.coerceIn(0, base.points.size - 1)]
            val m = withSign.filter { sameHeading(base, h.index, tt, it.index) }
                .minByOrNull { tt.points[it.index.coerceIn(0, tt.points.size - 1)].distanceTo(p) }
            if (m != null && tt.points[m.index.coerceIn(0, tt.points.size - 1)].distanceTo(p) < 80) h.copy(sign = m.sign) else h
        }
        /** onde o ponto da TomTom cai na rota base, em metros; só na mesma mão */
        fun along(i0: Int): Double? {
            val p = tt.points[i0]
            var best = 30.0; var at: Double? = null
            for (i in 0 until base.points.size - 1) {
                val d = segDist(p, base.points[i], base.points[i + 1])
                if (d < best && sameHeading(base, i + 1, tt, i0)) {
                    best = d
                    at = (base.cumDist[i] + base.points[i].distanceTo(p)).coerceAtMost(base.cumDist[i + 1])
                }
            }
            return at
        }
        val lanes = tt.lanes.mapNotNull { l ->
            val i = tt.cumDist.indexOfFirst { it >= l.atM - 0.1 }
            if (i < 0) null else along(i)?.let { l.copy(atM = it) }
        }
        val extra = tt.hints.filter { it.cmd in FORKS }.mapNotNull { h ->
            val m = along(h.index) ?: return@mapNotNull null
            if (signed.any { kotlin.math.abs(base.cumDist[it.index] - m) < 150 }) return@mapNotNull null
            // só entra se o mapa offline também tem ali uma pista do outro lado: senão a TomTom fala de outro lugar
            val left = h.cmd == 8 || h.cmd == 17
            base.junctions.filter { j ->
                kotlin.math.abs(base.cumDist[j.index] - m) < 60 &&
                    j.others.any { kotlin.math.abs(it.angle) < 80 && (if (left) it.angle > j.angle else it.angle < j.angle) }
            }.minByOrNull { kotlin.math.abs(base.cumDist[it.index] - m) }
                ?.let { h.copy(index = it.index, angle = it.angle, others = it.others) }
        }.distinctBy { it.index }
        return base.copy(hints = (signed + extra).sortedBy { it.index }, lanes = lanes.sortedBy { it.atM })
    }

    private val FORKS = setOf(8, 9, 17, 18)

    /**
     * O contrário: a rota é a da TomTom e ganha os cruzamentos do mapa offline onde os dois caminhos são o
     * mesmo (antes E depois do cruzamento). Assim o desenho mostra as pistas de verdade e dá para contar entradas.
     */
    internal fun withJunctions(tt: RouteResult, base: RouteResult): RouteResult {
        fun near(p: GeoPoint): Int? {
            var best = 15.0; var at: Int? = null
            for (i in 0 until tt.points.size - 1) {
                val d = segDist(p, tt.points[i], tt.points[i + 1])
                if (d < best) { best = d; at = if (p.distanceTo(tt.points[i]) <= p.distanceTo(tt.points[i + 1])) i else i + 1 }
            }
            return at?.takeIf { tt.points[it].distanceTo(p) < 25 }
        }
        val js = base.junctions.mapNotNull { j ->
            val m = base.cumDist[j.index]
            val after = base.points.indices.firstOrNull { base.cumDist[it] >= m + 80 } ?: return@mapNotNull null
            val i = near(base.points[j.index]) ?: return@mapNotNull null
            if ((0 until tt.points.size - 1).none { segDist(base.points[after], tt.points[it], tt.points[it + 1]) < 10 }) null else j.copy(index = i)
        }.sortedBy { it.index }
        val hints = tt.hints.map { h ->
            val left = h.cmd == 8 || h.cmd == 17
            if (h.cmd !in FORKS) return@map h
            js.filter { j ->
                kotlin.math.abs(tt.cumDist[j.index] - tt.cumDist[h.index]) < 50 &&
                    j.others.any { kotlin.math.abs(it.angle) < 80 && (if (left) it.angle > j.angle else it.angle < j.angle) }
            }.minByOrNull { kotlin.math.abs(tt.cumDist[it.index] - tt.cumDist[h.index]) }?.let { h.copy(angle = it.angle, others = it.others) } ?: h
        }
        return tt.copy(junctions = js, hints = hints)
    }

    /** Converte a manobra da TomTom no código usado pelas instruções de voz (padrão BRouter). */
    internal fun cmdFor(m: String, angle: Int = 0): Int? = when (m) {
        "STRAIGHT", "KEEP_STRAIGHT" -> 1
        "TURN_LEFT" -> 2
        "BEAR_LEFT" -> 3
        "SHARP_LEFT" -> 4
        "TURN_RIGHT" -> 5
        "BEAR_RIGHT" -> 6
        "SHARP_RIGHT" -> 7
        "KEEP_LEFT" -> 8
        "KEEP_RIGHT" -> 9
        "MAKE_UTURN", "TRY_MAKE_UTURN" -> 10
        "ROUNDABOUT_CROSS", "ROUNDABOUT_RIGHT", "ROUNDABOUT_LEFT", "ROUNDABOUT_BACK" -> 13
        "MOTORWAY_EXIT_LEFT" -> 17
        "MOTORWAY_EXIT_RIGHT" -> 18
        // sem lado no nome: quem diz é o ângulo (antes "TAKE_EXIT" era ignorado e a saída passava muda)
        "TAKE_EXIT" -> if (angle < 0) 17 else 18
        "ENTRANCE_RAMP", "ENTER_MOTORWAY", "ENTER_FREEWAY", "ENTER_HIGHWAY", "SWITCH_MAIN_ROAD", "SWITCH_PARALLEL_ROAD" ->
            if (angle < -10) 3 else if (angle > 10) 6 else null
        else -> null // DEPART, ARRIVE, WAYPOINT..., saídas da rotatória etc.
    }
}
