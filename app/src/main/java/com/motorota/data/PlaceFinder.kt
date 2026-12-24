package com.motorota.data

import android.content.Context
import com.motorota.routing.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Acha o lugar que o piloto pediu (cidade, rua, loja antiga, concessionária, empresa do bairro):
 *
 * 1. Lugares já achados antes ficam guardados no celular: funcionam SEM internet e na hora.
 * 2. Rua, bairro e cidade: busca do mapa (TomTom + OpenStreetMap).
 * 3. Comércio e empresa: Google Places (a base do Google Maps, sempre atual) antes do mapa.
 * Só vai direto se o NOME bater (PlaceMatch); na dúvida devolve as opções para perguntar.
 */
class PlaceFinder(ctx: Context) {
    private val file = File(ctx.filesDir, "lugares_salvos.json")
    private val prefs = ctx.getSharedPreferences("busca_google", Context.MODE_PRIVATE)

    data class Saved(val name: String, val detail: String, val point: GeoPoint, val aliases: List<String>, val used: Long)

    private var saved: MutableList<Saved> = load()

    private fun norm(s: String) = PlaceMatch.norm(s)

    /** certo = pode ir; senão, options = os parecidos, para perguntar ao piloto */
    /** others = lugares de mesmo nome em outro canto ("Gramado" de SP): o Jarvis cita ao confirmar */
    class Found(val sure: Place?, val options: List<Place> = emptyList(), val others: List<Place> = emptyList())

    suspend fun find(query: String, near: GeoPoint?): Found {
        val city = Cities.find(query, near)
        fun ofCity(l: List<Cities.City>, extra: List<Place> = emptyList()) =
            Found(Geocoder.withDistance(l.first().place(), near), others = (l.drop(1).map { Geocoder.withDistance(it.place(), near) } + extra).take(2))
        // disse a cidade e o estado: vale mais que um lugar guardado com esse apelido ("Gramado, RS" já foi parar no Rincão do Gramado)
        if (city.sure) return ofCity(city.cities)
        findSaved(query)?.let { return Found(Place(it.name, it.detail, it.point)) }
        // cidade da região com esse nome exato: nem precisa de internet
        if (city.cities.isNotEmpty() && (near == null || near.distanceTo(city.cities[0].point) < NEARBY_M)) return ofCity(city.cities.take(1))
        val map = try { Geocoder.search(query, near) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
        fun full(p: Place) = PlaceMatch.score(query, p.name, p.detail, p.area) == 1.0
        val onMap = map.filter { full(it) }
        // mesma cidade com vários homônimos longe ("Gramado"): o Google sabe qual é a conhecida
        val first = onMap.firstOrNull { !it.business }
        // nada com esse nome por perto (bairro "Penha", "Campo Grande"): é a cidade que está longe
        if (city.cities.isNotEmpty() && (first == null || near != null && near.distanceTo(first.point) > NEARBY_M)) return ofCity(city.cities)
        val namesakes = first != null && near != null && near.distanceTo(first.point) > NEARBY_M &&
            onMap.count { !it.business && norm(it.name) == norm(first.name) } > 1
        fun twins(p: Place) = onMap.filter { norm(it.name) == norm(p.name) && it.point.distanceTo(p.point) > 5_000 }.take(2)
        if (first != null && !namesakes) return Found(first, others = twins(first))
        val google = googlePlaces(query, near)
        google.firstOrNull { PlaceMatch.score(query, it.name, it.detail, it.area) > 0.5 }?.let { return Found(it, others = twins(it)) }
        onMap.firstOrNull()?.let { return Found(it, others = twins(it)) }
        return Found(null, (google + map.filter { !it.area }).take(4))
    }

    /** Procura nos lugares guardados: o jeito exato que ele já pediu ou o nome completo. */
    fun findSaved(query: String): Saved? {
        val q = norm(query)
        return saved.firstOrNull { s -> s.aliases.any { norm(it) == q } }
            ?: saved.firstOrNull { PlaceMatch.score(query, it.name, it.detail) == 1.0 }
    }

    /** Guarda o lugar (e como o piloto falou) para achar de novo, mesmo offline. */
    fun remember(p: Place, spoken: String) {
        val key = norm(p.name)
        val old = saved.firstOrNull { norm(it.name) == key && it.point.distanceTo(p.point) < 300 }
        val aliases = ((old?.aliases ?: emptyList()) + spoken).map { it.trim() }.filter { it.isNotBlank() }.distinct().takeLast(8)
        saved.remove(old)
        val detail = p.detail.replace(Regex("^[\\d.,]+ k?m( · |$)"), "") // a distância era de quando ele pediu
        saved.add(0, Saved(p.name, detail, p.point, aliases, System.currentTimeMillis()))
        if (saved.size > 500) saved = saved.sortedByDescending { it.used }.take(500).toMutableList()
        save()
    }

    fun all(): List<Saved> = saved

    fun forget(name: String): Boolean {
        val s = findSaved(name) ?: return false
        saved.remove(s); save(); return true
    }

    /**
     * Google Places (a mesma base do Google Maps): acha comércio, concessionária, empresa antiga,
     * e entende nome com erro de voz. Só é chamado quando o mapa não acha; o resultado fica guardado.
     */
    suspend fun googlePlaces(query: String, near: GeoPoint?): List<Place> = withContext(Dispatchers.IO) {
        val key = Keys.google
        if (key.isBlank()) return@withContext emptyList()
        if (!allowGoogle()) return@withContext emptyList()
        val body = JSONObject().put("textQuery", query).put("languageCode", "pt-BR").put("regionCode", "BR").put("pageSize", 5)
        if (near != null) body.put(
            "locationBias",
            JSONObject().put(
                "circle",
                JSONObject().put("center", JSONObject().put("latitude", near.lat).put("longitude", near.lon)).put("radius", 50_000.0),
            ),
        )
        val r = Http.request(
            "https://places.googleapis.com/v1/places:searchText", "POST",
            mapOf(
                "X-Goog-Api-Key" to key,
                "X-Goog-FieldMask" to "places.displayName,places.formattedAddress,places.location,places.businessStatus,places.types",
            ),
            body.toString(), connectTimeoutMs = 4_000, readTimeoutMs = 6_000,
        )
        if (!r.ok) {
            Http.report("busca-google", "\"$query\" -> HTTP ${r.code} ${r.reason()} ${r.text.take(250)}")
            return@withContext emptyList()
        }
        val arr = runCatching { JSONObject(r.text).optJSONArray("places") }.getOrNull()
        if (arr == null || arr.length() == 0) {
            Http.report("busca-google", "\"$query\" -> nada")
            return@withContext emptyList()
        }
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("businessStatus") != "CLOSED_PERMANENTLY" }
            .mapNotNull { o ->
                val loc = o.optJSONObject("location") ?: return@mapNotNull null
                val area = o.optJSONArray("types")?.toString()?.contains("\"political\"") == true
                Geocoder.withDistance(
                    Place(
                        o.optJSONObject("displayName")?.optString("text").orEmpty().ifBlank { query },
                        o.optString("formattedAddress").removeSuffix(", Brasil"),
                        GeoPoint(loc.getDouble("latitude"), loc.getDouble("longitude")), area, business = !area,
                    ),
                    near,
                )
            }
        Http.report("busca-google", "\"$query\" -> " + list.take(3).joinToString(" | ") { "${it.name} (${it.detail})" })
        list
    }

