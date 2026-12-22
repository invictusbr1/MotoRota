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
}
