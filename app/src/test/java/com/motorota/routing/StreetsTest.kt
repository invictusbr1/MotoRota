package com.motorota.routing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreetsTest {
    /** 5 km para o norte, na longitude dada; rua entre os pontos indicados (1 ponto a cada 100 m) */
    private fun route(lon: Double, streets: IntRange) = RouteResult(
        mode = Mode.SEGURA, points = List(51) { GeoPoint(-22.5 + it * 0.0009, lon) },
        cumDist = DoubleArray(51) { it * 100.0 }, cumTime = FloatArray(51), distanceM = 5000, timeS = 300,
        highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = emptyList(),
        street = BooleanArray(51) { it in streets },
    )
    private val rodovia = route(-43.20, IntRange.EMPTY)

    @Test fun trocaRodoviaPorRua_recusa() = assertTrue(TomTomRouter.moreStreets(rodovia, route(-43.21, 1..20)))
    @Test fun acessoCurto_aceita() = assertFalse(TomTomRouter.moreStreets(rodovia, route(-43.21, 1..4)))
    @Test fun mesmaVia_aceita() = assertFalse(TomTomRouter.moreStreets(rodovia, route(-43.20, 1..50)))
    @Test fun tiraDaRua_aceita() = assertFalse(TomTomRouter.moreStreets(route(-43.20, 1..50), route(-43.21, 1..20)))

    /** a TomTom desenha a mesma pista 10 m ao lado; o trecho lento tem de cair nos metros certos da rota */
    @Test fun trechoLentoCaiNoLugarCertoDaRota() {
        val tt = List(26) { GeoPoint(-22.5 + (it + 20) * 0.0009, -43.2001) } // começa no metro 2000
        val j = TomTomRouter.placeJams(rodovia, tt, listOf(Triple(5, 10, 2), Triple(10, 12, 2), Triple(15, 20, 3), Triple(1, 3, 0)), 2000.0)
        assertTrue("$j", j.size == 2 && j[0].level == 2 && j[1].level == 3)
        assertTrue("$j", kotlin.math.abs(j[0].fromM - 2500) < 30 && kotlin.math.abs(j[0].toM - 3200) < 30)
        // caminho da TomTom em outra pista (1 km ao lado): nada é pintado
        assertTrue(TomTomRouter.placeJams(rodovia, tt.map { GeoPoint(it.lat, -43.21) }, listOf(Triple(5, 10, 2)), 2000.0).isEmpty())
    }
}
