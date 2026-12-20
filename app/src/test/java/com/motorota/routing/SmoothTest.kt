package com.motorota.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class SmoothTest {
    private fun m(x: Double, y: Double) = GeoPoint(-22.5 + y / 110_540.0, -43.2 + x / (111_320.0 * cos(Math.toRadians(-22.5))))

    @Test fun cruzamento90graus_naoSaiDaRua() {
        val raw = listOf(m(0.0, -100.0), m(0.0, 0.0), m(100.0, 0.0))
        val s = smoothForDrawing(raw)
        assertTrue("virou arco", s.size > 3)
        assertEquals(raw.first(), s.first()); assertEquals(raw.last(), s.last())
        val dev = s.minOf { it.distanceTo(raw[1]) }
        assertTrue("arco a $dev m da quina", dev <= 1.6)
    }

    @Test fun retaFicaIgual() {
        val raw = listOf(m(0.0, 0.0), m(0.0, 50.0), m(0.0, 100.0))
        assertEquals(raw, smoothForDrawing(raw))
    }

    @Test fun curvaDeSerra_ficaSemQuinas() {
        // cordas de 30 m virando 12° cada, como o mapa entrega uma curva de serra
        val raw = ArrayList<GeoPoint>(); var x = 0.0; var y = 0.0; var a = 0.0
        repeat(10) { raw.add(m(x, y)); x += 30 * Math.sin(a); y += 30 * Math.cos(a); a += Math.toRadians(12.0) }
        fun maxTurn(p: List<GeoPoint>) = (1 until p.size - 1).maxOf { i ->
            val h1 = Math.atan2(p[i].lon - p[i - 1].lon, p[i].lat - p[i - 1].lat)
            val h2 = Math.atan2(p[i + 1].lon - p[i].lon, p[i + 1].lat - p[i].lat)
            Math.toDegrees(Math.abs(h2 - h1))
        }
        val s = smoothForDrawing(raw)
        assertTrue("quina de ${maxTurn(s)}°", maxTurn(s) < 5.0)
    }
}
