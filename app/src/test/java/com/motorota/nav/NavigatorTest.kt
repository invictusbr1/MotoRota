package com.motorota.nav

import com.motorota.routing.GeoPoint
import com.motorota.routing.Mode
import com.motorota.routing.RouteResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class NavigatorTest {
    private fun m(x: Double, y: Double) = GeoPoint(-22.5 + y / 110_540.0, -43.2 + x / (111_320.0 * cos(Math.toRadians(-22.5))))

    private fun route(pts: List<GeoPoint>): RouteResult {
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        return RouteResult(Mode.RAPIDA, points = pts, cumDist = cum, cumTime = FloatArray(pts.size),
            distanceM = cum.last().toInt(), timeS = 0, highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = emptyList())
    }

    @Test fun cotoveloDeSerra_naoPulaParaAPernaDeCima() {
        // sobe por x=0 até y=200, faz o cotovelo e desce por x=20
        val pts = (0..10).map { m(0.0, it * 20.0) } + (10 downTo 0).map { m(20.0, it * 20.0) }
        val nav = Navigator(route(pts))
        nav.update(m(0.0, 40.0))
        // GPS errou 12 m para o lado da perna de cima (que está a 8 m)
        val st = nav.update(m(12.0, 50.0))
        assertTrue("pulou para along=${st.alongM}", st.alongM < 100)
    }

    @Test fun rotaCurta_naoChegaVistaDeLonge() {
        val nav = Navigator(route(listOf(m(0.0, 0.0), m(0.0, 30.0))))
        assertFalse(nav.update(m(0.0, 2000.0)).arrived)
    }

    @Test fun rotaCurta_chegaQuandoEstaLa() {
        val nav = Navigator(route(listOf(m(0.0, 0.0), m(0.0, 30.0))))
        assertTrue(nav.update(m(0.0, 25.0)).arrived)
    }
}
