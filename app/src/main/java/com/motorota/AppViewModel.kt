package com.motorota

import android.app.Application
import android.content.Context
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.speech.tts.UtteranceProgressListener
import com.motorota.assistant.Jarvis
import com.motorota.assistant.JarvisVoice
import com.motorota.assistant.MessageListener
import com.motorota.assistant.PhoneActions
import com.motorota.assistant.PiperVoice
import com.motorota.assistant.Tool
import com.motorota.intercom.CallState
import com.motorota.intercom.Intercom
import android.media.AudioAttributes
import com.motorota.data.Corridor
import com.motorota.data.Keys
import com.motorota.data.Http
import com.motorota.data.BikePhoto
import com.motorota.data.BikeProfile
import com.motorota.data.Bikes
import com.motorota.data.RouteSearch
import com.motorota.data.SelfInstaller
import com.motorota.data.Corridors
import com.motorota.data.Geocoder
import com.motorota.data.Hazard
import com.motorota.data.HazardStore
import com.motorota.data.HazardType
import com.motorota.data.KnownRisk
import com.motorota.data.KnownRisks
import com.motorota.data.LiveIncident
import com.motorota.data.MapDownloader
import com.motorota.data.Place
import com.motorota.data.RadarStore
import com.motorota.data.RiskStore
import com.motorota.data.RouteWeather
import com.motorota.data.SavedPoint
import com.motorota.data.SavedTrip
import com.motorota.data.Traffic
import com.motorota.data.TripStore
import com.motorota.data.UpdateInfo
import com.motorota.data.Updater
import com.motorota.data.RiskGrid
import com.motorota.data.RiskMap
import com.motorota.data.UrbanZone
import com.motorota.data.Weather
import com.motorota.nav.AlongAlert
import com.motorota.nav.Forks
import com.motorota.nav.Instructions
import com.motorota.nav.NavState
import com.motorota.nav.NavigationBridge
import com.motorota.nav.NavigationService
import com.motorota.nav.Navigator
import com.motorota.nav.RouteAlerts
import com.motorota.routing.GeoPoint
import com.motorota.routing.Mode
import com.motorota.routing.RiskArea
import com.motorota.routing.RouteEngine
import com.motorota.routing.RouteException
import com.motorota.routing.RouteResult
import com.motorota.routing.Waypoint
import com.motorota.routing.formatDistance
import com.motorota.routing.formatDuration
import com.motorota.ui.QuickAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val engine = RouteEngine(app)
    val downloader = MapDownloader(app, engine.segmentDir)
    private val riskStore = RiskStore(app)
    val radarStore = RadarStore(app)
    /** lugares achados e guardados (offline) + busca no Google quando o mapa não conhece */
    val placeFinder = com.motorota.data.PlaceFinder(app)
    private val hazardStore = HazardStore(app)
    private val tripStore = TripStore(app)
    private val prefs = app.getSharedPreferences("preferencias", Context.MODE_PRIVATE)

    init {
        Keys.init(app)
    }

    // ---------- Estado de GPS ----------
    var myLocation by mutableStateOf<GeoPoint?>(null); private set
    var speedKmh by mutableStateOf(0); private set
    var bearing by mutableStateOf(0f); private set
    var lastLocation by mutableStateOf<Location?>(null); private set
    var gpsLost by mutableStateOf(false); private set

    // ---------- Roteiro e Modos ----------
    var origin by mutableStateOf<Waypoint?>(null); private set
    var stops by mutableStateOf<List<Waypoint>>(emptyList()); private set
    var destination by mutableStateOf<Waypoint?>(null); private set

    var mode by mutableStateOf(Mode.DESEMPENHO); private set
    var routes by mutableStateOf<Map<Mode, RouteResult>>(emptyMap()); private set
    var routeErrors by mutableStateOf<Map<Mode, String>>(emptyMap()); private set
    var calculating by mutableStateOf<Set<Mode>>(emptySet()); private set
    val currentRoute: RouteResult? get() = routes[mode]

    // ---------- Dados Salvos ----------
    var risks by mutableStateOf(riskStore.load()); private set
    var hazards by mutableStateOf(hazardStore.load()); private set
    var trips by mutableStateOf(tripStore.load()); private set

    // ---------- Diário de viagens (o que foi rodado) ----------
    private val tripLog = com.motorota.data.TripLog(app)
    var ridden by mutableStateOf(tripLog.load()); private set
    /** traçado de uma viagem do diário mostrado no mapa */
    var shownTrack by mutableStateOf<List<GeoPoint>?>(null); private set
    private val tripTrack = ArrayList<GeoPoint>()
    private var tripStartedAt = 0L
    private var tripStartUsedL = 0.0
    private var tripFrom = ""

    fun renameRidden(id: Long, name: String, note: String) {
        val t = ridden.firstOrNull { it.id == id } ?: return
        ridden = tripLog.update(t.copy(name = name.trim().ifBlank { t.name }.take(60), note = note.trim().take(300)), ridden)
    }

    fun deleteRidden(id: Long) {
        ridden = tripLog.delete(id, ridden)
        if (shownTrack != null) shownTrack = null
    }

    fun showRidden(id: Long) {
        shownTrack = tripLog.track(id).takeIf { it.size > 1 }
        if (shownTrack == null) message = "Essa viagem não tem traçado salvo."
    }

    fun hideTrack() { shownTrack = null }

    // ---------- Preferências Visuais e Áudio ----------
    var night by mutableStateOf(LocalTime.now().hour.let { it >= 18 || it < 6 })

    var showMapTip by mutableStateOf(!prefs.getBoolean("dica_vista", false)); private set
    fun dismissMapTip() {
        showMapTip = false
        prefs.edit().putBoolean("dica_vista", true).apply()
    }

    var voiceOn by mutableStateOf(prefs.getBoolean("voz", true)); private set
    fun toggleVoice() {
        voiceOn = !voiceOn
        prefs.edit().putBoolean("voz", voiceOn).apply()
        if (!voiceOn) tts?.stop()
    }

    var satellite by mutableStateOf(prefs.getBoolean("satelite", false)); private set
    /** só o DESENHO do risco no mapa; a rota continua evitando (isso se desliga em Ajustes) */
    var riskOnMap by mutableStateOf(prefs.getBoolean("risco_mapa", true)); private set
    fun toggleRiskOnMap() {
        riskOnMap = !riskOnMap
        prefs.edit().putBoolean("risco_mapa", riskOnMap).apply()
    }

    /** trânsito ao vivo pintado nas ruas */
    var trafficOn by mutableStateOf(prefs.getBoolean("transito_mapa", true)); private set
    fun toggleTraffic() {
        trafficOn = !trafficOn
        prefs.edit().putBoolean("transito_mapa", trafficOn).apply()
    }

    fun toggleSatellite() {
        satellite = !satellite
        prefs.edit().putBoolean("satelite", satellite).apply()
    }

    private var pinnedMap by mutableStateOf(
        prefs.getStringSet("botoes_mapa", null)?.toSet() ?: QuickAction.DEFAULT_MAP
    )
    private var pinnedNav by mutableStateOf(
        prefs.getStringSet("botoes_nav", null)?.toSet() ?: QuickAction.DEFAULT_NAV
    )
    init {
        // versão com Jarvis: coloca o botão do microfone na tela uma vez (dá para tirar no menu)
        // menu novo (três pontinhos): a tela volta para os atalhos enxutos, uma única vez
        if (!prefs.getBoolean("tela_limpa_v1", false)) {
            pinnedMap = QuickAction.DEFAULT_MAP
            pinnedNav = QuickAction.DEFAULT_NAV
            prefs.edit()
                .putBoolean("tela_limpa_v1", true)
                .putBoolean("pin_jarvis_v1", true)
                .putStringSet("botoes_mapa", pinnedMap)
                .putStringSet("botoes_nav", pinnedNav)
                .apply()
        }
        if (!prefs.getBoolean("pin_jarvis_v1", false)) {
            pinnedMap = pinnedMap + QuickAction.JARVIS.id
            pinnedNav = pinnedNav + QuickAction.JARVIS.id
            prefs.edit()
                .putBoolean("pin_jarvis_v1", true)
                .putStringSet("botoes_mapa", pinnedMap)
                .putStringSet("botoes_nav", pinnedNav)
                .apply()
        }
    }
    fun pinned(nav: Boolean): Set<String> = if (nav) pinnedNav else pinnedMap
    fun togglePin(nav: Boolean, id: String) {
        val cur = pinned(nav)
        val next = if (id in cur) cur - id else cur + id
        if (nav) pinnedNav = next else pinnedMap = next
        prefs.edit().putStringSet(if (nav) "botoes_nav" else "botoes_mapa", next).apply()
    }

    // ---------- Câmera e Enquadramento ----------
    var following by mutableStateOf(true)
    var recenterRequest by mutableStateOf(0); private set
    var overviewRequest by mutableStateOf(0); private set
    var fitRequest by mutableStateOf(0); private set
    var centerRequest by mutableStateOf(0); private set

    fun recenter() { following = true; recenterRequest++ }
    fun overview() { following = false; overviewRequest++ }
    fun fitRoute() { fitRequest++ }
    fun centerOnMe() {
        if (myLocation == null) message = "Ainda sem sinal de GPS." else centerRequest++
    }

    // ---------- Navegação Ativa ----------
    var alongAlerts by mutableStateOf<List<AlongAlert>>(emptyList()); private set
    var nextAlert by mutableStateOf<Pair<AlongAlert, Double>?>(null); private set
    var currentLimit by mutableStateOf<Int?>(null); private set
    var navigating by mutableStateOf(false); private set
    var navState by mutableStateOf<NavState?>(null); private set
    var rerouting by mutableStateOf(false); private set

    // ---------- Busca e Feedback ----------
    var searchResults by mutableStateOf<List<Place>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var update by mutableStateOf<UpdateInfo?>(null)

    // ---------- Áreas e Corredores de Risco ----------
    var knownRisksOn by mutableStateOf(prefs.getBoolean("areas_conhecidas", true)); private set
    var knownRisksVersion by mutableStateOf(0); private set
    var radarsVersion by mutableStateOf(0); private set
    private val riskDataReady = CompletableDeferred<Unit>()

    fun toggleKnownRisks() {
        knownRisksOn = !knownRisksOn
        prefs.edit().putBoolean("areas_conhecidas", knownRisksOn).apply()
        knownRisksVersion++
        if (destination != null && !navigating) recalc(fit = false)
    }
    /** Rotas pelo mapa TomTom (online, atualizado toda semana); sem internet usa o mapa offline. */
    var freshMapOn by mutableStateOf(prefs.getBoolean("mapa_tomtom", true)); private set
    fun toggleFreshMap() {
        freshMapOn = !freshMapOn
        prefs.edit().putBoolean("mapa_tomtom", freshMapOn).apply()
        if (destination != null && !navigating) recalc(fit = false)
    }

    /**
     * O CAMINHO sempre sai do motor de segurança (BRouter + áreas/zonas/trechos de risco).
     * Com internet, a TomTom só redesenha esse mesmo caminho no mapa atualizado dela, e o
     * desenho é descartado se sair do caminho seguro.
     */
    private suspend fun computeRoute(pts: List<GeoPoint>, m: Mode): RouteResult {
        val tt = com.motorota.routing.TomTomRouter
        if (engine.hasAnyMap()) {
            val t0 = SystemClock.elapsedRealtime()
            val safe = engine.route(pts, m, blocked(), known(), corridors(), zones())
            var base = safe
            val offMs = SystemClock.elapsedRealtime() - t0
            if (freshMapOn && tt.available) {
                // mapa offline desatualizado (obra/pista nova) faz o BRouter dar "volta esquisita": conserta pelo mapa novo
                try {
                    // online: a TomTom já respeita interdição real (trânsito ao vivo); aqui só as áreas que VOCÊS marcaram
                    base = tt.fixDetours(pts, base, risks, known(), zones(), corridors())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
                Http.report("rota-tempo", "${m.label}: ${base.distanceM / 1000} km, motor $offMs ms, conferência ${SystemClock.elapsedRealtime() - t0 - offMs} ms")
                try {
                    // conferência já demorou = internet ruim: não gasta mais tempo do piloto
                    if (base.source != "TomTom" && SystemClock.elapsedRealtime() - t0 - offMs < 6_000) tt.refine(pts, base, blocked(), known(), zones())?.let { base = it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
            }
            return onStreets(base, safe)
        }
        if (tt.available) {
            val r = tt.route(pts, m, blocked(), known(), zones())
            return r.copy(
                note = "⚠️ Sem o mapa offline baixado: esta rota NÃO passou pelo motor de segurança completo " +
                    "(desvio de comunidades e zonas de risco). Baixe o mapa do Brasil no menu.",
            )
        }
        throw RouteException("Baixe o mapa offline no menu para calcular rotas.")
    }

    /** Desenha a rota da TomTom em cima das ruas do mapa da tela (OpenStreetMap), que ficam metros ao lado das dela. */
    private suspend fun onStreets(r: RouteResult, safe: RouteResult): RouteResult {
        if (r.points === safe.points) return r // já é o desenho do OpenStreetMap
        val fit = com.motorota.routing.StreetFit
        return withContext(Dispatchers.Default) {
            val near = fit.onStreets(r, safe)
            if (fit.covered(near, safe) > 0.98) return@withContext near
            // caminho diferente do seguro: o motor offline refaz o da TomTom só para pegar o desenho das ruas
            try {
                // no máximo 10 s: é só o desenho, não pode segurar o "Recalculando"
                kotlinx.coroutines.withTimeoutOrNull(10_000) { engine.route(fit.guides(r), Mode.RAPIDA, emptyList()) }
                    ?.let { fit.onStreets(near, it) } ?: near
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("MotoRota", "desenho nas ruas falhou: $e")
                near
            }
        }
    }

    fun known(): List<KnownRisk> = if (knownRisksOn) KnownRisks.all else emptyList()
    fun corridors(): List<Corridor> = if (knownRisksOn) Corridors.all else emptyList()
    fun zones(): List<UrbanZone> = if (knownRisksOn) Corridors.zones else emptyList()
    fun corridorHits(r: RouteResult) = Corridors.hits(r, corridors())

    // ---------- Autonomia do Tanque ----------
    var tankKm by mutableStateOf(prefs.getInt("tanque_km", 0)); private set
    var kmSinceFill by mutableStateOf(prefs.getFloat("km_desde_abastecer", 0f)); private set
    private var fuelWarnLevel = 0
    private var lastFuelSave = 0f
    // ---------- Piloto e moto ----------
    var riderName by mutableStateOf(prefs.getString("nome_piloto", "") ?: ""); private set
    /** primeira abertura: pede o nome e a moto */
    var showWelcome by mutableStateOf(!prefs.getBoolean("boas_vindas_ok", false)); private set
    var bike by mutableStateOf(BikeProfile.fromJson(prefs.getString("moto", null))); private set
    private var lastBikeSave = 0.0

    /** tem como calcular a autonomia (moto configurada ou autonomia digitada) */
    val hasFuelTracking: Boolean get() = bike != null || tankKm > 0

    val fuelLeftKm: Int?
        get() = bike?.leftKm ?: if (tankKm > 0) (tankKm - kmSinceFill).toInt() else null

    private fun saveBike(b: BikeProfile?) {
        bike = b
        prefs.edit().putString("moto", b?.toJson()).apply()
    }

    fun finishWelcome(name: String, modelId: String?) {
        val n = name.trim()
        if (n.isNotEmpty()) {
            riderName = n
            prefs.edit().putString("nome_piloto", n).apply()
            // o mesmo nome vale para o intercomunicador
            viewModelScope.launch { runCatching { intercom.setName(n) } }
        }
        if (modelId != null && bike?.modelId != modelId) chooseBike(modelId)
        showWelcome = false
        prefs.edit().putBoolean("boas_vindas_ok", true).apply()
    }

    fun saveRiderName(name: String) {
        riderName = name.trim()
        prefs.edit().putString("nome_piloto", riderName).apply()
    }

    fun chooseBike(modelId: String) {
        val old = bike
        saveBike(BikeProfile(modelId = modelId, photo = old?.photo, autoAdjust = old?.autoAdjust ?: true))
        message = "Moto escolhida: ${bike?.name}. Toque em \"Abasteci\" quando encher o tanque."
    }

    fun setCustomBike(name: String, tankL: Double, kmL: Double) {
        val old = bike
        saveBike(BikeProfile(modelId = "outra", customName = name.trim(), customTankL = tankL, customKmL = kmL, photo = old?.photo))
    }

    fun setBikePhoto(uri: android.net.Uri) {
        val b = bike ?: return
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { BikePhoto.save(getApplication(), uri) }
            if (path != null) saveBike(b.copy(photo = path)) else message = "Não consegui abrir essa foto."
        }
    }

    fun toggleBikeAuto() {
        val b = bike ?: return
        saveBike(b.copy(autoAdjust = !b.autoAdjust))
    }

    fun removeBike() = saveBike(null)

    /**
     * Abasteci. Se informar quantos litros entraram, o app compara com o que ele estimou
     * e corrige o consumo da SUA moto (fica mais preciso a cada abastecimento).
     */
    fun refuelBike(litersIn: Double?) {
        val b = bike ?: return
        var nb = b.copy(usedL = 0.0)
        if (litersIn != null && litersIn > 1 && b.usedL > 2 && b.autoAdjust) {
            // estimou gastar usedL e entraram litersIn: >1 = a moto rendeu mais do que eu achava
            val ratio = (b.usedL / litersIn).coerceIn(0.6, 1.5)
            val weight = if (b.learnedFills == 0) 0.6 else 0.35
            nb = nb.copy(learned = (b.learned * (1 - weight + weight * ratio)).coerceIn(0.6, 1.5), learnedFills = b.learnedFills + 1)
        }
        saveBike(nb)
        kmSinceFill = 0f
        lastFuelSave = 0f
        fuelWarnLevel = 0
        prefs.edit().putFloat("km_desde_abastecer", 0f).apply()
        message = "Tanque cheio: cerca de ${nb.fullRangeKm} km de autonomia (±${nb.marginPct}%)."
    }

    fun setTank(km: Int) {
        tankKm = km.coerceIn(0, 2000)
        prefs.edit().putInt("tanque_km", tankKm).apply()
    }

    fun refuel() {
        if (bike != null) {
            refuelBike(null); return
        }
        kmSinceFill = 0f
        lastFuelSave = 0f
        fuelWarnLevel = 0
        prefs.edit().putFloat("km_desde_abastecer", 0f).apply()
        message = "Tanque cheio: $tankKm km de autonomia."
    }

    private fun addRiddenKm(km: Double, kmh: Double) {
        val b = bike
        if (b == null && tankKm <= 0) return
        kmSinceFill += km.toFloat()
        if (b != null) {
            // gasto estimado deste trecho, considerando a velocidade (vento e anda-e-para mudam o consumo)
            val factor = if (b.autoAdjust) Bikes.speedFactor(kmh) else 1.0
            val used = b.usedL + km / (b.kmL * factor)
            bike = b.copy(usedL = used)
            if (used - lastBikeSave > 0.05) {
                lastBikeSave = used
                prefs.edit().putString("moto", bike?.toJson()).apply()
            }
        }
        if (kmSinceFill - lastFuelSave > 0.5f) {
            lastFuelSave = kmSinceFill
            prefs.edit().putFloat("km_desde_abastecer", kmSinceFill).apply()
        }
        val left = (fuelLeftKm ?: return).toFloat()
        val level = when {
            left <= 25 -> 2
            left <= 60 -> 1
            else -> 0
        }
        if (level > fuelWarnLevel) {
            fuelWarnLevel = level
            val txt = if (level == 2) "Reserva! Cerca de ${left.toInt().coerceAtLeast(0)} quilômetros de autonomia."
            else "Autonomia baixa: cerca de ${left.toInt()} quilômetros. Procure um posto."
            say(txt, urgent = false)
            message = txt
        }
    }

    // ---------- Computador de Bordo ----------
    data class TripSummary(
        val distM: Double,
        val timeS: Long,
        val movingS: Long,
        val avgKmh: Int,
        val maxKmh: Int,
        val arrived: Boolean,
    )

    var tripDistM by mutableStateOf(0.0); private set
    var tripMaxKmh by mutableStateOf(0); private set
    private var tripStartElapsedMs = 0L
    private var tripMovingS = 0.0
    var tripSummary by mutableStateOf<TripSummary?>(null)
    val tripAvgKmh: Int get() = if (tripMovingS > 30) (tripDistM / tripMovingS * 3.6).toInt() else 0
    val tripElapsedS: Long get() = if (tripStartElapsedMs > 0) (SystemClock.elapsedRealtime() - tripStartElapsedMs) / 1000 else 0

    // ---------- Clima e Trânsito ao Vivo ----------
    var routeWeather by mutableStateOf<RouteWeather?>(null); private set
    var liveIncidents by mutableStateOf<List<LiveIncident>>(emptyList()); private set
    var trafficStatus by mutableStateOf<String?>(null); private set
    private var closures = listOf<RiskArea>()
    private var closureRounds = 0

    private var generation = 0
    private var pendingStart = false
    private var routeJob: Job? = null
    private var searchJob: Job? = null
    private var weatherJob: Job? = null
    private var trafficJob: Job? = null
    private var editJob: Job? = null
    private var navigator: Navigator? = null
    private var offRouteCount = 0
    private var lastNotifUpdateMs = 0L

    // ---------- Voz (TTS com proteção contra corte de manobras) ----------
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastUrgentSpeechMs = 0L
    private val speechDone = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private var speechSeq = 0

    init {
        NavigationBridge.onLocation = { loc -> onLocation(loc) }
        NavigationBridge.onStopRequested = { stopNavigation(arrived = false) }

        viewModelScope.launch {
            delay(4000)
            update = Updater.check()
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.motorota.data.Cities.load(app) }.onFailure { Log.w("MotoRota", "cidades: $it") }
            runCatching { KnownRisks.load(app) }.onFailure { Log.w("MotoRota", "areas de risco: $it") }
            runCatching { Corridors.load(app) }.onFailure { Log.w("MotoRota", "trechos perigosos: $it") }
            runCatching { RiskMap.load(app) }.onFailure { Log.w("MotoRota", "mapa de risco: $it") }
            riskDataReady.complete(Unit)
            withContext(Dispatchers.Main) { knownRisksVersion++ }
            radarStore.load()
            // navegação já começou antes dos radares carregarem: refaz os avisos da rota
            withContext(Dispatchers.Main) { radarsVersion++; navigator?.route?.let { refreshAlertsAsync(it) } }
            // preço da gasolina da semana (ANP)
            runCatching { com.motorota.data.FuelPrices.init(app); com.motorota.data.FuelPrices.refresh() }
            // lista de radares da semana + os que a turma marcou
            if (runCatching { radarStore.refreshOnline() }.getOrDefault(false)) {
                radarStore.load()
                withContext(Dispatchers.Main) { radarsVersion++; navigator?.route?.let { refreshAlertsAsync(it) } }
            }
        }
        // Watchdog: zera velocidade travada se perder GPS (ex.: túnel ou parada completa)
        viewModelScope.launch {
            while (true) {
                delay(2000)
                val prev = lastFix
                if (prev != null) {
                    val silenceMs = SystemClock.elapsedRealtime() - prev.second
                    if (silenceMs > 5000 && speedKmh > 0) {
                        speedKmh = 0
                        smoothSpeed = -1.0
                    }
                    gpsLost = navigating && silenceMs > 10_000
                }
            }
        }
        tts = TextToSpeech(app) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("pt", "BR")
                tts?.setPitch(0.9f) // um pouco mais grave
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        utteranceId?.let { speechDone.remove(it)?.complete(Unit) }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        utteranceId?.let { speechDone.remove(it)?.complete(Unit) }
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        utteranceId?.let { speechDone.remove(it)?.complete(Unit) }
                    }
                })
                ttsReady = true
            }
        }
    }

    override fun onCleared() {
        NavigationBridge.onLocation = null
        NavigationBridge.onStopRequested = null
        NavigationService.stop(getApplication())
        if (jarvisDelegate.isInitialized()) jarvis.release()
        if (intercomDelegate.isInitialized()) intercom.release()
        tts?.shutdown()
    }

    // ---------- Processamento de GPS ----------
    private var lastGpsFix = 0L
    private var lastFix: Pair<GeoPoint, Long>? = null
    private var smoothSpeed = -1.0
    /** Última posição em que a moto REALMENTE se moveu: base da velocidade, distância e tempo em movimento. */
    private var moveAnchor: Pair<GeoPoint, Long>? = null

    fun onLocation(loc: Location) {
        val nowWall = System.currentTimeMillis()
        if (loc.provider == LocationManagerProviderGps) lastGpsFix = nowWall
        else if (nowWall - lastGpsFix < 15_000) return

        val nowMs = SystemClock.elapsedRealtime()
        val prev = lastFix
        if (prev != null && nowMs - prev.second < 250) return // evita duplicidade entre Activity e Service

        val p = GeoPoint(loc.latitude, loc.longitude)
        // o GPS repete a mesma posição entre leituras: medir a partir da repetição dava 28 m em 0,35 s
        // (= 288 km/h de "máxima" e tempo em movimento zerado). Mede desde a última posição diferente.
        val anchor = moveAnchor
        val dt = anchor?.let { (nowMs - it.second) / 1000.0 } ?: 0.0
        val moved = anchor?.first?.distanceTo(p) ?: 0.0

        val derived = (if (anchor != null && dt in 0.3..10.0) moved / dt else -1.0).let { if (it > 90) -1.0 else it }
        val gpsSpeedBad = !loc.hasSpeed() || loc.speed > 90f ||
            (loc.speed < 0.5f && derived > 3) ||
            (derived >= 0 && abs(loc.speed - derived) > 15)

        if (derived >= 0 && gpsSpeedBad) {
            val limited = if (smoothSpeed < 0) derived else derived.coerceIn(smoothSpeed - 4 * dt, smoothSpeed + 4 * dt)
            smoothSpeed = if (smoothSpeed < 0) limited else smoothSpeed * 0.6 + limited * 0.4
            loc.speed = smoothSpeed.toFloat()
        }
        if ((!loc.hasBearing() || loc.bearing == 0f) && anchor != null && moved > 3) {
            val k = cos(Math.toRadians(p.lat))
            loc.bearing = ((Math.toDegrees(atan2((p.lon - anchor.first.lon) * k, p.lat - anchor.first.lat)) + 360) % 360).toFloat()
        }

        lastFix = p to nowMs
        if (anchor == null || moved >= 0.5) moveAnchor = p to nowMs
        gpsLost = false

        if (anchor != null && dt in 0.3..10.0 && derived in 1.0..90.0 && moved < 900) {
            addRiddenKm(moved / 1000.0, derived * 3.6)
            if (navigating) {
                tripDistM += moved
                tripMovingS += dt
                // traçado do diário: um ponto a cada ~40 m
                if (tripTrack.isEmpty() || tripTrack.last().distanceTo(p) > 40) {
                    if (tripTrack.size < 20_000) tripTrack.add(p)
                }
            }
        }

        if (intercomDelegate.isInitialized()) intercom.publishPosition(p.lat, p.lon, (loc.speed * 3.6f).toInt(), bearing)
        lastLocation = Location(loc).apply { if (speed < 1.5f || !hasBearing()) bearing = this@AppViewModel.bearing }
        myLocation = p
        if (loc.speed > 90f) loc.speed = 0f
        speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).toInt() else 0
        if (loc.hasBearing() && loc.speed > 1.5f) bearing = loc.bearing
        if (navigating && speedKmh > tripMaxKmh && speedKmh < 320) tripMaxKmh = speedKmh

        val nav = navigator ?: return
        if (!navigating) return
        val st = nav.update(p)
        navState = st

        // Seta presa na rua (estilo Waze): o GPS do celular erra 10-40 m para o lado;
        // se estamos perto da rota, desenha a moto em cima da linha, apontando para a via.
        val snapLimit = if (loc.hasAccuracy()) loc.accuracy.coerceIn(25f, 45f) else 35f
        val sp = st.snapped
        if (sp != null && st.offRouteM <= snapLimit && !rerouting) {
            val pts = nav.route.points
            val i = st.progressIndex.coerceIn(0, pts.size - 2)
            val a = pts[i]
            val b = pts[i + 1]
            val k = cos(Math.toRadians(a.lat))
            val roadBearing = ((Math.toDegrees(atan2((b.lon - a.lon) * k, b.lat - a.lat)) + 360) % 360).toFloat()
            lastLocation = Location(loc).apply {
                latitude = sp.lat
                longitude = sp.lon
                if (a.distanceTo(b) > 1.0) bearing = roadBearing
            }
        }

        // 50 m: passar pela rodovia ao lado do posto (acesso mais à frente) não conta como ter parado
        if (stops.isNotEmpty() && p.distanceTo(stops.first().point) < 50) {
            stops = stops.drop(1)
            say("Parada alcançada.", urgent = false)
        }

        if (st.arrived) {
            say("Você chegou ao destino.", urgent = true)
            stopNavigation(arrived = true)
            return
        }

        watchRisk(p, nowMs)
        nav.speechFor(st, loc.speed)?.let { say(it, urgent = true) }

        currentLimit = nav.limitAt(st.alongM)
        val ahead = alongAlerts.firstOrNull { it.posM > st.alongM + 5 && it.posM - st.alongM < 2000 }
        nextAlert = ahead?.let { it to (it.posM - st.alongM).coerceAtLeast(0.0) }
        // todos da janela, não só o primeiro: um buraco a 100 m não pode esconder o radar a 130 m
        alongAlerts.asSequence()
            .filter { it.posM > st.alongM + 5 && it.posM - st.alongM < 2000 }
            .firstNotNullOfOrNull { a -> nav.alertSpeech(a, a.posM - st.alongM, loc.speed) }
            ?.let { say(it, urgent = false) }

        // Atualiza notificação de 1º plano a cada ~5s
        if (nowMs - lastNotifUpdateMs > 5000) {
            lastNotifUpdateMs = nowMs
            val actionTxt = st.nextHint?.let {
                "${formatDistance(st.distToHintM)} · ${Instructions.text(it).replaceFirstChar { c -> c.uppercase() }}"
            } ?: "Siga até o destino"
            val subTxt = "Faltam ${formatDistance(st.remainingM)} (${formatDuration(st.remainingS)})"
            NavigationService.update(getApplication(), actionTxt, subTxt)
        }

        // logo depois de uma bifurcação, 35 m fora já é a pista errada: recalcula antes de andar muito nela
        val fresh = st.sinceLastM < 500 && st.lastHint?.others?.isNotEmpty() == true
        val base = if (fresh) 35f else 50f
        val limit = if (loc.hasAccuracy()) maxOf(base, loc.accuracy * 1.5f) else base
        if (st.offRouteM > limit) {
            offRouteCount++
            if (offRouteCount >= 3 && !rerouting) reroute(p)
        } else {
            offRouteCount = 0
        }
    }

    // ---------- Clima e Trânsito ----------
    private fun blocked() = risks + closures

    private fun resetTraffic() {
        trafficJob?.cancel()
        weatherJob?.cancel()
        routeWeather = null
        closures = emptyList()
        closureRounds = 0
        liveIncidents = emptyList()
        trafficStatus = null
        jams = null
    }

    /** trânsito em cima da linha da rota: a rota a que pertence e os trechos lentos */
    var jams by mutableStateOf<Pair<RouteResult, List<com.motorota.routing.JamSegment>>?>(null); private set

    /** está passando por área de risco agora? (sirene na tela) */
    var inRisk by mutableStateOf(false); private set
    private val riskWatch = com.motorota.nav.RiskWatch()

    private fun watchRisk(p: GeoPoint, nowMs: Long) {
        val siren = riskWatch.update(knownRisksOn && KnownRisks.risky(p), nowMs)
        inRisk = riskWatch.inside
        if (siren && voiceOn) viewModelScope.launch(Dispatchers.IO) { runCatching { com.motorota.assistant.Siren.play() } }
    }

    private fun hasInternet(): Boolean {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun shortReason(e: Throwable): String = when (e) {
        is SocketTimeoutException -> "demorou para responder"
        is UnknownHostException -> "sem conexão com o servidor"
        else -> e.message?.take(40) ?: e.javaClass.simpleName
    }

    private fun checkWeather(r: RouteResult, gen: Int) {
        weatherJob?.cancel()
        weatherJob = viewModelScope.launch {
            val w = try {
                Weather.along(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("MotoRota", "clima falhou: $e")
                Weather.offline(r)
            }
            if (gen == generation) routeWeather = w
        }
    }

    private fun checkTraffic(r: RouteResult, gen: Int) {
        if (!Traffic.enabled) return
        trafficJob?.cancel()
        trafficStatus = "Consultando trânsito ao vivo…"
        trafficJob = viewModelScope.launch {
            val found = try {
                Traffic.along(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("MotoRota", "transito TomTom falhou: $e")
                if (gen == generation) {
                    trafficStatus = if (!hasInternet()) "Offline · trânsito ao vivo indisponível"
                    else "Trânsito indisponível (${shortReason(e)})"
                }
                return@launch
            }
            if (gen != generation) return@launch
            launch {
                val from = if (navigating) (navState?.alongM ?: 0.0) else 0.0
                com.motorota.routing.TomTomRouter.jams(r, from)?.let { if (gen == generation) jams = r to it }
            }
            val newClosures = found.filter { inc ->
                inc.isClosure && closures.none { it.point.distanceTo(inc.point) < 30 }
            }
            if (newClosures.isNotEmpty() && closureRounds < 3) {
                closureRounds++
                closures = closures + newClosures.map {
                    RiskArea(System.nanoTime(), it.point, 15, "Interditada (TomTom)", System.currentTimeMillis())
                }
                val onde = newClosures.firstOrNull { it.where.isNotBlank() }?.where?.let { " ($it)" } ?: ""
                message = "⛔ Via interditada no caminho$onde. Desviando…"
                if (navigating) say("Atenção: via interditada à frente$onde. Já estou desviando.", urgent = true)
                if (navigating) myLocation?.let { reroute(it) } else recalc(fit = false)
                return@launch
            }
            liveIncidents = found
            val desvios = closures.size
            trafficStatus = when {
                found.isEmpty() && desvios == 0 ->
                    if (Traffic.partial) "Trânsito livre (consulta parcial)"
                    else "Trânsito livre no trajeto"
                else -> listOfNotNull(
                    if (desvios > 0) "$desvios interdição(ões) evitada(s)" else null,
                    if (found.isNotEmpty()) "${found.size} ocorrência(s) na via" else null,
                ).joinToString(" · ")
            }
            if (navigating) currentRoute?.let { refreshAlertsAsync(it) }
        }
    }

    // ---------- Pontos da Rota ----------
    fun goTo(w: Waypoint) {
        dismissMapTip()
        resetTraffic()
        destination = w
        searchResults = emptyList()
        recalc(fit = true)
    }

    fun addStop(w: Waypoint) {
        if (destination == null) {
            goTo(w); return
        }
        pushUndo()
        stops = stops + w
        recalc(fit = true)
    }

    fun removeStop(i: Int) {
        if (i !in stops.indices) return
        pushUndo()
        stops = stops.filterIndexed { idx, _ -> idx != i }
        if (movingStop == i) movingStop = null
        recalcSoon()
    }

    fun setOriginHere(w: Waypoint?) {
        dismissMapTip()
        origin = w
        if (destination != null) recalc(fit = true)
    }

    fun swapEndpoints() {
        val dest = destination ?: return
        val orig = origin ?: myLocation?.let { Waypoint(it, "Localização inicial") } ?: run {
            message = "Sem sinal de GPS para inverter a rota."
            return
        }
        pushUndo()
        stops = stops.reversed()
        origin = dest
        destination = orig
        resetTraffic()
        recalc(fit = true)
    }

    fun clearRoute() {
        stopNavigation()
        pendingStart = false
        editMode = false
        movingStop = null
        undoStack.clear(); canUndo = false
        destination = null
        stops = emptyList()
        origin = null
        routes = emptyMap()
        routeErrors = emptyMap()
        calculating = emptySet()
        resetTraffic()
        routeJob?.cancel() // libera o motor de rota na hora para o próximo destino
        generation++
    }

    fun selectMode(m: Mode) {
        if (mode == m) {
            fitRequest++
            return
        }
        mode = m
        val r = routes[m]
        if (r != null) {
            checkTraffic(r, generation)
            checkWeather(r, generation)
        } else if (routeErrors[m] == null && m !in calculating) {
            recalc(fit = false)
        }
        fitRequest++
    }

    private fun startPoint(): GeoPoint? = origin?.point ?: myLocation

    /** Calcula o modo escolhido primeiro e depois os outros dois para comparação. */
    fun recalc(fit: Boolean) {
        val dest = destination ?: return
        val start = startPoint()
        if (start == null) {
            pendingStart = false
            message = "Aguardando GPS… ou toque e segure no mapa para escolher a partida."
            return
        }
        val pts = listOf(start) + stops.map { it.point } + dest.point
        val gen = ++generation
        routes = emptyMap()
        routeErrors = emptyMap()
        val order = listOf(mode) + Mode.entries.filter { it != mode }
        calculating = order.toSet()
        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            for (m in order) {
                try {
                    riskDataReady.await()
                    val r = computeRoute(pts, m)
                    if (gen != generation) return@launch
                    routes = routes + (m to r)
                    if (m == mode) {
                        checkTraffic(r, gen)
                        checkWeather(r, gen)
                    }
                    if (fit && m == mode) fitRequest++
                    if (m == mode && pendingStart) {
                        pendingStart = false
                        startNavigation()
                    }
                } catch (e: RouteException) {
                    if (gen != generation) return@launch
                    if (m == mode) pendingStart = false
                    routeErrors = routeErrors + (m to (e.message ?: "erro"))
                } catch (e: Throwable) {
                    if (gen != generation) return@launch
                    if (m == mode) pendingStart = false
                    routeErrors = routeErrors + (m to "Erro: ${e.message ?: e.javaClass.simpleName}")
                }
                calculating = calculating - m
            }
        }
    }

    // ---------- Navegação ----------
    fun startNavigation() {
        val r = currentRoute ?: return
        if (r.points.size < 2) {
            message = "A partida e o destino são o mesmo lugar. Adicione uma parada ou escolha outro destino."
            return
        }
        // Se havia partida manual longe do GPS atual, recalcula de verdade a partir do GPS antes de guiar
        val customOrigin = origin
        if (customOrigin != null) {
            val gps = myLocation
            if (gps == null) {
                message = "Sem sinal de GPS para iniciar a navegação."
                return
            }
            origin = null
            if (gps.distanceTo(customOrigin.point) > 80) {
                pendingStart = true
                message = "Recalculando a rota a partir do seu GPS atual…"
                recalc(fit = false)
                return
            }
        }

        navigator = Navigator(r)
        alongAlerts = emptyList()
        refreshAlertsAsync(r)

        // Já estava navegando (pediu parada nova, trocou o destino pelo Jarvis, editou a rota):
        // é a MESMA viagem, então não zera distância, tempo, velocidade nem o traçado.
        val continuing = navigating
        if (!continuing) {
            tripDistM = 0.0
            tripMaxKmh = 0
            tripMovingS = 0.0
            tripStartElapsedMs = SystemClock.elapsedRealtime()
            tripStartedAt = System.currentTimeMillis()
            tripStartUsedL = bike?.usedL ?: 0.0
            tripFrom = origin?.name?.takeIf { it != "Início" } ?: "Minha localização"
            tripTrack.clear()
            myLocation?.let { tripTrack.add(it) }
        }
        gpsLost = false
        following = true
        navigating = true
        offRouteCount = 0
        myLocation?.let { navState = navigator?.update(it) }
        // só na versão de teste: o celular virtual lê este arquivo para "dirigir" pela rota e fotografar as bifurcações
        if (getApplication<Application>().applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            java.io.File(getApplication<Application>().filesDir, "rota.txt").writeText(
                r.points.indices.joinToString("\n") { "P ${r.cumDist[it]} ${r.points[it].lat} ${r.points[it].lon}" } + "\n" +
                    r.hints.joinToString("\n") { "H ${r.cumDist[it.index]} ${it.cmd} ${it.angle} ${it.others.map { o -> o.angle }} ${Forks.toPass(r, it, 0.0)} ${Forks.lanesFor(r, it)?.size} ${Instructions.text(it)}" },
            )
        }

        NavigationService.start(
            getApplication(),
            "Rota ${r.mode.label}",
            "Faltam ${formatDistance(r.distanceM.toDouble())} (${formatDuration(r.timeS)})",
        )
        if (continuing) {
            say("Rota atualizada.", urgent = true)
        } else {
            say("Vamos lá. Rota ${r.mode.label.lowercase()}.", urgent = true)
            copilotBriefing(r)
        }
        startLiveWatch()
    }

    private var liveWatchJob: Job? = null

    /**
     * Durante a viagem, a cada 4 min confere de novo as interdições e ocorrências ao vivo (TomTom)
     * no caminho que falta. Pista fechada de repente = o Jarvis avisa e a rota desvia sozinha.
     */
    private fun startLiveWatch() {
        liveWatchJob?.cancel()
        liveWatchJob = viewModelScope.launch {
            while (true) {
                delay(4 * 60_000L)
                if (!navigating) break
                val r = currentRoute ?: continue
                if (rerouting) continue
                closureRounds = 0 // nova rodada: pode desviar de interdição nova
                checkTraffic(r, generation)
            }
        }
    }

    private fun saveRiddenTrip(arrived: Boolean) {
        val b = bike
        val liters = if (b != null) (b.usedL - tripStartUsedL).coerceAtLeast(0.0) else 0.0
        val mid = tripTrack.getOrNull(tripTrack.size / 2)
        val price = if (fuelPriceManual > 0) fuelPriceManual else mid?.let { com.motorota.data.FuelPrices.priceAt(it, fuelType) } ?: 0.0
        val to = destination?.name ?: "Destino"
        val date = java.text.SimpleDateFormat("dd/MM", java.util.Locale("pt", "BR")).format(java.util.Date(tripStartedAt))
        val t = com.motorota.data.RiddenTrip(
            id = System.currentTimeMillis(),
            name = "$tripFrom → $to ($date)",
            startedAt = tripStartedAt, endedAt = System.currentTimeMillis(),
            from = tripFrom, to = to,
            distM = tripDistM, timeS = tripElapsedS, movingS = tripMovingS.toLong(),
            avgKmh = tripAvgKmh, maxKmh = tripMaxKmh,
            liters = liters, cost = liters * price, arrived = arrived,
            bike = b?.name.orEmpty(), note = "",
            track = tripTrack.toList(),
        )
        runCatching { ridden = tripLog.add(t, ridden) }
        lastRiddenId = t.id
    }

    /** id da última viagem salva (o resumo da chegada permite dar nome a ela) */
    var lastRiddenId: Long? = null; private set

    fun stopNavigation(arrived: Boolean = false) {
        liveWatchJob?.cancel()
        if (navigating && tripDistM > 300) {
            saveRiddenTrip(arrived)
            tripSummary = TripSummary(
                distM = tripDistM,
                timeS = tripElapsedS,
                movingS = tripMovingS.toLong(),
                avgKmh = tripAvgKmh,
                maxKmh = tripMaxKmh,
                arrived = arrived,
            )
        }
        pendingStart = false
        navigating = false
        navigator = null
        navState = null
        nextAlert = null
        currentLimit = null
        rerouting = false
        gpsLost = false
        inRisk = false
        riskWatch.reset()
        NavigationService.stop(getApplication())
    }

    private fun reroute(from: GeoPoint) {
        val dest = destination ?: return
        rerouting = true
        say("Recalculando.", urgent = true)
        val pts = listOf(from) + stops.map { it.point } + dest.point
        val m = mode
        val gen = generation
        viewModelScope.launch {
            try {
                riskDataReady.await()
                val r = computeRoute(pts, m)
                // encerrou ou trocou de destino enquanto calculava: o resultado é de outra viagem
                if (gen != generation || !navigating) return@launch
                routes = mapOf(m to r)
                routeErrors = emptyMap()
                navigator = Navigator(r, navigator)
                offRouteCount = 0
                checkTraffic(r, generation)
                refreshAlertsAsync(r)
            } catch (e: Throwable) {
                message = if (navigating) "Procurando caminho a partir daqui…" else e.message
                offRouteCount = 0
            } finally {
                rerouting = false
            }
        }
    }

    fun say(text: String, urgent: Boolean = true) {
        if (!voiceOn || !ttsReady) return
        if (speechLock.isLocked) {
            if (!urgent) {
                // o Jarvis está falando: o aviso espera ele terminar (em vez de falar por cima)
                val queuedAt = SystemClock.elapsedRealtime()
                viewModelScope.launch {
                    speechLock.withLock {
                        // esperou demais (o radar já passou) ou a voz foi desligada nesse meio-tempo: descarta
                        if (voiceOn && SystemClock.elapsedRealtime() - queuedAt < 8_000) sayNow(text, false)
                    }
                }
                return
            }
            // manobra agora: corta o Jarvis e fala a curva (jarvisCut faz as frases seguintes desistirem)
            jarvisCut++
            JarvisVoice.stopAll()
        }
        sayNow(text, urgent)
    }

    private fun sayNow(text: String, urgent: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val queueMode = if (!urgent && now - lastUrgentSpeechMs < 4000) {
            // Não corta uma instrução de curva recém-iniciada: coloca o alerta logo em seguida
            TextToSpeech.QUEUE_ADD
        } else {
            if (urgent) lastUrgentSpeechMs = now
            TextToSpeech.QUEUE_FLUSH
        }
        tts?.let { applyTtsRoute(it) }
        tts?.speak(text, queueMode, null, text.hashCode().toString())
    }

    // ---------- Busca ----------
    fun search(q: String) {
        searchJob?.cancel()
        if (q.trim().length < 3) {
            searchResults = emptyList(); return
        }
        searchJob = viewModelScope.launch {
            delay(320)
            searching = true
            try {
                val saved = if (com.motorota.data.Cities.find(q, null).sure) emptyList() else listOfNotNull(placeFinder.findSaved(q)?.let { Geocoder.withDistance(Place(it.name, it.detail, it.point), myLocation) })
                // cidade com esse nome: aparece na hora. A que está longe só vai para o topo se ele disse o estado
                val hit = com.motorota.data.Cities.find(q, myLocation)
                val (top, far) = hit.cities.map { Geocoder.withDistance(it.place(), myLocation) }
                    .partition { hit.sure || (myLocation?.distanceTo(it.point) ?: 0.0) < com.motorota.data.PlaceFinder.NEARBY_M }
                searchResults = saved + top + far
                fun List<Place>.once() = fold(emptyList<Place>()) { l, p ->
                    if (l.any { norm(it.name) == norm(p.name) && (it.detail == p.detail || it.area && p.area && it.point.distanceTo(p.point) < 15_000) }) l else l + p
                }
                val found = Geocoder.search(q, myLocation)
                val map = top + found + far
                searchResults = (saved + map).once()
                // nenhum tem o nome digitado: pergunta ao Google (só depois que parar de digitar, para poupar a cota)
                if (saved.isEmpty() && map.none { !it.business && com.motorota.data.PlaceMatch.score(q, it.name, it.detail, it.area) == 1.0 }) {
                    delay(900)
                    searchResults = (placeFinder.googlePlaces(q, myLocation) + map).once()
                }
                if (searchResults.isEmpty()) message = "Nada encontrado para \"$q\"."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (searchResults.isEmpty()) searchResults = com.motorota.data.Cities.startingWith(q, myLocation).map { Geocoder.withDistance(it.place(), myLocation) }
                message = if (searchResults.isNotEmpty()) "Sem internet: só cidades e lugares salvos."
                else if (!hasInternet()) "Sem internet para buscar. Toque e segure no mapa para marcar o destino."
                else "A busca falhou (${e.message}). Tente de novo ou toque e segure no mapa."
            } finally {
                searching = false
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        searching = false
        searchResults = emptyList()
    }

    // ---------- Áreas de Risco e Alertas ----------
    fun addRisk(p: GeoPoint, radiusM: Int, label: String) {
        dismissMapTip()
        risks = risks + RiskArea(System.currentTimeMillis(), p, radiusM, label, System.currentTimeMillis())
        riskStore.save(risks)
        message = "Área de risco marcada. As rotas vão desviar dela."
        if (destination != null) recalc(fit = false)
    }

    fun removeRisk(id: Long) {
        risks = risks.filter { it.id != id }
        riskStore.save(risks)
        if (destination != null) recalc(fit = false)
    }

    fun riskNear(p: GeoPoint): RiskArea? =
        risks.filter { it.point.distanceTo(p) <= it.radiusM }.minByOrNull { it.point.distanceTo(p) }

    fun addHazard(type: HazardType, p: GeoPoint) {
        dismissMapTip()
        val now = System.currentTimeMillis()
        val h = Hazard(now, type, p, now)
        hazards = hazards.filter { it.expiresAt > now } + h
        hazardStore.save(hazards)
        val validTxt = if (type.hoursValid >= 48) "${type.hoursValid / 24} dias" else "${type.hoursValid} h"
        message = "${type.emoji} ${type.label} registrado (válido por $validTxt)."
        currentRoute?.let { if (navigating) refreshAlertsAsync(it) }
    }

    fun removeHazard(id: Long) {
        hazards = hazards.filter { it.id != id }
        hazardStore.save(hazards)
        currentRoute?.let { if (navigating) refreshAlertsAsync(it) }
    }

    fun hazardNear(p: GeoPoint): Hazard? =
        hazards.filter { it.expiresAt > System.currentTimeMillis() && it.point.distanceTo(p) < 120 }
            .minByOrNull { it.point.distanceTo(p) }

    // ---------- Edição Inteligente do Caminho ----------
    var editMode by mutableStateOf(false)
    var movingStop by mutableStateOf<Int?>(null)
    private val undoStack = ArrayList<List<Waypoint>>()
    var canUndo by mutableStateOf(false); private set

    private fun pushUndo() {
        undoStack.add(stops)
        if (undoStack.size > 50) undoStack.removeAt(0)
        canUndo = true
    }

    private fun recalcSoon() {
        editJob?.cancel()
        editJob = viewModelScope.launch {
            delay(if (editMode) 650 else 0)
            recalc(fit = false)
        }
    }

    /** Insere o ponto na posição da sequência que menos alonga o caminho. */
    fun addViaSmart(p: GeoPoint, name: String = "Ponto de passagem") {
        val dest = destination ?: run { goTo(Waypoint(p, if (name == "Ponto de passagem") "Destino" else name)); return }
        val start = startPoint() ?: run { addStop(Waypoint(p, name)); return }
        pushUndo()
        val seq = listOf(start) + stops.map { it.point } + dest.point
        var best = 0
        var bestCost = Double.MAX_VALUE
        for (i in 0 until seq.size - 1) {
            val c = seq[i].distanceTo(p) + p.distanceTo(seq[i + 1]) - seq[i].distanceTo(seq[i + 1])
            if (c < bestCost) { bestCost = c; best = i }
        }
        val l = stops.toMutableList()
        l.add(best, Waypoint(p, name))
        stops = l
        recalcSoon()
    }

    fun moveStopTo(i: Int, p: GeoPoint) {
        if (i !in stops.indices) return
        pushUndo()
        stops = stops.toMutableList().also { it[i] = Waypoint(p, it[i].name) }
        movingStop = null
        recalcSoon()
    }

    fun moveStopUp(i: Int) {
        if (i <= 0 || i >= stops.size) return
        pushUndo()
        val l = stops.toMutableList()
        val t = l[i]; l[i] = l[i - 1]; l[i - 1] = t
        stops = l
        recalcSoon()
    }

    fun moveStopDown(i: Int) {
        if (i < 0 || i >= stops.size - 1) return
        pushUndo()
        val l = stops.toMutableList()
        val t = l[i]; l[i] = l[i + 1]; l[i + 1] = t
        stops = l
        recalcSoon()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        stops = undoStack.removeAt(undoStack.size - 1)
        canUndo = undoStack.isNotEmpty()
        movingStop = null
        recalcSoon()
    }

    fun startFromEditing() {
        editMode = false
        movingStop = null
        val pendingEdit = editJob?.isActive == true
        if (!pendingEdit && currentRoute != null && mode !in calculating) {
            startNavigation()
        } else {
            editJob?.cancel()
            pendingStart = true
            message = "Calculando o caminho editado… a navegação começa em seguida."
            recalc(fit = false)
        }
    }

    fun finishEditing() {
        editMode = false
        movingStop = null
        editJob?.cancel()
        recalc(fit = true)
    }

    // ---------- Passeios Salvos ----------
    fun makeRoundTrip() {
        val dest = destination ?: return
        val start = origin ?: myLocation?.let { Waypoint(it, "Início") }
        if (start == null) {
            message = "Aguardando o GPS para saber onde é o início."; return
        }
        pushUndo()
        stops = stops + dest
        destination = Waypoint(start.point, "Volta: ${start.name}")
        recalc(fit = true)
    }

    fun saveTrip(name: String) {
        val dest = destination ?: return
        val t = SavedTrip(
            id = System.currentTimeMillis(),
            name = name.trim().ifBlank { dest.name },
            origin = origin?.let { SavedPoint(it.point, it.name) },
            stops = stops.map { SavedPoint(it.point, it.name) },
            destination = SavedPoint(dest.point, dest.name),
            mode = mode.name,
        )
        trips = listOf(t) + trips
        tripStore.save(trips)
        message = "Passeio \"${t.name}\" salvo."
    }

    fun loadTrip(t: SavedTrip) {
        stopNavigation()
        dismissMapTip()
        resetTraffic()
        origin = t.origin?.let { Waypoint(it.point, it.name) }
        stops = t.stops.map { Waypoint(it.point, it.name) }
        destination = Waypoint(t.destination.point, t.destination.name)
        mode = runCatching { Mode.valueOf(t.mode) }.getOrDefault(Mode.DESEMPENHO)
        recalc(fit = true)
    }

    fun deleteTrip(id: Long) {
        trips = trips.filter { it.id != id }
        tripStore.save(trips)
    }

    private fun refreshAlertsAsync(r: RouteResult) {
        viewModelScope.launch {
            val a = withContext(Dispatchers.Default) { alertsOn(r) }
            if (navigator?.route === r) alongAlerts = a
        }
    }

    fun alertsOn(r: RouteResult) =
        RouteAlerts.compute(r, radarStore, hazards, liveIncidents, known(), corridorHits(r), if (knownRisksOn) RiskMap.grid?.entries(r).orEmpty() else emptyList())

    // ---------- Mapas Offline ----------
    var downloadProgress by mutableStateOf(MapDownloader.Progress(0, 0, 0, 0)); private set
    var mapsVersion by mutableStateOf(0); private set
    var hasMaps by mutableStateOf(engine.hasAnyMap()); private set

    private var refreshChecked = false

    /** Botão "atualizar mapa offline agora": baixa tudo de novo, até nos dados móveis. */
    fun refreshOfflineNow() {
        val n = downloader.refreshStale(0, anyNetwork = true)
        message = if (n > 0) "Baixando a versão desta semana do mapa offline ($n bloco(s))." else "Nenhum mapa offline baixado ainda."
    }

    val offlineAgeDays get() = downloader.oldestAgeDays()

    fun pollDownloads() {
        if (!refreshChecked) {
            refreshChecked = true
            Http.report("mapa-offline", "idade dos blocos: ${downloader.ages()}")
            val n = downloader.refreshStale(7)
            if (n > 0) message = "Atualizando $n bloco(s) do mapa offline no Wi-Fi (mais de 7 dias)."
        }
        val before = downloadProgress.pending
        downloadProgress = downloader.poll()
        if (downloadProgress.failed > 0) message = "Alguns mapas falharam. Toque em baixar novamente."
        if (before != downloadProgress.pending) {
            mapsVersion++
            hasMaps = engine.hasAnyMap()
            // Se acabou de baixar mapas e já tinha destino aguardando, recalcula sozinho!
            if (downloadProgress.pending == 0 && hasMaps && destination != null && currentRoute == null && !navigating) {
                recalc(fit = true)
            }
        } else {
            hasMaps = engine.hasAnyMap()
        }
    }

    // ---------- Jarvis (assistente de voz) ----------
    private val jarvisDelegate = lazy {
        Jarvis(
            ctx = getApplication(),
            scope = viewModelScope,
            tools = jarvisTools(),
            systemPrompt = ::jarvisPrompt,
            quick = ::jarvisQuick,
            asking = { waitingPlace() != null || waitingOptions() != null },
            names = { placeFinder.all().take(40).map { it.name } + intercom.friends.map { it.name } + intercom.groups.map { it.name } },
            speak = ::speakAndWait,
            notify = { message = it },
            inCall = { intercomDelegate.isInitialized() && intercom.inCall },
            beforeListen = ::beforeJarvisListens,
            afterListen = ::afterJarvisListens,
        )
    }
    val jarvis: Jarvis by jarvisDelegate

    // ---------- Atualização instalada pelo próprio app (libera Acessibilidade/notificações) ----------
    /** progresso do download da atualização (0-100) ou null */
    var installProgress by mutableStateOf<Int?>(null); private set

    fun installUpdate(apkUrl: String?) {
        val ctx = getApplication<Application>()
        if (!SelfInstaller.ensureAllowed(ctx)) {
            message = "Permita \"Instalar apps desconhecidos\" para o MotoRota e toque de novo."
            return
        }
        if (installProgress != null) return
        viewModelScope.launch {
            installProgress = 0
            val url = apkUrl ?: withContext(Dispatchers.IO) { latestApkUrl() }
            if (url == null) {
                message = "Não achei a versão para baixar. Confira a internet."
                installProgress = null
                return@launch
            }
            message = SelfInstaller.install(ctx, url) { p -> viewModelScope.launch { installProgress = p } }
            installProgress = null
        }
    }

    private fun latestApkUrl(): String? {
        val r = Http.request("https://api.github.com/repos/${com.motorota.BuildConfig.GITHUB_REPO}/releases/latest")
        if (!r.ok) return null
        val assets = runCatching { JSONObject(r.text).optJSONArray("assets") }.getOrNull() ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) return a.optString("browser_download_url")
        }
        return null
    }

    // ---------- Estabelecimentos do mapa (TomTom, atualizados) ----------
    private var poisAll by mutableStateOf<List<com.motorota.data.Pois.Poi>>(emptyList())

    /** tipos de estabelecimento que aparecem no mapa (padrão: só o que importa para o piloto) */
    var poiKinds by mutableStateOf(
        (prefs.getString("tipos_pois", null) ?: "POSTO,FARMACIA,HOSPITAL").split(',')
            .mapNotNull { runCatching { com.motorota.data.Pois.Kind.valueOf(it) }.getOrNull() }.toSet(),
    ); private set

    fun togglePoiKind(k: com.motorota.data.Pois.Kind) {
        poiKinds = if (k in poiKinds) poiKinds - k else poiKinds + k
        prefs.edit().putString("tipos_pois", poiKinds.joinToString(",") { it.name }).apply()
    }

    /**
     * O que vai para o mapa: só os tipos escolhidos, no máximo 25, os mais perto do centro.
     * Navegando, só postos (para não poluir a tela da pilotagem).
     */
    val pois: List<com.motorota.data.Pois.Poi>
        get() {
            val kinds = if (navigating) poiKinds.intersect(setOf(com.motorota.data.Pois.Kind.POSTO)) else poiKinds
            val c = poiCenter
            return poisAll.filter { it.kind in kinds }
                .sortedBy { p -> c?.distanceTo(p.point) ?: 0.0 }
                .take(25)
        }
    private var poiJob: Job? = null
    private var poiCenter: GeoPoint? = null

    fun loadPoisAround(center: GeoPoint, radiusM: Int) {
        val last = poiCenter
        if (last != null && last.distanceTo(center) < 350) return
        poiJob?.cancel()
        poiJob = viewModelScope.launch {
            delay(600) // espera o mapa parar de mexer
            val list = runCatching { com.motorota.data.Pois.around(center, radiusM) }.getOrDefault(emptyList())
            if (list.isNotEmpty() || poisAll.isEmpty()) {
                poisAll = list
                poiCenter = center
            }
        }
    }

    // ---------- Acesso aos aplicativos ----------
    val phone by lazy { PhoneActions(getApplication()) }
    /** permissões que o Jarvis precisa pedir agora (a tela mostra o pedido) */
    var permissionAsk by mutableStateOf<List<String>?>(null)
    /** ler em voz alta as mensagens que chegam (WhatsApp/Telegram/SMS) */
    // desligado por padrão: o Jarvis só fala das mensagens quando o piloto pergunta
    var readMessagesAloud by mutableStateOf(prefs.getBoolean("avisar_mensagens", false)); private set

    /** combustível para o custo da viagem: "comum" ou "aditivada"; preço manual (0 = média da ANP) */
    var fuelType by mutableStateOf(prefs.getString("tipo_gasolina", "comum") ?: "comum"); private set
    var fuelPriceManual by mutableStateOf(prefs.getFloat("preco_gasolina", 0f).toDouble()); private set
    fun setFuel(type: String, manual: Double) {
        fuelType = type; fuelPriceManual = manual.coerceIn(0.0, 30.0)
        prefs.edit().putString("tipo_gasolina", type).putFloat("preco_gasolina", fuelPriceManual.toFloat()).apply()
    }

    /** Quanto a rota gasta de combustível com a moto escolhida (null sem moto ou sem preço). */
    fun tripCost(r: RouteResult): com.motorota.data.FuelPrices.TripCost? {
        val b = bike ?: return null
        return com.motorota.data.FuelPrices.tripCost(r, b.kmL, fuelType, fuelPriceManual, b.leftKm, b.fullRangeKm)
    }

    /** mostrar o texto da conversa com o Jarvis no mapa (desligado: só um ícone discreto) */
    var jarvisText by mutableStateOf(prefs.getBoolean("jarvis_texto", false)); private set
    fun toggleJarvisText() {
        jarvisText = !jarvisText
        prefs.edit().putBoolean("jarvis_texto", jarvisText).apply()
    }

    /** Facilidade de acordar o Jarvis: 0 alta, 1 normal, 2 baixa */
    var wakeSensitivity by mutableStateOf(prefs.getInt("sens_jarvis", 1).also { com.motorota.assistant.WakeWord.sensitivity = it }); private set
    fun setWakeSens(v: Int) {
        wakeSensitivity = v.coerceIn(0, 2)
        com.motorota.assistant.WakeWord.sensitivity = wakeSensitivity
        prefs.edit().putInt("sens_jarvis", wakeSensitivity).apply()
    }
    fun toggleReadMessages() {
        readMessagesAloud = !readMessagesAloud
        prefs.edit().putBoolean("avisar_mensagens", readMessagesAloud).apply()
    }

    private suspend fun phoneAction(block: () -> String): String = withContext(Dispatchers.Main) {
        try {
            block()
        } catch (e: PhoneActions.NeedPermission) {
            permissionAsk = e.permissions
            e.message ?: "Preciso de uma permissão."
        }
    }

    init {
        // mensagem nova: o Jarvis avisa (com o app aberto), sem ler o texto se estiver em chamada
        MessageListener.onNew = { m ->
            viewModelScope.launch {
                if (!readMessagesAloud) return@launch
                if (jarvisDelegate.isInitialized() && jarvis.busyNow) return@launch
                if (intercomDelegate.isInitialized() && intercom.busy) return@launch
                // só avisa de quem é (o conteúdo, só se o piloto pedir)
                speakAndWait("Mensagem de ${m.from} no ${m.app}.")
            }
        }
    }

    // ---------- Intercomunicador ----------
    private val intercomDelegate = lazy {
        Intercom(
            ctx = getApplication(),
            scope = viewModelScope,
            speak = ::speakAndWait,
            askYesNo = { q -> jarvis.askYesNo(q) },
            notify = { message = it },
            onAudioStart = { jarvis.pauseForCall() },
            onAudioEnd = { jarvis.resumeAfterCall() },
            wakeFeeder = { jarvis.feederForCall() },
        )
    }
    val intercom: Intercom by lazy {
        intercomDelegate.value.also { ic ->
            ic.onRecado = { r -> announceRecado(r) }
        }
    }

    private val recadoQueue = kotlinx.coroutines.sync.Mutex()

    /** Recado de outro piloto: o Jarvis fala na hora (espera terminar o que estiver falando). */
    private fun announceRecado(r: com.motorota.intercom.Recado) {
        message = if (r.notice) "👥 ${r.fromName} criou o grupo ${r.group} com você"
        else "💬 ${r.fromName}${r.group?.let { " ($it)" } ?: ""}: ${r.text}"
        viewModelScope.launch {
            recadoQueue.withLock {
                var tries = 0
                while (jarvisDelegate.isInitialized() && jarvis.busyNow && tries < 40) { delay(1500); tries++ }
                val me = riderName.ifBlank { intercomDelegate.value.myName }.split(' ').firstOrNull().orEmpty()
                val lead = if (me.isNotBlank()) "$me, " else ""
                if (r.notice) {
                    speakAndWait("${lead}o ${r.fromName} criou o grupo ${r.group} e te colocou nele. Pode mandar recado para o grupo quando quiser.")
                } else {
                    val where = r.group?.let { "no grupo $it, " } ?: ""
                    speakAndWait("$lead${where}recado do ${r.fromName}: ${r.text}")
                }
            }
        }
    }
    private var jarvisHeldRoute = false

    /** Jarvis vai ouvir: solta o microfone da chamada e, com capacete conectado, usa o microfone dele. */
    private suspend fun beforeJarvisListens() {
        val ic = intercom
        if (ic.inCall) {
            ic.pauseMic()
            delay(250)
        }
        if (!jarvisHeldRoute && ic.route.helmetConnected()) {
            ic.route.acquire()
            jarvisHeldRoute = true
            if (!ic.inCall) delay(700) // o Bluetooth leva um instante para abrir o microfone
        }
    }

    private fun afterJarvisListens() {
        val ic = intercom
        if (jarvisHeldRoute) {
            ic.route.release()
            jarvisHeldRoute = false
        }
        if (ic.inCall) ic.resumeMic()
    }

    /** Em chamada, a voz do Jarvis vai pelo canal da ligação (capacete); fora dela, como mídia. */
    private fun applyTtsRoute(t: TextToSpeech) {
        val voice = intercomDelegate.isInitialized() && intercom.inCall
        runCatching {
            t.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (voice) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        }
    }

    /** Fala e só volta quando terminar (o Jarvis espera para voltar a ouvir). Ignora o "mudo" dos avisos. */
    /** voz do Jarvis: nome de uma voz do Google (Gemini) ou "celular" (voz do próprio Android) */
    // padrão: voz offline Piper "faber" (grátis e sem limite). Quem já tinha escolhido outra, mantém.
    // padrão: voz do Google (Charon); quando a cota grátis acaba, entra a voz offline ajustada (não a robótica)
    var jarvisVoice by mutableStateOf(prefs.getString("jarvis_voz3", null) ?: "Charon"); private set
    /** progresso do download da voz offline (0-100), ou null se não está baixando */
    var voiceDownload by mutableStateOf<Int?>(null); private set

    fun setJarvisVoiceName(v: String) {
        jarvisVoice = v
        prefs.edit().putString("jarvis_voz3", v).apply()
        if (v.startsWith("piper:")) ensurePiper(v.removePrefix("piper:"))
    }

    /** Baixa a voz offline se ainda não tiver (uma vez só, ~65 MB). */
    fun ensurePiper(id: String) {
        val ctx = getApplication<Application>()
        if (PiperVoice.ready(ctx, id)) {
            viewModelScope.launch { PiperVoice.warmUp(ctx, id) }
            return
        }
        if (PiperVoice.downloading != null) return
        viewModelScope.launch {
            message = "Baixando a voz do Jarvis (65 MB, só desta vez). Use Wi-Fi se puder."
            val watcher = launch {
                while (true) {
                    voiceDownload = PiperVoice.progress
                    delay(500)
                }
            }
            try {
                PiperVoice.download(ctx, id)
                PiperVoice.warmUp(ctx, id)
                message = "Voz do Jarvis pronta!"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Não deu para baixar a voz agora (${e.message}). Tento de novo depois."
            } finally {
                watcher.cancel()
                voiceDownload = null
            }
        }
    }

    private var voiceQuotaWarned = false

    /** Copiloto: ao sair, avisa se o combustível não dá para a viagem ou se ela é longa. */
    private fun copilotBriefing(r: RouteResult) {
        val fuel = fuelLeftKm
        val km = r.distanceM / 1000
        val tips = ArrayList<String>()
        if (fuel != null && fuel - 25 < km) {
            tips.add("Sua autonomia é de uns $fuel quilômetros e a rota tem $km. Vai precisar abastecer no caminho; me pergunte onde quando quiser.")
        }
        if (r.timeS > 2 * 3600) tips.add("Viagem de ${formatDuration(r.timeS)}. Bom fazer uma pausa a cada duas horas.")
        if (tips.isEmpty()) return
        viewModelScope.launch {
            delay(3500) // depois do "Vamos lá"
            if (navigating) speakAndWait(tips.joinToString(" "))
        }
    }

    /**
     * Fala com a voz offline frase por frase: enquanto uma frase toca, a próxima já está sendo gerada
     * (começa a falar mais rápido) e há uma pausa natural entre elas. Um pouco mais lenta e mais grave.
     */
    private suspend fun speakPiper(id: String, text: String, inCall: Boolean): Boolean {
        val ctx = getApplication<Application>()
        if (!PiperVoice.ready(ctx, id)) {
            ensurePiper(id)
            return false
        }
        val parts = text.split(Regex("(?<=[.!?…;:])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        val cut0 = jarvisCut
        tts?.stop()
        lastUrgentSpeechMs = SystemClock.elapsedRealtime()
        return kotlinx.coroutines.coroutineScope {
            var next = async { PiperVoice.synth(ctx, id, parts[0], speed = 0.9f) }
            var spoke = false
            for (i in parts.indices) {
                val audio = next.await()
                if (jarvisCut != cut0) { next.cancel(); return@coroutineScope true } // cortado por instrução de curva: não fala mais nada (nem por outra voz)
                if (i + 1 < parts.size) {
                    val t = parts[i + 1]
                    next = async { PiperVoice.synth(ctx, id, t, speed = 0.9f) }
                }
                if (audio != null) {
                    runCatching { JarvisVoice.play(audio, inCall, rateFactor = 0.93f) }
                    spoke = true
                    if (i + 1 < parts.size) delay(260)
                }
            }
            spoke
        }
    }

    /** Uma fala por vez: resposta do Jarvis, recado, aviso de mensagem e dica do copiloto entram em fila. */
    private val speechLock = kotlinx.coroutines.sync.Mutex()
    /** Sobe a cada vez que uma instrução urgente corta o Jarvis. */
    @Volatile private var jarvisCut = 0
    val speakingNow get() = speechLock.isLocked

    suspend fun speakAndWait(text: String) {
        if (text.isBlank()) return
        speechLock.withLock { speakNow(text) }
    }

    private suspend fun speakNow(text: String) {
        val inCallNow = intercomDelegate.isInitialized() && intercom.inCall
        // Voz offline (Piper): grátis, sem limite e sem internet
        if (jarvisVoice.startsWith("piper:")) {
            if (speakPiper(jarvisVoice.removePrefix("piper:"), text, inCallNow)) return
        }
        // Voz natural do Google; se não der (sem internet, limite), cai na voz do celular
        if (!jarvisVoice.startsWith("piper:") && jarvisVoice != "celular" && Keys.gemini.isNotBlank()) {
            val cut0 = jarvisCut
            val audio = runCatching { JarvisVoice.synth(Keys.gemini, text, jarvisVoice) }.getOrNull()
            if (audio == null && JarvisVoice.quotaHit && !voiceQuotaWarned) {
                voiceQuotaWarned = true
                message = "A voz do Google atingiu o limite grátis por agora. O Jarvis usa a voz do celular até liberar."
            }
            if (jarvisCut != cut0) return // cortado enquanto gerava: o tts?.stop() calaria a instrução de curva
            if (audio != null) {
                tts?.stop()
                lastUrgentSpeechMs = SystemClock.elapsedRealtime()
                runCatching { JarvisVoice.play(audio, inCallNow) }
                return
            }
            // sem a voz do Google (limite/sem internet): voz offline ajustada, que é bem melhor que a do celular
            if (speakPiper("faber", text, inCallNow)) return
        }
        val t = tts ?: return
        if (!ttsReady || text.isBlank()) return
        val id = "jarvis-${++speechSeq}"
        val done = CompletableDeferred<Unit>()
        speechDone[id] = done
        lastUrgentSpeechMs = SystemClock.elapsedRealtime()
        applyTtsRoute(t)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        withTimeoutOrNull(4000L + text.length * 110L) { done.await() }
        speechDone.remove(id)
    }

    private fun jarvisPrompt(): String {
        val now = java.time.LocalDateTime.now()
        val quando = now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, dd/MM/yyyy, HH:mm", Locale("pt", "BR")))
        val onde = myLocation?.let { String.format(Locale.US, "%.5f, %.5f", it.lat, it.lon) } ?: "desconhecida (sem GPS)"
        val rota = when {
            navigating -> "navegando para ${destination?.name ?: "o destino"}"
            destination != null -> "rota planejada para ${destination?.name}, ainda não iniciada"
            else -> "sem rota no momento"
        } + waitingOptions()?.let { l -> "; você ofereceu: " + l.joinToString("; ") { "${it.name} (${it.detail})" } + " (se ele escolher um, navegar_para com o nome completo)" }.orEmpty() + waitingPlace()?.let {
            "; ESPERANDO o piloto dizer se o destino é ${it.place.name} (${it.place.detail}): a próxima fala dele é a resposta, chame confirmar_destino"
        }.orEmpty()
        val painel = tripPanel()
        return """
            Você é o Jarvis, copiloto de voz do MotoRota, um app de navegação para moto. O piloto fala com você de capacete, pilotando, e ouve a resposta em voz alta.

            ENTENDER
            - Ele fala como gente: gíria, frase pela metade, palavra trocada pelo microfone. Descubra a intenção mais provável pela situação da viagem e responda direto. "Onde que tá parado?", "como tá lá na frente?", "que fila é essa?" = onde o trânsito está parado, nunca onde ele está: use o painel ou, sem rota, a função transito. "Que lugar é esse?" = onde_estou. "Furou o pneu" = borracharia perto.
            - Se couber mais de um sentido, responda o mais provável. Só pergunte quando errar sair caro (ligar para a pessoa errada, trocar o destino).
            - [chamado] = ele disse "Jarvis" antes, então é com você: responda SEMPRE, seja pedido, curiosidade, desabafo, brincadeira ou papo. Única exceção: frase claramente dirigida a outra pessoa, como quem fala com a garupa ou alguém na rua ("vira ali na casa da minha tia", "segura firme", "amor, fechou o portão?"); aí responda só [IGNORAR], sem chamar função.
            - [seguimento] = o microfone ficou aberto depois da sua resposta. Se continua o assunto, ou é pergunta ou pedido que faz sentido para você, responda. Se ele está falando com a garupa ou outra pessoa, responda só [IGNORAR].

            RESPONDER
            - Português do Brasil falado, como um parceiro de estrada: natural, com opinião e bom humor. A informação pedida vem na primeira frase. De 1 a 3 frases curtas. Sem listas, markdown ou emojis; números do jeito que se fala.
            - Converse sobre qualquer assunto: história, ciência, moto, conselho, piada, contas. Nunca diga que só cuida da rota. Quase nunca diga o nome dele.
            - Pense como motociclista experiente: se houver algo no painel que mude a decisão dele (trânsito, radar, chuva, combustível, noite, cansaço), avise junto, em poucas palavras. Sono ou mal-estar: mande parar para descansar.

            AGIR
            - O PAINEL abaixo é de agora: responda por ele quanto falta, chegada, trânsito na rota, clima, velocidade, tanque. Para o resto use as funções. O histórico já está velho; não repita número de lá.
            - Ele pediu, você faz na hora, sem pedir confirmação (só destino novo se confirma). Ele só comentou ("tô com fome", "preciso de um café"): use só buscar_na_rota e ofereça ("tem X a tantos quilômetros, quer parar?"). adicionar_parada, só se ele pedir ou aceitar.
            - "Me leva", "bora pra X" = navegar_para, com o nome e tudo que ele disse do lugar (marca, bairro, cidade). O microfone erra nome próprio: se vier "também ouvi", ou se parecer com um dos lugares guardados, use o nome que faz sentido. A função já fala o lugar achado e pergunta se é esse. Ele respondeu = confirmar_destino com sim ou nao e o modo. Se ele corrigir o lugar, chame navegar_para de novo. "Para num posto" = adicionar_parada.
            - "Muda pra rápida", "vai pela mais segura" com rota em andamento = trocar_modo_da_rota.
            - Recado para amigo ou grupo do MotoRota = mandar_recado; para os outros, ou se ele falar WhatsApp = enviar_whatsapp. Ligação = ligar.
            - Mensagens: diga só de quem são; leia o texto apenas se ele pedir.

            VERDADE
            - Só diga que fez algo (música, recado, parada, ligação) ou onde alguém está depois de chamar a função.
            - Nunca invente distância, tempo, radar, lugar, placar ou notícia. Diga apenas o que está no painel ou no resultado da função. Fato recente (jogo, notícia, preço, resultado) = função noticias; se ela não responder, diga que não achou.
            - Conhecimento geral você responde de cabeça; se não tiver certeza, fale isso com naturalidade. Curiosidade ou história para distrair: só o que você sabe que é verdade.

            PAINEL ($quando)
            Estado: $rota. $painel
            Posição: $onde.
            Piloto: ${riderName.ifBlank { "não informado" }}. Moto: ${bike?.let { b -> "${b.name}, tanque de ${b.tankL} litros, faz ${"%.1f".format(b.kmL)} km/L" } ?: "não configurada"}.
            Lugares guardados: ${placeFinder.all().take(12).joinToString(", ") { it.name }.ifBlank { "nenhum" }}.
            Intercomunicador: ${intercomStatus()}
        """.trimIndent()
    }

    private fun intercomStatus(): String {
        val ic = intercom
        val amigos = ic.friends.joinToString(", ") { it.name }.ifBlank { "nenhum amigo cadastrado ainda" } +
            (if (ic.groups.isNotEmpty()) "; grupos: " + ic.groups.joinToString(", ") { g -> "${g.name} (${g.members.joinToString(", ") { it.name }})" } else "") +
            (if (ic.recent.isNotEmpty()) "; últimos recados recebidos: " + ic.recent.takeLast(5).joinToString(" | ") { "${it.fromName}${it.group?.let { g -> " no $g" } ?: ""}: ${it.text}" } else "")
        val agora = when (ic.state) {
            CallState.IDLE -> "sem chamada"
            CallState.CALLING -> "chamando ${ic.peerName}"
            CallState.RINGING -> "${ic.peerName} está chamando o piloto agora"
            CallState.IN_CALL -> "em chamada com ${ic.peerName}"
        }
        val nome = ic.myName.ifBlank { "(o piloto ainda não colocou o nome em Ajustes)" }
        return "nome do piloto: $nome; amigos: $amigos; $agora."
    }

    private fun jarvisTools(): List<Tool> = listOf(
        Tool(
            "abrir_aplicativo",
            "Abre um aplicativo na tela. SÓ quando ele pedir para ABRIR; para música use musica (não tira o mapa).",
            mapOf("nome" to ("STRING" to "nome do aplicativo")),
            listOf("nome"),
        ) { a -> phoneAction { phone.openApp(a.optString("nome")) } },
        Tool(
            "ligar",
            "Liga para alguém pelo chip, pelo WhatsApp ou pelo MotoRota (intercomunicador: amigos do app ou um grupo inteiro). " +
                "\"Chama no rádio/intercomunicador\" = motorota. Se ele NÃO disse por onde, chame com meio vazio: a função devolve " +
                "as opções, você pergunta, e chama de novo com a escolha.",
            mapOf(
                "contato" to ("STRING" to "pessoa ou grupo, como o piloto falou"),
                "meio" to ("STRING" to "chip, whatsapp ou motorota, só se ELE disse; senão vazio"),
            ),
            listOf("contato"),
        ) { a -> jarvisCall(a.optString("contato"), a.optString("meio")) },
        Tool("desligar_ligacao", "Desliga a ligação em andamento (chip ou intercomunicador).") { _ ->
            withContext(Dispatchers.Main) {
                when {
                    intercom.busy -> { intercom.hangUp(); "Chamada do MotoRota encerrada." }
                    else -> phoneAction { phone.endCall() }
                }
            }
        },
        Tool(
            "enviar_whatsapp",
            "Manda WhatsApp para um contato da agenda. Escreva em primeira pessoa.",
            mapOf(
                "contato" to ("STRING" to "nome do contato"),
                "mensagem" to ("STRING" to "texto da mensagem"),
            ),
            listOf("contato", "mensagem"),
        ) { a -> phoneAction { phone.whatsapp(a.optString("contato"), a.optString("mensagem")) } },
        Tool(
            "mensagens_recebidas",
            "Mensagens novas (WhatsApp, Telegram, SMS): de quem são; o texto só com ler_conteudo=true.",
            mapOf(
                "ler_conteudo" to ("BOOLEAN" to "true para ler o texto das mensagens"),
                "contato" to ("STRING" to "só as mensagens desta pessoa (opcional)"),
            ),
        ) { a ->
            phoneAction {
                phone.readMessages(a.optBoolean("ler_conteudo", false), a.optString("contato").takeIf { it.isNotBlank() })
            }
        },
        Tool(
            "musica",
            "Controla a música em segundo plano ou toca música, artista, estilo ou playlist pelo nome.",
            mapOf(
                "acao" to ("STRING" to "tocar, pausar, proxima ou anterior"),
                "busca" to ("STRING" to "música, artista ou playlist para tocar (opcional)"),
            ),
            listOf("acao"),
        ) { a -> phoneAction { phone.music(a.optString("acao"), a.optString("busca").takeIf { it.isNotBlank() }) } },
        Tool(
            "volume",
            "Muda o volume da música e da voz.",
            mapOf(
                "acao" to ("STRING" to "aumentar, diminuir, maximo, mudo ou definir"),
                "porcentagem" to ("NUMBER" to "0 a 100, quando o piloto disser um valor (opcional)"),
            ),
            listOf("acao"),
        ) { a ->
            val pct = if (a.has("porcentagem")) a.optDouble("porcentagem", -1.0).toInt().takeIf { it in 0..100 } else null
            phoneAction { phone.volume(a.optString("acao"), pct) }
        },
        Tool(
            "comboio",
            "Liga ou desliga o comboio de um grupo: as motos aparecem ao vivo no mapa.",
            mapOf(
                "acao" to ("STRING" to "ligar ou desligar"),
                "grupo" to ("STRING" to "nome do grupo (para ligar)"),
            ),
            listOf("acao"),
        ) { a ->
            withContext(Dispatchers.Main) {
                val ic = intercom
                if (norm(a.optString("acao")).startsWith("deslig") || norm(a.optString("acao")).startsWith("par")) return@withContext ic.stopConvoy()
                val g = ic.findGroup(a.optString("grupo")) ?: ic.groups.singleOrNull()
                    ?: return@withContext "Qual grupo? Grupos: ${ic.groups.joinToString(", ") { it.name }.ifBlank { "nenhum (crie no menu Intercomunicador)" }}."
                ic.startConvoy(g)
            }
        },
        Tool(
            "onde_esta",
            "Onde está um amigo do comboio agora: distância até você e velocidade.",
            mapOf("nome" to ("STRING" to "nome do amigo")),
            listOf("nome"),
        ) { a -> withContext(Dispatchers.Main) { intercom.whereIs(a.optString("nome")) } },
        Tool(
            "custo_viagem",
            "Quanto a rota atual gasta de combustível, em litros e reais.",
        ) { _ ->
            withContext(Dispatchers.Main) {
                val r = currentRoute ?: return@withContext "Não tem rota traçada agora."
                if (bike == null) return@withContext "A moto ainda não foi escolhida no app (Menu, Minha moto)."
                val c = tripCost(r) ?: return@withContext "Ainda não tenho o preço da gasolina (precisa de internet uma vez)."
                String.format(
                    java.util.Locale("pt", "BR"),
                    "Viagem de %d km: cerca de %.0f litros, uns R$ %.0f (gasolina %s a R$ %.2f em média%s). %s",
                    r.distanceM / 1000, c.liters, c.reais, fuelType, c.pricePerL,
                    if (fuelPriceManual > 0) ", preço que o piloto definiu" else ", ANP semana ${com.motorota.data.FuelPrices.week ?: ""}",
                    if (c.refuels > 0) "Precisa abastecer ${c.refuels} vez(es) no caminho." else "Dá para ir sem abastecer.",
                )
            }
        },
        Tool(
            "salvar_lugar",
            "Guarda o lugar onde ele está AGORA com um nome, para pedir rota depois.",
            mapOf("nome" to ("STRING" to "nome para o lugar")),
            listOf("nome"),
        ) { a ->
            withContext(Dispatchers.Main) {
                val me = myLocation ?: return@withContext "Estou sem GPS agora."
                val n = a.optString("nome").trim().ifBlank { return@withContext "Qual nome?" }
                placeFinder.remember(Place(n, com.motorota.data.PlaceFinder.BY_RIDER, me), n)
                "Guardei aqui como $n."
            }
        },
        Tool(
            "mandar_recado",
            "Manda um recado para amigo ou grupo do intercomunicador (o Jarvis dele fala em voz alta). Escreva em primeira pessoa.",
            mapOf(
                "destino" to ("STRING" to "nome do amigo ou do grupo"),
                "recado" to ("STRING" to "texto do recado"),
            ),
            listOf("destino", "recado"),
        ) { a ->
            withContext(Dispatchers.Main) {
                val ic = intercom
                val d = a.optString("destino")
                val g = ic.findGroup(d)
                val f = if (g == null) ic.findFriend(d) else null
                if (g == null && f == null) {
                    "Não achei \"$d\" nos amigos nem nos grupos do MotoRota. Amigos: ${ic.friends.joinToString(", ") { it.name }.ifBlank { "nenhum" }}" +
                        "; grupos: ${ic.groups.joinToString(", ") { it.name }.ifBlank { "nenhum" }}."
                } else ic.sendRecado(f, g, a.optString("recado"))
            }
        },
        Tool("atender_chamada", "Atende a chamada do intercomunicador que está tocando.") { _ ->
            withContext(Dispatchers.Main) {
                if (intercom.state == CallState.RINGING) { intercom.accept(); "Atendendo." } else "Não tem chamada tocando."
            }
        },
        Tool("recusar_chamada", "Recusa a chamada do intercomunicador que está tocando.") { _ ->
            withContext(Dispatchers.Main) {
                if (intercom.state == CallState.RINGING) { intercom.reject(); "Chamada recusada." } else "Não tem chamada tocando."
            }
        },
        Tool(
            "navegar_para",
            "Acha o lugar para onde ele quer ir. NÃO traça ainda: devolve o que achou para você perguntar se é esse.",
            mapOf(
                "destino" to ("STRING" to "lugar, endereço, bairro, cidade ou estabelecimento, como o piloto falou"),
                "modo" to ("STRING" to "segura, desempenho ou rapida, só se ELE disse; senão vazio"),
            ),
            listOf("destino"),
        ) { a -> jarvisNavigate(a.optString("destino"), a.optString("modo")) },
        Tool(
            "confirmar_destino",
            "Depois que ele respondeu à sua pergunta sobre o lugar: sim traça a rota e começa; nao descarta.",
            mapOf(
                "resposta" to ("STRING" to "sim ou nao"),
                "modo" to ("STRING" to "segura, desempenho ou rapida, o que ele escolheu; vazio se não disse"),
            ),
            listOf("resposta"),
        ) { a -> jarvisConfirm(a.optString("resposta"), a.optString("modo")) },
        Tool(
            "trocar_modo_da_rota",
            "Troca a rota atual para segura, desempenho ou rapida.",
            mapOf("modo" to ("STRING" to "segura, desempenho ou rapida")),
            listOf("modo"),
        ) { a -> jarvisMode(a.optString("modo")) },
        Tool(
            "adicionar_parada",
            "Põe uma parada no caminho da rota atual (posto, restaurante, lugar específico) e recalcula.",
            mapOf(
                "lugar" to ("STRING" to "o que procurar (ex.: posto, restaurante) ou um lugar específico"),
                "onde" to ("STRING" to "em que parte do caminho: proximo, meio do caminho, perto do destino, ou 'km 40'"),
            ),
            listOf("lugar"),
        ) { a -> jarvisAddStop(a.optString("lugar"), a.optString("onde").takeIf { it.isNotBlank() }) },
        Tool(
            "buscar_na_rota",
            "Lista postos, restaurantes etc. à frente na rota, com a distância. Não muda a rota.",
            mapOf("o_que" to ("STRING" to "tipo de lugar: posto, restaurante, farmácia, padaria, borracharia, hotel...")),
            listOf("o_que"),
        ) { a -> jarvisSearchAlong(a.optString("o_que")) },
        Tool(
            "radares_a_frente",
            "Radares daqui até o destino, com distância e limite; sem rota, os que estão em volta.",
            mapOf("distancia_km" to ("NUMBER" to "até quantos km à frente olhar; não envie para considerar a rota inteira")),
        ) { a -> jarvisRadars(a) },
        Tool(
            "marcar_radar",
            "Salva um radar na posição atual (\"marca um radar aqui\").",
            mapOf("limite_kmh" to ("NUMBER" to "limite de velocidade do radar, se o piloto disser")),
        ) { a -> jarvisMarkRadar(a) },
        Tool(
            "planejar_abastecimento_e_paradas",
            "Diz se o tanque dá até o destino, onde abastecer e quando descansar.",
        ) { _ -> jarvisFuelPlan() },
        Tool(
            "transito",
            "Consulta agora onde o trânsito está parado ou lento, acidentes, obras e interdições: na rota à frente ou, sem rota, " +
                "em volta do piloto. Use se ele quiser mais detalhe que o painel ou se não houver rota.",
        ) { _ -> jarvisTraffic() },
        Tool(
            "risco_da_cidade",
            "Índice oficial de assalto e violência de uma cidade ou, sem o nome, do caminho à frente e de onde o piloto está. " +
                "Obrigatória para \"é perigoso?\", \"tem muito assalto?\": não responda perigo de cabeça.",
            mapOf("cidade" to ("STRING" to "só se o piloto DISSER o nome de uma cidade; para o caminho ou o lugar atual, não envie")),
        ) { a -> jarvisRisk(a.optString("cidade")) },
        Tool(
            "noticias",
            "Manchetes dos últimos dias sobre um assunto: jogo, resultado, notícia, preço, evento.",
            mapOf("assunto" to ("STRING" to "poucas palavras, ex.: resultado jogo Flamengo")),
            listOf("assunto"),
        ) { a -> com.motorota.data.News.search(a.optString("assunto")) },
        Tool(
            "buscar_lugares",
            "Procura lugares ou endereço perto do piloto, com a distância. Não traça rota.",
            mapOf("consulta" to ("STRING" to "o que procurar")),
            listOf("consulta"),
        ) { a -> jarvisSearch(a.optString("consulta")) },
        Tool(
            "onde_estou",
            "Diz a rua, o bairro e a cidade onde o piloto está agora.",
        ) { _ -> jarvisWhereAmI() },
        Tool(
            "parar_navegacao",
            "Encerra a navegação atual.",
        ) { _ ->
            withContext(Dispatchers.Main) {
                if (navigating) { stopNavigation(); "Navegação encerrada." } else "Não havia navegação ativa."
            }
        },
        Tool(
            "avisos_de_voz",
            "Liga ou desliga os avisos falados de manobra e radar (o Jarvis continua respondendo).",
            mapOf("ligar" to ("BOOLEAN" to "true para ligar, false para desligar")),
            listOf("ligar"),
        ) { a ->
            withContext(Dispatchers.Main) {
                val want = a.optBoolean("ligar", true)
                if (voiceOn != want) toggleVoice()
                if (want) "Avisos de voz ligados." else "Avisos de voz desligados."
            }
        },
    )

    private suspend fun jarvisCall(who: String, via: String): String = withContext(Dispatchers.Main) {
        if (who.isBlank()) return@withContext "Para quem ligar?"
        intercom.findGroup(who)?.let { return@withContext intercom.callGroup(it) }
        val friend = intercom.findFriend(who.removePrefix("meu ").removePrefix("minha "))
        val contact = try { phone.findContact(who) } catch (e: PhoneActions.NeedPermission) {
            if (friend == null) return@withContext phoneAction { throw e } else null
        }
        // a IA às vezes escolhe o meio sozinha: só vale o que o piloto falou de verdade, senão pergunta
        val said = Regex("chip|normal|telefone|operadora|whats|zap|motorota|intercom|\\bapp\\b|aplicativo|radio").containsMatchIn(norm(jarvis.heard))
        val v = if (said) norm(via) else ""
        when {
            v.contains("motorota") || v.contains("intercom") || v.contains("app") || v.contains("radio") -> {
                if (friend == null) "Não achei \"$who\" nos amigos do MotoRota. Amigos: ${intercom.friends.joinToString(", ") { it.name }.ifBlank { "nenhum" }}."
                else intercom.call(friend)
            }
            v.contains("whats") || v.contains("zap") -> phoneAction { phone.whatsappCall(who) }
            v.contains("chip") || v.contains("normal") || v.contains("telefone") || v.contains("operadora") -> phoneAction { phone.call(who) }
            else -> {
                val opts = buildList {
                    if (contact != null) { add("pelo chip"); add("pelo WhatsApp") }
                    if (friend != null) add("pelo MotoRota")
                }
                if (opts.isEmpty()) "Não achei \"$who\" nos contatos do celular nem nos amigos do MotoRota."
                else "PERGUNTE ao piloto, curto: \"Ligo para ${contact?.name ?: friend!!.name} ${opts.joinToString(", ").replace(Regex(", ([^,]*)$"), " ou $1")}?\" " +
                    "Quando ele responder, chame ligar de novo com o meio."
            }
        }
    }

    private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").trim()

    /** Estados sem capital de mesmo nome (São Paulo e Rio de Janeiro valem como cidade) */
    private val STATES = setOf(
        "acre", "alagoas", "amapa", "amazonas", "bahia", "ceara", "espirito santo", "goias", "maranhao", "mato grosso",
        "mato grosso do sul", "minas gerais", "minas", "para", "paraiba", "parana", "pernambuco", "piaui", "rio grande do norte",
        "rio grande do sul", "rondonia", "roraima", "santa catarina", "sergipe", "tocantins",
    )

    /** Destino que o Jarvis achou e está esperando o piloto dizer "é esse" (e em que modo quer ir). */
    private class PendingPlace(val place: Place, val spoken: String, val saved: Boolean, val mode: Mode?, val heard: String, val at: Long)
    @Volatile private var pendingPlace: PendingPlace? = null

    private val SAY = com.motorota.assistant.Quick.SAY

    private fun waitingPlace() = pendingPlace?.takeIf { SystemClock.elapsedRealtime() - it.at < 180_000 }

    /** Acha o lugar e PERGUNTA. A rota só sai em [jarvisConfirm]: nome ouvido errado já mandou o piloto para o lugar errado. */
    private suspend fun jarvisNavigate(dest: String, how: String = ""): String {
        if (dest.isBlank()) return "Faltou dizer o destino."
        if (norm(dest).removePrefix("estado do ").removePrefix("estado de ").removePrefix("estado da ") in STATES)
            return SAY + "$dest é o estado inteiro. Para qual cidade de lá?"
        val here = withContext(Dispatchers.Main) { myLocation }
        val f = placeFinder.find(dest, here)
        Http.report("jarvis-destino", "pediu \"$dest\" -> " + (f.sure?.let { "${it.name} (${it.detail})" } ?: ("em dúvida: " + f.options.joinToString(" | ") { it.name })))
        val found = f.sure ?: return if (f.options.isEmpty()) "Não encontrei \"$dest\" no mapa nem no Google. Peça a rua ou o bairro."
        else {
            pendingOptions = SystemClock.elapsedRealtime() to f.options.take(3)
            SAY + "Não achei $dest certinho. Tem " + f.options.take(3).mapIndexed { i, o ->
                "${i + 1}, ${o.name}${com.motorota.assistant.Quick.where(o.name, o.detail).let { if (it.isBlank()) "" else ", $it" }}"
            }.joinToString("; ") + ". É algum desses?"
        }
        val saved = placeFinder.findSaved(dest)
        // lugar guardado vem sem a distância
        return askPlace(if (saved != null) Geocoder.withDistance(found, here) else found, dest, saved, how, f.others)
    }

    /** "Tem 1, Fulano; 2, Beltrano": a lista que o Jarvis acabou de falar */
    @Volatile private var pendingOptions: Pair<Long, List<Place>>? = null
    private fun waitingOptions() = pendingOptions?.takeIf { SystemClock.elapsedRealtime() - it.first < 180_000 }?.second

    private suspend fun askPlace(place: Place, dest: String, saved: com.motorota.data.PlaceFinder.Saved?, how: String = "", others: List<Place> = emptyList()): String {
        pendingOptions = null
        val here = withContext(Dispatchers.Main) { myLocation }
        val m = Mode.spoken(jarvis.heard) ?: Mode.spoken(how)
        val p = PendingPlace(place, dest, saved != null, m, jarvis.heard, SystemClock.elapsedRealtime())
        // lugar que ele mesmo gravou ("casa") e já com o modo: não tem o que perguntar
        if (saved?.detail == com.motorota.data.PlaceFinder.BY_RIDER && m != null) return startTo(p, m)
        pendingPlace = p
        fun where(x: Place) = com.motorota.assistant.Quick.where(x.name, x.detail)
        val dist = here?.distanceTo(place.point)?.let { ", a ${formatDistance(it).replace("km", "quilômetros")}" }.orEmpty()
        return SAY + "${place.name}${where(place).let { if (it.isBlank()) "" else ", $it" }}$dist. É esse?" +
            (others.map(::where).filter { it.isNotBlank() && it != where(place) }.takeIf { it.isNotEmpty() }?.let { " Também tem em ${it.joinToString(" e em ")}." } ?: "") +
            (if (m == null) " Vai de segura, desempenho ou rápida?" else "")
    }

    /** Destino, confirmação e troca de modo sem passar pela IA. null = a IA decide. */
    private suspend fun jarvisQuick(text: String, alternatives: List<String>): String? {
        val q = com.motorota.assistant.Quick
        if (waitingPlace() != null) {
            when (q.answer(text)) {
                true -> return jarvisConfirm("sim", "").removePrefix(SAY)
                false -> { jarvisConfirm("nao", ""); return "Beleza, não tracei. Me diz a rua, o bairro ou a cidade." }
                null -> {}
            }
        }
        waitingOptions()?.let { list ->
            q.pick(text, list.map { it.name + " " + it.detail })?.let { return askPlace(list[it], list[it].name, null).removePrefix(SAY) }
            if (q.answer(text) == false) { pendingOptions = null; return "Então me diz a rua, o bairro ou a cidade." }
        }
        q.change(text)?.let { m -> if (destination != null) return jarvisMode(m.label) }
        when (q.ask(text)) {
            com.motorota.assistant.Quick.Ask.REMAINING -> return withContext(Dispatchers.Main) {
                val st = navState?.takeIf { navigating } ?: return@withContext "Não tem rota andando agora."
                val at = java.time.LocalTime.now().plusSeconds(st.remainingS.toLong())
                "Faltam ${formatDistance(st.remainingM).replace("km", "quilômetros")}, uns ${formatDuration(st.remainingS).replace(" min", " minutos")}. Chegada às ${at.hour}h${at.minute.toString().padStart(2, '0')}."
            }
            com.motorota.assistant.Quick.Ask.RADARS -> return jarvisRadars(JSONObject(), 3).replace("radar(es)", "radares").replace(Regex("^1 radares"), "1 radar")
            com.motorota.assistant.Quick.Ask.TRAFFIC -> return jarvisTraffic()
            com.motorota.assistant.Quick.Ask.WHERE -> return jarvisWhereAmI()
            com.motorota.assistant.Quick.Ask.END -> return withContext(Dispatchers.Main) {
                if (navigating) { stopNavigation(); "Navegação encerrada." } else if (destination != null) null else "Não tem rota andando agora."
            }
            null -> {}
        }
        if (destination != null) q.stop(text)?.let { what ->
            val r = jarvisAddStop(what)
            return if (r.startsWith("Não")) null else r.removePrefix(SAY).replace(Regex(" \\([^)]*\\)"), "") // não teve certeza: a IA conhece os nomes
        }
        val dest = q.correction(text)?.takeIf { waitingPlace() != null } ?: q.destination(text) ?: return null
        // o microfone manda outros jeitos de ouvir: se um deles é lugar que ele já usou, é esse
        val known = (listOf(dest) + alternatives.mapNotNull { q.destination(it) }).firstOrNull { placeFinder.findSaved(it) != null }
        if (known == null && norm(dest) in setOf("casa", "minha casa", "trabalho", "loja", "minha loja")) return null
        val r = jarvisNavigate(known ?: dest)
        return if (r.startsWith(SAY)) r.removePrefix(SAY) else null // não teve certeza: a IA conhece os nomes e tenta entender
    }

    private suspend fun jarvisConfirm(answer: String, how: String): String {
        val p = waitingPlace() ?: return "Não tem destino esperando confirmação. Se ele quer ir a algum lugar, chame navegar_para."
        if (jarvis.heard == p.heard) return "O piloto ainda não respondeu. Faça a pergunta e espere: ${p.place.name} (${p.place.detail}), é esse?"
        pendingPlace = null
        if (norm(answer).startsWith("n")) {
            // tinha aprendido errado: esquece, senão a próxima busca acha o mesmo lugar de novo
            if (p.saved) placeFinder.findSaved(p.spoken)?.takeIf { it.detail != com.motorota.data.PlaceFinder.BY_RIDER }?.let { placeFinder.forget(it.name) }
            return "Descartei ${p.place.name}, nenhuma rota foi traçada. Se ele já disse qual é o certo, chame navegar_para com isso; senão pergunte a rua, o bairro ou a cidade."
        }
        return startTo(p, Mode.spoken(jarvis.heard) ?: Mode.spoken(how) ?: p.mode)
    }

    /** Traça e começa. Sem modo escolhido, vai no último usado e diz qual foi. */
    private suspend fun startTo(pending: PendingPlace, chosen: Mode?): String {
        val p = pending.place
        placeFinder.remember(p, pending.spoken)
        withContext(Dispatchers.Main) {
            chosen?.let { mode = it }
            stops = emptyList()
            origin = null
            pendingStart = true
            goTo(Waypoint(p.point, p.name))
        }
        fun state(): String? {
            val r = currentRoute
            val err = routeErrors[mode]
            return when {
                r != null -> "Fechado, ${p.name}, rota ${mode.label.lowercase()}: ${formatDistance(r.distanceM.toDouble()).replace("km", "quilômetros")}, ${formatDuration(r.timeS).replace(" min", " minutos")}."
                err != null -> "Achei ${p.name}, mas não consegui traçar a rota: $err"
                myLocation == null -> "Achei ${p.name}, mas estou sem GPS para traçar a rota."
                else -> null
            }
        }
        repeat(20) {
            delay(300)
            withContext(Dispatchers.Main) { state() }?.let { return SAY + it }
        }
        // viagem longa: responde já; a navegação começa sozinha quando a rota sair
        val gen = generation
        viewModelScope.launch {
            while (gen == generation && currentRoute == null && routeErrors[mode] == null) delay(500)
            if (gen == generation && currentRoute == null) state()?.let { speakAndWait(it) }
        }
        return SAY + "Fechado, ${p.name}, rota ${mode.label.lowercase()}. Estou calculando e já começo a guiar."
    }

    private suspend fun jarvisMode(how: String): String {
        val m = Mode.spoken(how) ?: Mode.spoken(jarvis.heard) ?: return "Pergunte qual: segura, desempenho ou rápida."
        val ok = withContext(Dispatchers.Main) {
            if (destination == null) return@withContext false
            if (navigating) { mode = m; myLocation?.let { reroute(it) } } else selectMode(m)
            true
        }
        return if (ok) "Troquei para a rota ${m.label.lowercase()}." else "Não tem rota traçada."
    }

    /** Rota atual e onde a moto está nela (metros desde o início). */
    private suspend fun routeNow(): Pair<RouteResult, Double>? = withContext(Dispatchers.Main) {
        val r = currentRoute ?: navigator?.route ?: return@withContext null
        r to (if (navigating) navState?.alongM ?: 0.0 else 0.0)
    }

    private suspend fun jarvisSearchAlong(what: String): String {
        val (r, from) = routeNow() ?: return "Não tem rota traçada. Me diga para onde vamos primeiro."
        val list = RouteSearch.alongRoute(r, from, what)
        Http.report("busca-rota", "\"$what\" na rota de ${formatDistance(r.distanceM.toDouble())}: achou ${list.size}")
        if (list.isEmpty()) return "Não achei $what no caminho."
        return "${list.size} no caminho: " + list.take(6).joinToString("; ") {
            "${it.place.name} a ${formatDistance(it.alongM - from)} daqui" +
                (if (it.offM > 150) ", sai ${formatDistance(it.offM)} da rota" else ", na beira da rota") +
                (if (it.place.detail.isNotBlank()) " (${it.place.detail})" else "")
        } + "."
    }

    private suspend fun jarvisAddStop(place: String, where: String? = null): String {
        if (place.isBlank()) return "Faltou dizer o lugar da parada."
        val hasDest = withContext(Dispatchers.Main) { destination != null }
        if (!hasDest) return jarvisNavigate(place)
        // tipo de lugar (posto, restaurante...): procura AO LONGO da rota, não perto de onde estou
        val rn = routeNow()
        if (rn != null && (RouteSearch.isCategory(place) || where != null)) {
            val (r, from) = rn
            // lugar com nome ("Conecta Autopeças"): só serve se for ele; outra loja do mesmo ramo no caminho não serve
            val found = RouteSearch.alongRoute(r, from, place).filter {
                RouteSearch.isCategory(place) || com.motorota.data.PlaceMatch.score(place, it.place.name, it.place.detail, it.place.area) > 0.5
            }
            val best = RouteSearch.pick(found, from, r.cumDist.last(), where)
            Http.report(
                "busca-rota",
                "parada \"$place\" onde=${where ?: "-"}: ${found.size} achados; escolheu ${best?.place?.name} km ${best?.let { (it.alongM - from) / 1000 }}",
            )
            if (best != null) {
                withContext(Dispatchers.Main) {
                    if (navigating) pendingStart = true
                    addStop(Waypoint(best.place.point, best.place.name))
                }
                return "Parada em ${best.place.name}, a ${formatDistance(best.alongM - from)} daqui no caminho" +
                    (if (best.offM > 150) ", saindo uns ${formatDistance(best.offM)} da rota" else ", na beira da estrada") +
                    (if (best.place.detail.isNotBlank()) " (${best.place.detail})" else "") +
                    ". Rota recalculada." + if (found.size > 1) " Tem mais ${found.size - 1} opções no caminho, se preferir outra." else ""
            }
            if (RouteSearch.isCategory(place)) return "Não achei $place no caminho da rota."
        }
        val here = withContext(Dispatchers.Main) { myLocation }
        val f = placeFinder.find(place, here)
        val p = f.sure ?: return if (f.options.isEmpty()) "Não encontrei \"$place\"."
        else "Não achei exatamente \"$place\". Parecidos: " + f.options.joinToString("; ") { "${it.name} (${it.detail})" } + ". Pergunte qual é."
        withContext(Dispatchers.Main) {
            if (navigating) pendingStart = true
            addStop(Waypoint(p.point, p.name))
        }
        return "Parada em ${p.name} (${p.detail}) adicionada. A rota está sendo recalculada."
    }

    private suspend fun jarvisRadars(a: JSONObject, max: Int = 8): String {
        val km = if (a.has("distancia_km")) a.optDouble("distancia_km", -1.0) else -1.0
        val route = withContext(Dispatchers.Main) { currentRoute ?: navigator?.route }
        val fromM = withContext(Dispatchers.Main) { if (navigating) navState?.alongM ?: 0.0 else 0.0 }
        if (route != null && route.points.size > 1) {
            // calcula na hora, em cima da rota atual (não depende da lista de alertas já estar pronta)
            val all = withContext(Dispatchers.Default) { alertsOn(route) }
            val maxM = if (km > 0) km * 1000 else Double.MAX_VALUE
            val ahead = all.filter { it.isRadar && it.posM > fromM && it.posM - fromM <= maxM }.sortedBy { it.posM }
            val faixa = when {
                km > 0 -> "nos próximos ${formatDistance(km * 1000)} da rota"
                fromM > 0 -> "daqui até o destino"
                else -> "no caminho inteiro"
            }
            Http.report("jarvis-radares", "rota ${formatDistance(route.distanceM.toDouble())}, achou ${ahead.size} radares $faixa")
            return if (ahead.isEmpty()) {
                "Nenhum radar cadastrado $faixa. Se você conhece algum, quando passar por ele diga \"Jarvis, marca um radar aqui\"."
            } else {
                "${ahead.size} radar(es) $faixa: " + ahead.take(max).joinToString("; ") {
                    "a ${formatDistance(it.posM - fromM)}" + if (it.limitKmh > 0) ", limite ${it.limitKmh}" else ""
                } + "."
            }
        }
        return withContext(Dispatchers.Main) {
            val me = myLocation ?: return@withContext "Estou sem GPS agora."
            val raio = (if (km > 0) km else 5.0) * 1000
            val near = radarStore.all
                .map { it to it.point.distanceTo(me) }
                .filter { it.second <= raio }
                .sortedBy { it.second }
            val faixa = "num raio de ${formatDistance(raio)} (sem rota traçada, então não sei quais estão no seu caminho)"
            if (near.isEmpty()) "Nenhum radar $faixa."
            else "${near.size} radar(es) $faixa. Os mais perto: " + near.take(4).joinToString("; ") { (r, d) ->
                "a ${formatDistance(d)}" + if (r.limitKmh > 0) ", limite ${r.limitKmh}" else ""
            } + "."
        }
    }

    /** Ponto da rota a `m` metros do início. */
    private fun pointAt(r: RouteResult, m: Double): GeoPoint {
        val i = r.cumDist.indexOfFirst { it >= m }.let { if (it < 0) r.points.size - 1 else it }
        return r.points[i.coerceIn(0, r.points.size - 1)]
    }

    private suspend fun jarvisFuelPlan(): String {
        data class Snap(val r: RouteResult?, val from: Double, val remM: Double, val remS: Int, val fuel: Int?, val tank: Int, val elapsedS: Long)
        val snap = withContext(Dispatchers.Main) {
            val r = currentRoute ?: navigator?.route
            val st = navState
            Snap(
                r,
                if (navigating && st != null) st.alongM else 0.0,
                if (navigating && st != null) st.remainingM else (r?.distanceM?.toDouble() ?: 0.0),
                if (navigating && st != null) st.remainingS else (r?.timeS ?: 0),
                fuelLeftKm, bike?.fullRangeKm ?: tankKm, if (navigating) tripElapsedS else 0L,
            )
        }
        val sb = StringBuilder()
        val remKm = snap.remM / 1000
        if (snap.r == null) sb.append("Sem rota traçada. ")
        else sb.append("Faltam ${remKm.toInt()} km, cerca de ${formatDuration(snap.remS)}. ")
        if (snap.fuel == null) {
            sb.append("A autonomia do tanque não está configurada (Ajustes, Autonomia do tanque), então não sei quanto combustível resta. ")
        } else {
            sb.append("Autonomia estimada: ${snap.fuel} km (tanque cheio faz ${snap.tank} km). ")
            val margin = 25 // km de reserva que um piloto prudente mantém
            if (snap.r != null && snap.fuel - margin < remKm) {
                val stopKm = (snap.fuel - margin).coerceAtLeast(5)
                val atM = snap.from + stopKm * 1000.0
                sb.append("Precisa abastecer no caminho: o ideal é por volta de $stopKm km daqui, antes de entrar na reserva. ")
                // postos NO CAMINHO, antes do ponto limite (ninguém quer voltar ou desviar muito)
                val postos = runCatching { RouteSearch.alongRoute(snap.r, snap.from, "posto de gasolina") }
                    .getOrDefault(emptyList())
                    .filter { it.alongM <= atM + 3000 }
                    .sortedByDescending { it.alongM }
                    .take(3)
                if (postos.isNotEmpty()) {
                    sb.append("Postos no caminho antes desse ponto: " + postos.joinToString("; ") {
                        "${it.place.name} a ${formatDistance(it.alongM - snap.from)} daqui" +
                            if (it.offM > 150) " (sai ${formatDistance(it.offM)} da rota)" else ""
                    } + ". ")
                } else sb.append("Não achei posto cadastrado no caminho antes desse ponto; abasteça no primeiro que aparecer. ")
            } else if (snap.r != null) {
                sb.append("Dá para chegar sem abastecer, sobrando uns ${(snap.fuel - remKm).toInt()} km. ")
            }
        }
        // descanso: a cada ~2 h de moto
        val totalS = snap.elapsedS + snap.remS
        if (totalS > 2 * 3600) {
            val nextRestS = (2 * 3600 - snap.elapsedS % (2 * 3600)).coerceAtLeast(0)
            sb.append("Viagem longa: recomendo parar uns 15 minutos a cada 2 horas; a próxima parada seria em uns ${formatDuration(nextRestS.toInt())}. ")
        }
        routeWeather?.rainText?.let { sb.append("Clima: $it. ") }
        routeWeather?.sunsetText?.let { sb.append("$it. ") }
        return sb.toString()
    }

    private suspend fun jarvisMarkRadar(a: JSONObject): String = withContext(Dispatchers.Main) {
        val me = myLocation ?: return@withContext "Estou sem GPS agora, não consigo marcar."
        val lim = a.optInt("limite_kmh", 0).coerceIn(0, 150)
        val added = withContext(Dispatchers.IO) { radarStore.addUser(me, lim) }
        if (!added) return@withContext "Já tenho um radar marcado bem aqui."
        radarsVersion++
        // vai para a central: os amigos passam a ser avisados desse radar também
        viewModelScope.launch { runCatching { intercom.reportRadar(me.lat, me.lon, lim) } }
        currentRoute?.let { if (navigating) refreshAlertsAsync(it) }
        "Radar marcado aqui" + (if (lim > 0) ", limite $lim" else "") + ". Vou avisar sempre que passar por ele."
    }

    /** Tudo que o app sabe da viagem agora; vai junto de cada pergunta, então o Jarvis não gasta uma consulta para isso. */
    private fun tripPanel(): String {
        val sb = StringBuilder()
        sb.append("Velocidade atual: $speedKmh km/h. ")
        currentLimit?.let { sb.append("Limite da via: $it km/h. ") }
        val st = navState
        if (navigating && st != null) {
            val eta = LocalTime.now().plusSeconds(st.remainingS.toLong())
            sb.append(
                "Indo para ${destination?.name ?: "o destino"}. Faltam ${formatDistance(st.remainingM)}, " +
                    "cerca de ${formatDuration(st.remainingS)}, chegada por volta de ${eta.hour}:${String.format(Locale.US, "%02d", eta.minute)}. ",
            )
            st.nextHint?.let { sb.append("Próxima manobra: ${Instructions.text(it)} em ${formatDistance(st.distToHintM)}. ") }
            val next = alongAlerts.filter { it.posM > st.alongM }.sortedBy { it.posM }.take(3)
            if (next.isNotEmpty()) {
                sb.append("Próximos alertas: " + next.joinToString("; ") { "${it.title} a ${formatDistance(it.posM - st.alongM)}" } + ". ")
            }
            if (stops.isNotEmpty()) sb.append("Paradas que faltam: ${stops.joinToString(", ") { it.name }}. ")
        } else if (destination != null) {
            val r = currentRoute
            if (r != null) sb.append("Rota planejada para ${destination?.name}: ${formatDistance(r.distanceM.toDouble())}, ${formatDuration(r.timeS)}, ainda não iniciada. ")
            else sb.append("Destino ${destination?.name} escolhido, rota ainda sendo calculada. ")
        } else {
            sb.append("Nenhuma rota ativa. ")
        }
        val r = currentRoute
        val transito = if (r == null) emptyList() else Traffic.describe(r, if (navigating) st?.alongM ?: 0.0 else 0.0, liveIncidents)
        if (transito.isNotEmpty()) sb.append("Trânsito na rota: ${transito.take(4).joinToString("; ")}. ")
        else trafficStatus?.let { sb.append("Trânsito: $it. ") }
        // sempre no painel: quando dependia de ele consultar, o Jarvis chegou a inventar que o caminho era tranquilo
        val grid = RiskMap.grid
        val risky = currentRoute ?: navigator?.route
        if (grid != null && risky != null && knownRisksOn) {
            val names = grid.entries(risky, if (navigating) navState?.alongM ?: 0.0 else 0.0).map { it.second.name }
            sb.append(if (names.isEmpty()) "Assalto na rota à frente: nenhuma área de risco muito alto no mapa (só RJ, SP, MG e PR). "
                else "Assalto na rota à frente: risco MUITO ALTO em ${names.take(5).joinToString(", ")}. ")
        }
        routeWeather?.rainText?.let { sb.append("Clima: $it. ") }
        routeWeather?.sunsetText?.let { sb.append("$it. ") }
        fuelLeftKm?.let { sb.append("Autonomia estimada do tanque: $it km. ") }
        if (gpsLost) sb.append("Sinal de GPS fraco agora. ")
        return sb.toString()
    }

    /** Consulta na hora, com trânsito lento também: na rota à frente ou, sem rota, em volta do piloto. */
    private suspend fun jarvisTraffic(): String {
        if (!Traffic.enabled) return "O trânsito ao vivo não está configurado."
        return try {
            val route = routeNow()
            val here = withContext(Dispatchers.Main) { myLocation }
            if (route != null) {
                val l = Traffic.describe(route.first, route.second, Traffic.along(route.first, slow = true))
                if (l.isEmpty()) "Nada parado nem lento na rota à frente." else "Na rota: " + l.take(5).joinToString("; ") + "."
            } else if (here != null) {
                val l = Traffic.around(here)
                if (l.isEmpty()) "Nada parado num raio de 8 km."
                else "Em volta (sem rota, não sei o que está no caminho): " +
                    l.take(4).joinToString("; ") { "${it.title.lowercase()} a ${formatDistance(it.point.distanceTo(here))}${it.detail}" } + "."
            } else "Estou sem GPS agora."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Não consegui consultar o trânsito agora (${shortReason(e)})."
        }
    }

    private suspend fun jarvisRisk(name: String): String {
        val g = RiskMap.grid ?: return "O mapa de risco não carregou."
        fun say(c: com.motorota.data.CityRisk) = "${c.name} (${c.uf}): risco ${c.levelText}, ${c.robberies} roubos em 12 meses" +
            (c.vehicles?.let { ", $it de veículo" } ?: "") + (if (c.estimated) " (estimativa pela região)" else "")
        if (name.isNotBlank()) return g.find(name)?.let {
                // "Vitória" acha União da Vitória: quem ouve precisa saber que não é o nome exato
                (if (RiskGrid.norm(it.name) == RiskGrid.norm(name)) "" else "Não tenho \"$name\" com esse nome exato; a mais parecida é ") + say(it) + "."
            }
            ?: "Não tenho $name. Por enquanto o mapa cobre Rio de Janeiro, São Paulo, Minas e Paraná."
        val route = routeNow()
        val here = withContext(Dispatchers.Main) { myLocation }
        val sb = StringBuilder()
        here?.let { g.city(it)?.let { c -> sb.append("Aqui: ${say(c)}; neste ponto o risco é ${com.motorota.data.CityRisk.LEVELS[g.level(here)]}. ") } }
        route?.let { (r, from) ->
            val ahead = g.entries(r, from)
            sb.append(if (ahead.isEmpty()) "No caminho à frente não há área de risco muito alto." else
                "À frente, risco muito alto em: " + ahead.joinToString("; ") { it.second.name + if (it.first - from < 400) ", já aqui" else ", a ${formatDistance(it.first - from)}" } + ".")
        }
        return sb.toString().ifBlank { "Estou sem GPS ou fora da área mapeada (Rio, São Paulo, Minas e Paraná)." }
    }

    private suspend fun jarvisSearch(q: String): String {
        if (q.isBlank()) return "Faltou dizer o que procurar."
        val here = withContext(Dispatchers.Main) { myLocation }
        val found = placeFinder.googlePlaces(q, here).ifEmpty { Geocoder.search(q, here).take(5) }
        if (found.isEmpty()) return "Não encontrei nada para \"$q\"."
        return found.joinToString("; ") { "${it.name} (${it.detail})" }
    }

    private suspend fun jarvisWhereAmI(): String {
        val here = withContext(Dispatchers.Main) { myLocation } ?: return "Estou sem GPS agora."
        return Geocoder.reverse(here) ?: "Não consegui descobrir o nome do lugar (sem internet?)."
    }

    companion object {
        private const val LocationManagerProviderGps = "gps"
    }
}
