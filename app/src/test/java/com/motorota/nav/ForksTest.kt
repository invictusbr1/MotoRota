package com.motorota.nav

import com.motorota.routing.*
import org.junit.Assert.*
import org.junit.Test

class ForksTest {
    private fun route(hints: List<RouteHint>, junctions: List<Junction> = emptyList(), lanes: List<LaneSection> = emptyList(), n: Int = 400): RouteResult {
        val pts = (0..n).map { GeoPoint(-22.5 + it * 10 / 110_540.0, -43.2) } // um ponto a cada 10 m, para o norte
        val cum = DoubleArray(pts.size); for (i in 1 until pts.size) cum[i] = cum[i - 1] + pts[i - 1].distanceTo(pts[i])
        return RouteResult(Mode.RAPIDA, points = pts, cumDist = cum, cumTime = FloatArray(pts.size), distanceM = cum.last().toInt(), timeS = 0,
            highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = hints, junctions = junctions, lanes = lanes)
    }
    private val exit = RouteHint(60, 18, 0, "sentido Barra", 10, listOf(Branch(-2, 28)))
    private val before = listOf(
        Junction(10, 0, 28, listOf(Branch(20, 27))),  // longe demais (500 m antes)
        Junction(35, 0, 28, listOf(Branch(25, 27))),  // 1a entrada a direita
        Junction(45, 0, 28, listOf(Branch(-30, 27))), // a esquerda: nao conta
        Junction(60, 10, 27, listOf(Branch(-2, 28))), // a propria manobra
    )

    @Test fun contaSoAsEntradasDoMesmoLadoAntesDaCerta() {
        val r = route(listOf(exit), before)
        assertEquals(1, Forks.toPass(r, exit, 0.0))
        assertEquals("depois de passar por ela, a certa e a proxima", 0, Forks.toPass(r, exit, 360.0))
    }

    @Test fun vozContaEntradaEFaixaEConfirmaDepois() {
        val r = route(listOf(exit), before, listOf(LaneSection(600.0, listOf(Lane(1, false), Lane(6, true), Lane(6, true)))))
        val nav = Navigator(r)
        fun fala(i: Int, v: Float = 10f) = nav.speechFor(nav.update(r.points[i]), v)
        val perto = fala(33)!!
        assertTrue(perto, perto.contains("É a segunda à direita") && perto.contains("Use as duas faixas da direita") && perto.contains("sentido Barra"))
        assertEquals("Agora, pegue a saída à direita.", fala(54))
        assertNull(fala(70)) // 100 m depois: o GPS ainda nao separa as pistas
        assertTrue(fala(82)!!.startsWith("Isso mesmo"))
        assertNull(fala(85))
    }

    @Test fun naEstradaAvisaAntes() {
        val nav = Navigator(route(listOf(exit)))
        // a 108 km/h, 120 m sao 4 s: ja e hora
        assertTrue(nav.speechFor(nav.update(route(listOf(exit)).points[48]), 30f)!!.startsWith("Agora"))
    }

    @Test fun tresPistas_doMeio() {
        val h = RouteHint(5, 9, 0, angle = 3, others = listOf(Branch(-20, 28), Branch(25, 27)))
        assertEquals("siga pela pista do meio", Instructions.text(h))
        // rua pequena do lado nao transforma a avenida em "pista do meio"
        assertEquals("fique à direita na bifurcação", Instructions.text(h.copy(others = listOf(Branch(-20, 28), Branch(25, 6)))))
    }

    @Test fun ladoCertoSaiDasPistasENaoDaCurva() {
        fun cmd(c: Int, j: Junction) = Forks.resolve(RouteHint(0, c, 0, angle = j.angle), j).cmd
        // casos reais do motor: BR-040 subindo a serra (curva a direita, saida mais a direita ainda) = fique a esquerda
        assertEquals(8, cmd(6, Junction(0, 28, 30, listOf(Branch(65, 29)))))
        // alca saindo da rodovia = "pegue a saida", nao "fique na pista"
        assertEquals(18, cmd(6, Junction(0, 9, 27, listOf(Branch(0, 28)))))
        assertEquals(18, cmd(6, Junction(0, 7, 26, listOf(Branch(-1, 30)))))
        assertEquals(9, cmd(6, Junction(0, 12, 29, listOf(Branch(-10, 29)))))
        // cruzamento de outra manobra: nao mistura
        assertTrue(Forks.resolve(RouteHint(0, 6, 0, angle = 40), Junction(0, -33, 21, listOf(Branch(-23, 6)))).others.isEmpty())
    }

    @Test fun desenhoAbreAsPistasSemTrocarAOrdem() {
        val (good, others) = Forks.drawAngles(RouteHint(0, 18, 0, angle = 8, others = listOf(Branch(-2, 30), Branch(15, 27))))
        assertTrue(others[0] < good - 30 && good < others[1] - 30)
    }

    @Test fun saidaDaTomTomNaoPassaMuda() {
        assertEquals(18, TomTomRouter.cmdFor("TAKE_EXIT", 45))
        assertEquals(17, TomTomRouter.cmdFor("TAKE_EXIT", -45))
        assertNull(TomTomRouter.cmdFor("FOLLOW", 0))
    }

    @Test fun bifurcacaoQueOMotorCalou_entraComFaixa() {
        val base = route(emptyList(), listOf(Junction(100, -5, 28, listOf(Branch(12, 28)))))
        val tt = route(listOf(RouteHint(101, 8, 0, "sentido Centro", -45)), lanes = listOf(LaneSection(1000.0, listOf(Lane(3, true), Lane(1, false)))))
        val out = TomTomRouter.enrichHints(base, tt)
        assertEquals(1, out.hints.size)
        assertEquals(100, out.hints[0].index); assertEquals(12, out.hints[0].others[0].angle)
        assertEquals(1000.0, out.lanes[0].atM, 15.0)
        // rota da TomTom ganha as pistas de verdade do mapa offline
        val back = TomTomRouter.withJunctions(tt, base)
        assertEquals(12, back.hints[0].others[0].angle); assertEquals(1, back.junctions.size)
        // sem pista do outro lado no mapa offline, nao inventa bifurcacao
        assertTrue(TomTomRouter.enrichHints(route(emptyList()), tt).hints.isEmpty())
    }
}
