package com.motorota.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class StreetFitTest {
    private fun m(x: Double, y: Double) = GeoPoint(-22.5 + y / 110_540.0, -43.2 + x / (111_320.0 * cos(Math.toRadians(-22.5))))
    private fun x(p: GeoPoint) = (p.lon + 43.2) * 111_320.0 * cos(Math.toRadians(-22.5))
    private fun y(p: GeoPoint) = (p.lat + 22.5) * 110_540.0

    private fun route(vararg pts: GeoPoint, hints: List<RouteHint> = emptyList(), limits: List<SpeedSegment> = emptyList()): RouteResult {
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        return RouteResult(Mode.SEGURA, points = pts.toList(), cumDist = cum, cumTime = FloatArray(pts.size) { (cum[it] / 10).toFloat() },
            distanceM = cum.last().toInt(), timeS = 0, highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = hints, speedLimits = limits)
    }

    /** Rua em L no mapa da tela; a linha da TomTom corre 6 m ao lado e tem menos pontos. */
    @Test fun linhaVaiParaCimaDaRua_eAManobraContinuaNaEsquina() {
        val rua = route(m(0.0, 0.0), m(0.0, 250.0), m(0.0, 500.0), m(300.0, 500.0), m(600.0, 500.0))
        val tt = route(m(6.0, 0.0), m(6.0, 494.0), m(600.0, 494.0), hints = listOf(RouteHint(1, 5, 0)), limits = listOf(SpeedSegment(0.0, 494.0, 60)))
        val r = StreetFit.onStreets(tt, rua)
        for (p in r.points) assertTrue("$p fora da rua", minOf(maxOf(kotlin.math.abs(x(p)), y(p) - 500), kotlin.math.abs(y(p) - 500)) < 0.5)
        assertTrue("passa pela esquina", r.points.any { it.distanceTo(m(0.0, 500.0)) < 0.5 })
        assertEquals(0.0, r.points[r.hints.single().index].distanceTo(m(0.0, 500.0)), 10.0)
        assertEquals(494.0, r.speedLimits.single().endM, 10.0)
        assertEquals(tt.cumTime.last(), r.cumTime.last(), 0.01f)
        assertEquals(r.points.size, r.cumDist.size)
        assertTrue((1 until r.points.size).all { r.cumDist[it] >= r.cumDist[it - 1] && r.cumTime[it] >= r.cumTime[it - 1] })
    }

    /** Pista nova que o mapa da tela não tem: fica a linha da TomTom, sem puxar para a rua antiga. */
    @Test fun pistaNova_continuaComALinhaDaTomTom() {
        val rua = route(m(0.0, 0.0), m(0.0, 1000.0), m(400.0, 1000.0), m(400.0, 2000.0), m(0.0, 2000.0), m(0.0, 3000.0))
        val tt = route(m(3.0, 0.0), m(3.0, 950.0), m(3.0, 1500.0), m(3.0, 2050.0), m(3.0, 3000.0))
        val r = StreetFit.onStreets(tt, rua)
        assertTrue("não pega a volta antiga", r.points.none { x(it) > 10 })
        assertEquals(3000.0, r.cumDist.last(), 20.0)
        assertEquals(0.0, x(r.points.last()), 0.5)
    }

    /** Ida e volta pela mesma rua: a volta não pode grudar na ida. */
    @Test fun idaEVolta_mantemAOrdem() {
        val rua = route(m(0.0, 0.0), m(0.0, 500.0), m(0.0, 1000.0), m(0.0, 500.0), m(0.0, 0.0))
        val tt = route(m(4.0, 0.0), m(4.0, 1000.0), m(-4.0, 1000.0), m(-4.0, 0.0))
        val r = StreetFit.onStreets(tt, rua)
        assertEquals(2000.0, r.cumDist.last(), 20.0)
        assertTrue(r.points.all { kotlin.math.abs(x(it)) < 0.5 })
    }

    /** Faixas, cruzamentos e tipo de via andam junto com a linha (são o que o painel de bifurcação usa). */
    @Test fun faixasCruzamentosETipoDeRua_acompanhamALinha() {
        val rua = route(m(0.0, 0.0), m(0.0, 250.0), m(0.0, 500.0), m(300.0, 500.0), m(600.0, 500.0))
        val linha = route(m(6.0, 0.0), m(6.0, 494.0), m(600.0, 494.0))
        val tt = linha.copy(
            street = booleanArrayOf(false, false, true),
            junctions = listOf(Junction(1, 90, 28, emptyList())),
            lanes = listOf(LaneSection(linha.cumDist[1], listOf(Lane(5, true)))),
        )
        val r = StreetFit.onStreets(tt, rua)
        assertEquals(r.points.size, r.street.size)
        val corner = r.junctions.single().index
        assertEquals(0.0, r.points[corner].distanceTo(m(0.0, 500.0)), 10.0)
        assertEquals(r.cumDist[corner], r.lanes.single().atM, 1.0)
        for (i in 1 until r.points.size) assertEquals("trecho $i", i > corner, r.street[i])
    }
}