    /**
     * Segunda trava contra cobrança (a primeira é a cota diária no Google Cloud):
     * - a central conta as buscas de TODOS os celulares no mês e para em 4.500 (a faixa grátis é maior);
     * - cada celular faz no máximo 60 por dia.
     * Se não der para confirmar com a central, NÃO pesquisa (melhor ficar sem do que pagar).
     */
    private fun allowGoogle(): Boolean {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
        val day = prefs.getString("google_dia", "")
        val n = if (day == today) prefs.getInt("google_n", 0) else 0
        if (n >= 60) {
            Http.report("busca-google", "limite do dia neste celular (60) atingido")
            return false
        }
        val r = Http.request(
            "${com.motorota.intercom.Intercom.SUPABASE_URL}/rest/v1/rpc/usar_google", "POST",
            mapOf(
                "apikey" to com.motorota.intercom.Intercom.SUPABASE_KEY,
                "Authorization" to "Bearer ${com.motorota.intercom.Intercom.SUPABASE_KEY}",
            ),
            "{}", connectTimeoutMs = 4_000, readTimeoutMs = 4_000,
        )
        val ok = r.ok && r.text.trim() == "true"
        if (!ok) {
            Http.report("busca-google", if (r.ok) "limite do MÊS atingido: busca do Google parada até o mês que vem" else "não confirmou a cota (${r.code}): não pesquisou")
            return false
        }
        prefs.edit().putString("google_dia", today).putInt("google_n", n + 1).apply()
        return true
    }

    private fun load(): MutableList<Saved> = try {
        if (!file.exists()) mutableListOf() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val al = o.optJSONArray("apelidos") ?: JSONArray()
                Saved(
                    o.getString("nome"), o.optString("detalhe"), GeoPoint(o.getDouble("lat"), o.getDouble("lon")),
                    (0 until al.length()).map { al.getString(it) }, o.optLong("usado"),
                )
            }.map { s ->
                // versões antigas guardaram pedido no lugar errado ("Distribuidora Alta..." = centro de Caxias): esquece
                if (s.detail == BY_RIDER) s else s.copy(aliases = s.aliases.filter { PlaceMatch.score(it, s.name, s.detail) == 1.0 })
            }.toMutableList()
        }
    } catch (_: Exception) {
        mutableListOf()
    }

    private fun save() {
        val arr = JSONArray()
        saved.forEach { s ->
            arr.put(
                JSONObject().put("nome", s.name).put("detalhe", s.detail).put("lat", s.point.lat).put("lon", s.point.lon)
                    .put("apelidos", JSONArray(s.aliases)).put("usado", s.used),
            )
        }
        runCatching { file.writeText(arr.toString()) }
    }

    companion object {
        const val BY_RIDER = "salvo pelo piloto"
        const val NEARBY_M = 150_000.0
    }
}
