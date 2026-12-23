package com.motorota.routing

import android.app.ActivityManager
import android.content.Context
import btools.router.FormatJson
import btools.router.RoutingContext
import btools.router.RoutingEngine
import btools.router.RoutingParamCollector
import com.motorota.nav.Forks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

class RouteException(message: String) : Exception(message)

/**
 * Calcula rotas 100% no celular, offline, com o motor BRouter
 * e o perfil moto.brf (que fica em assets/brouter).
 */
class RouteEngine(private val ctx: Context) {

    val baseDir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "brouter")
    val segmentDir = File(baseDir, "segments4")
    private val profileDir = File(baseDir, "profiles2")
    private val lock = Mutex()

    init {
        segmentDir.mkdirs()
        profileDir.mkdirs()
        for (name in listOf("lookups.dat", "moto.brf")) {
            val target = File(profileDir, name)
            ctx.assets.open("brouter/$name").use { input ->
                val bytes = input.readBytes()
                if (!target.exists() || !target.readBytes().contentEquals(bytes)) {
                    target.writeBytes(bytes)
                }
            }
        }
    }

    fun hasAnyMap(): Boolean = segmentDir.listFiles()?.any { it.name.endsWith(".rd5") } == true

    suspend fun route(
        points: List<GeoPoint>,
        mode: Mode,
        risks: List<RiskArea>,
        known: List<com.motorota.data.KnownRisk> = emptyList(),
        corridors: List<com.motorota.data.Corridor> = emptyList(),
        zones: List<com.motorota.data.UrbanZone> = emptyList(),
    ): RouteResult =
        lock.withLock {
            coroutineScope {
                // trocou de destino / cancelou: para o BRouter na hora (senão ele segura o lock por até 3 min)
                val watcher = launch { try { awaitCancellation() } finally { running?.terminate() } }
                try {
                    withContext(Dispatchers.Default) { routeBlocking(points, mode, risks, known, corridors, zones) }
                } finally {
                    watcher.cancel()
                }
            }
        }

    @Volatile private var running: RoutingEngine? = null

    private fun routeBlocking(
        points: List<GeoPoint>,
        mode: Mode,
        risks: List<RiskArea>,
        known: List<com.motorota.data.KnownRisk>,
        corridors: List<com.motorota.data.Corridor>,
        zones: List<com.motorota.data.UrbanZone>,
    ): RouteResult {
        require(points.size >= 2)
        fun attempt(corridorScale: Double?, reachM: Int = 250): Pair<RoutingEngine, RoutingContext> {
            val collector = RoutingParamCollector()
            val lonlats = points.joinToString("|") { "${it.lon},${it.lat}" }
            val wpList = collector.getWayPointList(lonlats)

            val rc = RoutingContext()
            rc.localFunction = File(profileDir, "moto.brf").absolutePath
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            rc.memoryclass = am.largeMemoryClass.coerceIn(64, 512)

            val params = HashMap<String, String>()
            params["profile:modo"] = mode.code.toString()
            if (reachM != 250) params["profile:waypointCatchingRange"] = reachM.toString()
            val nogos = ArrayList<String>()
            if (risks.isNotEmpty()) {
                // areas marcadas por voces: bloqueio total. No modo Segura a margem e 50% maior.
                val factor = if (mode == Mode.SEGURA) 1.5 else 1.0
                for (rk in risks) {
                    val r = (rk.radiusM * factor).toInt()
                    // se a partida, uma parada ou o destino estiver DENTRO da area, bloqueio total deixaria
                    // a moto "presa" (sem rota para sair/chegar): nesse caso vira area com peso alto.
                    val trapped = points.any { it.distanceTo(rk.point) <= r + 30 }
                    nogos.add("${rk.point.lon},${rk.point.lat},$r" + if (trapped) ",30" else "")
                }
            }
            // areas conhecidas (vem com o app): penalidade por metro rodado DENTRO da area.
            // O perfil (risk_area_factor) faz rodovia/via expressa da borda pagar quase nada,
            // e as ruas internas pagarem tudo. Assim ainda da para chegar se o destino for la dentro.
            // (pesos altos demais distorcem a busca rapida do BRouter: o Segura chegava a sair da
            //  Linha Vermelha por ruas do Fundao. 8/6/4 evitam as ruas internas sem esse efeito.)
            val weight = when (mode) {
                Mode.SEGURA -> 8
                Mode.DESEMPENHO -> 6
                Mode.RAPIDA -> 4
            }
            // com contorno real, o desvio vale só dentro dele: o círculo pegava rua boa em volta e deixava rua ruim de fora
            val avoid = known.filter { it.avoid }
            avoid.filter { it.shape.isEmpty() }.mapTo(nogos) { "${it.point.lon},${it.point.lat},${it.radiusM},$weight" }
            val polys = avoid.flatMap { it.shape }.map { ring -> ring.joinToString(",") { "${it.lon},${it.lat}" } + ",$weight" }
            if (polys.isNotEmpty()) params["polygons"] = polys.joinToString("|")
            if (nogos.isNotEmpty()) params["nogos"] = nogos.joinToString("|")
            // Trechos perigosos + zonas urbanas. Principio: rodovia isolada > rodovia na area urbana
            // > rua de bairro. Rapida = menor tempo (so avisa); Desempenho prefere rodovia por fora;
            // Segura idem, mais forte.
            val modeFactor = when (mode) {
                Mode.SEGURA -> 1.6
                Mode.DESEMPENHO -> 1.0
                Mode.RAPIDA -> 0.0
            }
            if ((corridors.isNotEmpty() || zones.isNotEmpty()) && corridorScale != null && modeFactor > 0) {
                rc.corridors = com.motorota.data.Corridors.index(corridors, modeFactor * corridorScale, zones, com.motorota.data.RiskMap.grid?.hot?.takeIf { zones.isNotEmpty() }.orEmpty())
            }
            collector.setParams(rc, wpList, params)

            val t0 = System.currentTimeMillis()
            val engine = RoutingEngine(null, null, segmentDir, wpList, rc)
            engine.quite = true
            running = engine
            engine.doRun(180_000)
            android.util.Log.i("MotoRota", "rota ${mode.label}: ${System.currentTimeMillis() - t0} ms, trechos=$corridorScale, erro=${engine.errorMessage}")
            return engine to rc
        }
        // O BRouter as vezes nao consegue "refazer" a rota final quando ha custo extra
        // (erro "re-tracking"). Nesse caso tenta com o peso um pouco diferente e, por fim, sem os trechos.
        var (engine, rc) = attempt(1.0)
        var note: String? = null
        if (engine.errorMessage?.contains("not mapped", true) == true) {
            // toque no mato, praia, meio de um parque: vai até a rua mais próxima em vez de recusar
            attempt(1.0, 3000).let { engine = it.first; rc = it.second }
            if (engine.errorMessage == null) note = "Um dos pontos fica fora da rua: a rota vai até a via mais próxima."
        }
        if (engine.errorMessage?.contains("re-tracking") == true) {
            attempt(0.85).let { engine = it.first; rc = it.second }
            if (engine.errorMessage?.contains("re-tracking") == true) {
                attempt(null).let { engine = it.first; rc = it.second }
                note = "⚠️ Rota calculada sem os desvios de segurança (o cálculo não fechou). Confira o caminho."
            }
        } else if (engine.errorMessage?.contains("timeout", true) == true && corridors.isNotEmpty()) {
            // celular mais lento: calcula sem as zonas/trechos (bem mais rapido) e avisa
            attempt(null).let { engine = it.first; rc = it.second }
            if (engine.errorMessage == null) {
                note = "⚠️ O cálculo seguro demorou demais neste celular: esta rota não desvia de áreas urbanas. " +
                    "Tente o modo Segura ou ponha uma parada no meio."
            }
        }

        engine.errorMessage?.let { throw RouteException(translateError(it)) }
        val track = engine.foundTrack ?: throw RouteException("Não foi possível calcular a rota.")
        return parse(mode, FormatJson(rc).format(track)).copy(note = note)
    }

    private fun translateError(msg: String): String = when {
        msg.contains("datafile", true) && msg.contains("not found", true) ->
            "O mapa desta região ainda não foi baixado. Toque em ⬇ Mapas."
        msg.contains("not mapped", true) || msg.contains("position not", true) ->
            "Um dos pontos está longe de qualquer rua. Escolha um ponto mais perto de uma via."
        msg.contains("island", true) || msg.contains("no track found", true) ->
            "Não achei estrada até um dos pontos. Ele pode estar na água, numa ilha ou longe de qualquer via: " +
                "mova ou remova esse ponto (✏️ Editar caminho)."
        msg.contains("timeout", true) || msg.contains("terminated", true) ->
            "O cálculo demorou demais. Tente adicionar uma parada no meio do caminho."
        else -> "Erro ao calcular a rota: $msg"
    }

    private fun parse(mode: Mode, json: String): RouteResult {
        val feature = JSONObject(json).getJSONArray("features").getJSONObject(0)
        val props = feature.getJSONObject("properties")
        val coords = feature.getJSONObject("geometry").getJSONArray("coordinates")

        val pts = ArrayList<GeoPoint>(coords.length())
        for (i in 0 until coords.length()) {
            val c = coords.getJSONArray(i)
            pts.add(GeoPoint(c.getDouble(1), c.getDouble(0)))
        }
        if (pts.size < 2) throw RouteException(
            "A partida e o destino são o mesmo lugar. Adicione uma parada (✏️ Editar caminho) ou escolha outro destino."
        )
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])

        val times = FloatArray(pts.size)
        props.optJSONArray("times")?.let { t ->
            for (i in 0 until minOf(t.length(), pts.size)) times[i] = t.getDouble(i).toFloat()
        }

        // estatisticas por trecho
        var total = 0L
        var highway = 0L
        var unpaved = 0L
        var badPaving = 0L
        val limits = ArrayList<SpeedSegment>()
        val street = BooleanArray(pts.size)
        var at = 1
        props.optJSONArray("messages")?.let { msgs ->
            val header = msgs.getJSONArray(0)
            var iDist = -1
            var iTags = -1
            for (i in 0 until header.length()) {
                when (header.getString(i)) {
                    "Distance" -> iDist = i
                    "WayTags" -> iTags = i
                }
            }
            if (iDist >= 0 && iTags >= 0) {
                for (r in 1 until msgs.length()) {
                    val row = msgs.getJSONArray(r)
                    val d = row.getString(iDist).toLongOrNull() ?: 0
                    val tags = row.getString(iTags)
                    val start = total.toDouble()
                    total += d
                    MAXSPEED.find(tags)?.groupValues?.get(1)?.toIntOrNull()?.let { v ->
                        val last = limits.lastOrNull()
                        if (last != null && last.kmh == v && last.endM == start) {
                            limits[limits.size - 1] = last.copy(endM = total.toDouble())
                        } else limits.add(SpeedSegment(start, total.toDouble(), v))
                    }
                    val local = !MAIN_ROAD.containsMatchIn(tags)
                    while (at < pts.size && (cum[at - 1] + cum[at]) / 2 <= total) street[at++] = local
                    if (HIGHWAY.containsMatchIn(tags)) highway += d
                    if (isUnpaved(tags)) unpaved += d
                    else if (BAD_PAVING.containsMatchIn(tags)) badPaving += d
                }
            }
        }

        val junctions = ArrayList<Junction>()
        props.optJSONArray("junctions")?.let { js ->
            for (i in 0 until js.length()) {
                val j = js.getJSONArray(i)
                junctions.add(Junction(j.getInt(0), j.getInt(1), j.getInt(2), (3 until j.length() - 1 step 2).map { Branch(j.getInt(it), j.getInt(it + 1)) }))
            }
        }

        val hints = ArrayList<RouteHint>()
        props.optJSONArray("voicehints")?.let { vh ->
            for (i in 0 until vh.length()) {
                val h = vh.getJSONArray(i)
                val at = h.getInt(0).coerceIn(0, pts.size - 1)
                // o motor junta manobras coladas: vale o cruzamento mais perto, até 40 m
                val j = junctions.minByOrNull { abs(cum[it.index] - cum[at]) }?.takeIf { abs(cum[it.index] - cum[at]) < 40 }
                val hint = Forks.resolve(RouteHint(at, h.getInt(1), abs(h.getInt(2)), angle = h.optInt(4)), j)
                // o motor repete a mesma manobra em pontos colados (canteiro, ilha): uma só basta
                val last = hints.lastOrNull()
                if (last != null && last.cmd == hint.cmd && hint.others.isNotEmpty() && last.others == hint.others &&
                    last.angle == hint.angle && cum[at] - cum[last.index] < 40) continue
                hints.add(hint)
            }
        }

        return RouteResult(
            mode = mode,
            points = pts,
            cumDist = cum,
            cumTime = times,
            distanceM = props.optString("track-length").toIntOrNull() ?: cum.lastOrNull()?.toInt() ?: 0,
            timeS = props.optString("total-time").toIntOrNull() ?: 0,
            highwayPct = if (total > 0) ((highway * 100) / total).toInt() else 0,
            unpavedM = unpaved.toInt(),
            badPavingM = badPaving.toInt(),
            hints = hints,
            speedLimits = limits,
            street = street,
            junctions = junctions,
        )
    }

    companion object {
        private val MAXSPEED = Regex("(?:^| )maxspeed=(\\d+)")
        private val HIGHWAY = Regex("highway=(motorway|trunk|primary)")
        private val MAIN_ROAD = Regex("highway=(motorway|trunk|primary|secondary)")
        private val UNPAVED_SURFACE =
            Regex("surface=(unpaved|gravel|ground|dirt|grass|compacted|sand|fine_gravel|earth|mud|clay|pebblestone|rock|stone|wood)\\b")
        private val BAD_PAVING = Regex("surface=(cobblestone|sett|paving_stones|grass_paver)\\b")

        fun isUnpaved(tags: String): Boolean {
            if (UNPAVED_SURFACE.containsMatchIn(tags)) return true
            if (tags.contains("surface=")) return false
            if (tags.contains("highway=track")) return !tags.contains("tracktype=grade1")
            return Regex("tracktype=grade[2-5]").containsMatchIn(tags)
        }
    }
}
