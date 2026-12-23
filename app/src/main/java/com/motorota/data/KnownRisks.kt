package com.motorota.data

import android.content.Context
import com.motorota.routing.GeoPoint

/**
 * Área de risco que já vem com o app (pesquisa em fontes públicas).
 * EVITAR = a rota desvia das ruas internas (as vias expressas da borda continuam liberadas).
 * ATENÇÃO = a rota não muda, só avisa (ex.: estradas campeãs de roubo de moto).
 */
data class KnownRisk(
    val avoid: Boolean,
    val point: GeoPoint,
    val radiusM: Int,
    val name: String,
    val city: String,
    val reason: String,
    /** contorno real (IBGE), um ou mais pedaços; vazio = só se sabe o centro e o raio */
    val shape: List<List<GeoPoint>> = emptyList(),
) {
    private val reach: Double by lazy { (shape.flatten().maxOfOrNull { it.distanceTo(point) } ?: 0.0).coerceAtLeast(radiusM.toDouble()) / 110_000 }

    /** conta barata antes do contorno: está pelo menos na vizinhança? */
    fun near(p: GeoPoint) = kotlin.math.abs(p.lat - point.lat) < reach && kotlin.math.abs(p.lon - point.lon) < reach * 1.25

    fun contains(p: GeoPoint): Boolean =
        if (shape.isEmpty()) p.distanceTo(point) <= radiusM else shape.any { inside(p, it) }

    companion object {
        fun inside(p: GeoPoint, ring: List<GeoPoint>): Boolean {
            var c = false; var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]; val b = ring[j]
                if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) c = !c
                j = i
            }
            return c
        }
    }
}

/** Favela dentro de área com índice de violência no nível mais alto: só desenha o contorno, sem aviso de voz. */
class RiskShape(val name: String, val rings: List<List<GeoPoint>>)

/** Pedaço do mapa roxo: nível 1 a 3, contorno de fora e buracos. */
private class RiskPatch(val level: Int, val rings: List<List<GeoPoint>>) {
    private val la0 = rings[0].minOf { it.lat }; private val la1 = rings[0].maxOf { it.lat }
    private val lo0 = rings[0].minOf { it.lon }; private val lo1 = rings[0].maxOf { it.lon }
    fun contains(p: GeoPoint) = p.lat in la0..la1 && p.lon in lo0..lo1 &&
        KnownRisk.inside(p, rings[0]) && rings.drop(1).none { KnownRisk.inside(p, it) }
}

object KnownRisks {
    @Volatile private var patches: List<RiskPatch> = emptyList()

    /** O ponto está no roxo mais forte do mapa (níveis 2 e 3), numa favela ou numa rodovia com muitos assaltos? */
    fun risky(p: GeoPoint): Boolean =
        patches.any { it.level >= 2 && it.contains(p) } || all.any { it.avoid && it.near(p) && it.contains(p) } ||
            Corridors.all.any { p.lat in it.minLat..it.maxLat && p.lon in it.minLon..it.maxLon && it.probe.weightAt(p.lat, p.lon) > 0 }


    @Volatile var all: List<KnownRisk> = emptyList(); private set
    @Volatile var shapes: List<RiskShape> = emptyList(); private set
    /** GeoJSON das áreas perigosas (3 níveis), pronto para o mapa */
    @Volatile var areasJson: String = ""; private set

    /** assets/areas_risco.csv: nivel;lat;lon;raio;nome;cidade;motivo (nivel E = evitar, A = atencao) */
    fun load(ctx: Context) {
        val out = ArrayList<KnownRisk>()
        // contornos gerados por scripts/risco/gerar.py; cada ponto é [lon, lat], como no GeoJSON
        val arr = org.json.JSONArray(ctx.assets.open("risco_contornos.json").bufferedReader().use { it.readText() })
        val listed = HashMap<String, List<List<GeoPoint>>>(); val extra = ArrayList<RiskShape>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i); val rs = o.getJSONArray("aneis")
            val rings = (0 until rs.length()).map { k ->
                val r = rs.getJSONArray(k); (0 until r.length()).map { GeoPoint(r.getJSONArray(it).getDouble(1), r.getJSONArray(it).getDouble(0)) }
            }
            if (o.getBoolean("lista")) listed[o.getString("nome")] = rings else extra.add(RiskShape(o.getString("nome"), rings))
        }
        shapes = extra
        areasJson = ctx.assets.open("risco_areas.json").bufferedReader().use { it.readText() }
        val feats = org.json.JSONObject(areasJson).getJSONArray("features")
        patches = (0 until feats.length()).map { i ->
            val f = feats.getJSONObject(i); val rs = f.getJSONObject("geometry").getJSONArray("coordinates")
            RiskPatch(f.getJSONObject("properties").getInt("n"), (0 until rs.length()).map { k ->
                val r = rs.getJSONArray(k); (0 until r.length()).map { GeoPoint(r.getJSONArray(it).getDouble(1), r.getJSONArray(it).getDouble(0)) }
            })
        }
        ctx.assets.open("areas_risco.csv").bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#") || line.startsWith("nivel")) continue
                val c = line.split(';')
                if (c.size < 7) continue
                val lat = c[1].trim().toDoubleOrNull() ?: continue
                val lon = c[2].trim().toDoubleOrNull() ?: continue
                val radius = c[3].trim().toIntOrNull() ?: continue
                out.add(
                    KnownRisk(
                        avoid = c[0].trim() == "E",
                        point = GeoPoint(lat, lon),
                        radiusM = radius,
                        name = c[4].trim(),
                        city = c[5].trim(),
                        reason = c[6].trim(),
                        shape = listed[c[4].trim()].orEmpty(),
                    )
                )
            }
        }
        all = out
    }
}
