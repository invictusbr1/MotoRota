package com.motorota.data

import android.content.Context
import com.motorota.routing.GeoPoint

/** Todos os municípios do Brasil dentro do app: "Gramado, Rio Grande do Sul" sai na hora, sem internet e sem virar "Rincão do Gramado". */
object Cities {
    data class City(val name: String, val uf: String, val point: GeoPoint) {
        fun place() = Place(name, STATE_NAMES[uf] ?: uf, point, area = true)
    }

    private val STATE_NAMES = mapOf(
        "AC" to "Acre", "AL" to "Alagoas", "AP" to "Amapá", "AM" to "Amazonas", "BA" to "Bahia", "CE" to "Ceará", "DF" to "Distrito Federal",
        "ES" to "Espírito Santo", "GO" to "Goiás", "MA" to "Maranhão", "MT" to "Mato Grosso", "MS" to "Mato Grosso do Sul", "MG" to "Minas Gerais",
        "PA" to "Pará", "PB" to "Paraíba", "PR" to "Paraná", "PE" to "Pernambuco", "PI" to "Piauí", "RJ" to "Rio de Janeiro",
        "RN" to "Rio Grande do Norte", "RS" to "Rio Grande do Sul", "RO" to "Rondônia", "RR" to "Roraima", "SC" to "Santa Catarina",
        "SP" to "São Paulo", "SE" to "Sergipe", "TO" to "Tocantins",
    )
    /** nome falado -> sigla; os mais longos primeiro ("mato grosso do sul" antes de "mato grosso") */
    private val SPOKEN = STATE_NAMES.map { PlaceMatch.norm(it.value) to it.key }.sortedByDescending { it.first.length }

    @Volatile private var byName: Map<String, List<City>> = emptyMap()

    fun load(ctx: Context) { load(ctx.assets.open("municipios.csv").bufferedReader().useLines { it.toList() }) }

    internal fun load(lines: List<String>) {
        byName = lines.filter { !it.startsWith("#") }.map { it.split(";") }.filter { it.size == 4 }
            .map { City(it[0], it[1], GeoPoint(it[2].toDouble(), it[3].toDouble())) }.groupBy { PlaceMatch.norm(it.name) }
    }

    /** sure = ele disse o estado e a cidade existe lá: não há o que procurar */
    class Hit(val cities: List<City>, val sure: Boolean)

    /** Cidades com exatamente esse nome, a mais perto primeiro. */
    fun find(query: String, near: GeoPoint?): Hit {
        val q = PlaceMatch.norm(query).replace(Regex("^(cidade|municipio) (de |do |da )?"), "")
        fun order(l: List<City>) = if (near == null) l else l.sortedBy { it.point.distanceTo(near) }
        for ((state, uf) in SPOKEN) {
            val rest = when {
                q.endsWith(" $state") -> q.removeSuffix(" $state")
                q.startsWith("$state ") -> q.removePrefix("$state ")
                q.endsWith(" ${uf.lowercase()}") -> q.removeSuffix(" ${uf.lowercase()}")
                else -> continue
            }.replace(Regex("( (no|na|em|de|do|da|estado))+$"), "")
            byName[rest]?.filter { it.uf == uf }?.takeIf { it.isNotEmpty() }?.let { return Hit(order(it), true) }
        }
        return Hit(order(byName[q].orEmpty()), false)
    }

    /** Para quem está digitando sem internet. */
    fun startingWith(query: String, near: GeoPoint?): List<City> {
        val q = PlaceMatch.norm(query)
        if (q.length < 3) return emptyList()
        return byName.filterKeys { it.startsWith(q) }.values.flatten()
            .sortedWith(compareBy({ PlaceMatch.norm(it.name) != q }, { near?.distanceTo(it.point) ?: 0.0 })).take(8)
    }
}
