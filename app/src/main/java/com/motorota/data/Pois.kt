package com.motorota.data

import com.motorota.routing.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.floor

/**
 * Estabelecimentos do mapa (postos, restaurantes, farmácias, mercados, hotéis, hospitais) vindos da
 * TomTom, que é atualizada com frequência. Os do mapa aberto ficam escondidos porque muitos são antigos.
 * Guarda o que já buscou por 12 horas para gastar pouco do limite grátis (2.500 por dia).
 */
object Pois {
    data class Poi(val name: String, val kind: Kind, val point: GeoPoint)

    /** icon = desenho de 24x24 que vai dentro do marcador; na ordem de importância para o piloto */
    enum class Kind(val label: String, val color: String, val icon: String) {
        POSTO(
            "Posto", "#E07B00",
            "M19.77,7.23l0.01,-0.01 -3.72,-3.72L15,4.56l2.11,2.11c-0.94,0.36 -1.61,1.26 -1.61,2.33 0,1.38 1.12,2.5 2.5,2.5 0.36,0 0.69,-0.08 1,-0.21v7.21c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V14c0,-1.1 -0.9,-2 -2,-2h-1V5c0,-1.1 -0.9,-2 -2,-2H6c-1.1,0 -2,0.9 -2,2v16h10v-7.5h1.5v5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V9c0,-0.69 -0.28,-1.32 -0.73,-1.77zM12,10H6V5h6v5zM18,10c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1z",
        ),
        HOSPITAL(
            "Hospital", "#D1267A",
            "M5,3h4v7h6V3h4v18h-4v-7H9v7H5z",
        ),
        FARMACIA(
            "Farmácia", "#0E9F6E",
            "M9,3h6v6h6v6h-6v6H9v-6H3V9h6z",
        ),
        RESTAURANTE(
            "Restaurante", "#D9483B",
            "M11,9H9V2H7v7H5V2H3v7c0,2.12 1.66,3.84 3.75,3.97V22h2.5v-9.03C11.34,12.84 13,11.12 13,9V2h-2v7zM16,6v8h2.5v8H21V2c-2.76,0 -5,2.24 -5,4z",
        ),
        MERCADO(
            "Mercado", "#7C3AED",
            "M7,18c-1.1,0 -1.99,0.9 -1.99,2S5.9,22 7,22s2,-0.9 2,-2 -0.9,-2 -2,-2zM1,2v2h2l3.6,7.59 -1.35,2.45c-0.16,0.28 -0.25,0.61 -0.25,0.96 0,1.1 0.9,2 2,2h12v-2H7.42c-0.14,0 -0.25,-0.11 -0.25,-0.25l0.03,-0.12L8.1,13h7.45c0.75,0 1.41,-0.41 1.75,-1.03L20.88,5.48c0.08,-0.14 0.12,-0.31 0.12,-0.48 0,-0.55 -0.45,-1 -1,-1H5.21l-0.94,-2H1zM17,18c-1.1,0 -1.99,0.9 -1.99,2s0.89,2 1.99,2 2,-0.9 2,-2 -0.9,-2 -2,-2z",
        ),
        HOTEL(
            "Hotel", "#2F6FDE",
            "M7,13c1.66,0 3,-1.34 3,-3S8.66,7 7,7s-3,1.34 -3,3 1.34,3 3,3zM19,7h-8v7H3V5H1v15h2v-3h18v3h2v-9c0,-2.21 -1.79,-4 -4,-4z",
        ),
    }

    // códigos de categoria da TomTom
    private val CATS = mapOf(
        7311 to Kind.POSTO, 7315 to Kind.RESTAURANTE, 7326 to Kind.FARMACIA,
        7332 to Kind.MERCADO, 7314 to Kind.HOTEL, 7321 to Kind.HOSPITAL,
    )

    private val cache = HashMap<String, Pair<Long, List<Poi>>>()

    /** Estabelecimentos num raio (até 3 km) em volta do ponto. Lista vazia sem chave da TomTom. */
    suspend fun around(center: GeoPoint, radiusM: Int): List<Poi> = withContext(Dispatchers.IO) {
        if (Keys.tomtom.isBlank()) return@withContext emptyList()
        val r = radiusM.coerceIn(500, 3000)
        // grade de ~1 km: andar um pouco no mapa reaproveita a busca anterior
        val key = "${floor(center.lat * 100)}:${floor(center.lon * 100)}:${r / 1000}"
        val now = System.currentTimeMillis()
        synchronized(cache) { cache[key] }?.let { (t, list) -> if (now - t < 12 * 3_600_000L) return@withContext list }
        val url = "https://api.tomtom.com/search/2/nearbySearch/.json?key=${Keys.tomtom}" +
            "&lat=${center.lat}&lon=${center.lon}&radius=$r&limit=100&language=pt-BR" +
            "&categorySet=" + CATS.keys.joinToString(",")
        val res = Http.request(url, readTimeoutMs = 10_000)
        if (!res.ok) {
            Http.report("pois", "${res.code} ${res.reason()}")
            return@withContext emptyList()
        }
        val arr = JSONObject(res.text).optJSONArray("results") ?: return@withContext emptyList()
        val out = ArrayList<Poi>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val pos = o.optJSONObject("position") ?: continue
            val poi = o.optJSONObject("poi") ?: continue
            val catIds = poi.optJSONArray("categorySet")
            var kind: Kind? = null
            if (catIds != null) for (j in 0 until catIds.length()) {
                val id = catIds.optJSONObject(j)?.optInt("id") ?: continue
                kind = CATS[id] ?: CATS[id / 1000] ?: CATS.entries.firstOrNull { id.toString().startsWith(it.key.toString()) }?.value
                if (kind != null) break
            }
            val name = shortName(poi.optString("name").ifBlank { kind?.label ?: "Local" })
            // a TomTom põe clínica de olhos, dentista e laboratório como "hospital": numa emergência isso engana
            if (kind == Kind.HOSPITAL && !EMERGENCY.containsMatchIn(name)) continue
            out.add(Poi(name, kind ?: Kind.MERCADO, GeoPoint(pos.getDouble("lat"), pos.getDouble("lon"))))
        }
        synchronized(cache) {
            cache[key] = now to out
            if (cache.size > 60) cache.remove(cache.keys.first())
        }
        out
    }

    private val EMERGENCY = Regex("hospital|upa|pronto|emerg|santa casa|maternidade|24 ?h", RegexOption.IGNORE_CASE)

    /** "Drogaria Real de Caxias Limitada" -> "Drogaria Real de Caxias" */
    private fun shortName(s: String) = s.replace(Regex("\\s+(limitada|ltda|eireli|epp|me|s[./]?a)\\.?$", RegexOption.IGNORE_CASE), "").trim()
}
