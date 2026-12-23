package com.motorota.data

import com.motorota.routing.GeoPoint
import com.motorota.routing.Mode
import com.motorota.routing.RouteResult
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Confere o mapa de risco que vai dentro do app, com lugares conhecidos. */
class RiskGridTest {
    private val dir = listOf("src/main/assets", "app/src/main/assets").map(::File).first { it.exists() }
    private val g = File(dir, "risco_cidades.csv").useLines { RiskGrid.parseCities(it) }.let { c -> File(dir, "risco_grade.bin").inputStream().use { RiskGrid(it, c) } }

    @Test fun todasAsCidadesDosQuatroEstados() {
        assertEquals(mapOf("RJ" to 92, "SP" to 645, "MG" to 853, "PR" to 399), g.cities.groupingBy { it.uf }.eachCount())
        assertTrue(g.cities.all { it.level in 1..5 })
        // a sede de cada cidade cai dentro dela mesma
        val fora = g.cities.filter { g.city(it.point) !== it }
        assertTrue("fora: ${fora.map { it.name }}", fora.size < 10)
    }

    @Test fun lugaresConhecidos() {
        fun cidade(la: Double, lo: Double) = g.city(GeoPoint(la, lo))?.name
        assertEquals("Duque de Caxias", cidade(-22.7858, -43.3117))
        assertEquals("São Paulo", cidade(-23.55, -46.634))
        assertEquals("Belo Horizonte", cidade(-19.92, -43.94))
        assertEquals("Curitiba", cidade(-25.43, -49.27))
        assertNull(cidade(-30.03, -51.22)) // Porto Alegre ainda nao esta no mapa
        assertEquals(0, g.level(GeoPoint(-23.5, -42.0))) // mar
        assertEquals("Duque de Caxias", g.find("Caxias")?.name)
        assertEquals("São João de Meriti", g.find("são joão de meriti")?.name)
    }

    @Test fun bairroPerigosoNaoPuneAEstradaRural() {
        assertEquals(5, g.level(GeoPoint(-22.7858, -43.3117)))          // centro de Caxias
        assertTrue(g.level(GeoPoint(-22.739, -45.59)) <= 2)             // Campos do Jordao
        assertTrue(g.hot.size in 500..12000)
    }

    @Test fun rotaContaACidadeMesmoComPontosLonge() {
        // reta com so 2 pontos (rodovia): as cidades do meio nao podem sumir
        val pts = listOf(GeoPoint(-22.7858, -43.3117), GeoPoint(-22.51, -43.18))
        val cum = doubleArrayOf(0.0, pts[0].distanceTo(pts[1]))
        val r = RouteResult(Mode.RAPIDA, points = pts, cumDist = cum, cumTime = FloatArray(2), distanceM = cum[1].toInt(), timeS = 0,
            highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = emptyList())
        val c = g.crossings(r)
        assertEquals(cum[1] / 1000, c.sumOf { it.km }, 1.5)
        assertTrue(c.map { it.city.name }.containsAll(listOf("Duque de Caxias", "Petrópolis")))
        assertEquals("Duque de Caxias", g.entries(r).first().second.name)
        assertTrue(g.exposure(r) > 1000)
    }

    private fun reta(vararg p: GeoPoint): RouteResult {
        val cum = DoubleArray(p.size); for (i in 1 until p.size) cum[i] = cum[i - 1] + p[i - 1].distanceTo(p[i])
        return RouteResult(Mode.RAPIDA, points = p.toList(), cumDist = cum, cumTime = FloatArray(p.size), distanceM = cum.last().toInt(), timeS = 0,
            highwayPct = 0, unpavedM = 0, badPavingM = 0, hints = emptyList())
    }

    @Test fun avisaCadaCidadeENaoEsqueceQuemJaEstaDentro() {
        val r = reta(GeoPoint(-22.875, -43.337), GeoPoint(-22.7858, -43.3117)) // Madureira -> centro de Caxias, tudo nivel 5
        assertTrue(g.entries(r).map { it.second.name }.containsAll(listOf("Rio de Janeiro", "Duque de Caxias")))
        val meio = g.entries(r, 3000.0).first()
        assertTrue("ja dentro da area: ${meio.first}", meio.first < 3400)
    }

    @Test fun rodoviaNaoContaComoRuaNaComparacao() {
        val r = reta(GeoPoint(-22.875, -43.337), GeoPoint(-22.7858, -43.3117))
        assertEquals(0.0, g.exposure(r.copy(street = BooleanArray(2))), 0.1)
    }

    @Test fun avisoFaladoPoeADistanciaAntes() {
        val nav = com.motorota.nav.Navigator(reta(GeoPoint(-22.875, -43.337), GeoPoint(-22.7858, -43.3117)))
        val a = com.motorota.nav.AlongAlert("rc-X", 500.0, "", "", "área com muitos assaltos em X. Evite parar.")
        assertEquals("Atenção, em 450 metros: área com muitos assaltos em X. Evite parar.", nav.alertSpeech(a, 460.0, 10f))
        assertNull("recalculou: nao repete", com.motorota.nav.Navigator(nav.route, nav).alertSpeech(a, 460.0, 10f))
    }

    /** O que aparece roxo no mapa: áreas do Rio e da Baixada que todo motociclista conhece. */
    @Test fun contornoMarcaOsLugaresPerigosos() {
        val area = Regex("\"n\":(\\d).*?\"coordinates\":\\[\\[(.*?)\\]\\]").findAll(File(dir, "risco_areas.json").readText()).map { m ->
            m.groupValues[1].toInt() to Regex("(-[0-9.]+),(-[0-9.]+)").findAll(m.groupValues[2].substringBefore("]],[[")).map { GeoPoint(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }.toList()
        }.toList()
        fun nivel(la: Double, lo: Double) = area.filter { KnownRisk.inside(GeoPoint(la, lo), it.second) }.maxOfOrNull { it.first } ?: 0
        assertEquals("Costa Barros", 3, nivel(-22.8218, -43.3703))
        assertEquals("Madureira", 3, nivel(-22.8737, -43.3380))
        assertTrue("Belford Roxo", nivel(-22.7640, -43.3990) >= 2)
        assertEquals("Teresópolis", 0, nivel(-22.412, -42.966))
        assertEquals("Icaraí", 0, nivel(-22.906, -43.105))
    }

    /** cada ponto do arquivo é [lon, lat] e o contorno fica perto do centro anotado em areas_risco.csv */
    @Test fun contornosBatemComAsAreasConhecidas() {
        val txt = File(dir, "risco_contornos.json").readText()
        val linhas = File(dir, "areas_risco.csv").readLines().filter { it.startsWith("E;") || it.startsWith("A;") }.map { it.split(";") }
        for (c in linhas) {
            val ini = txt.indexOf("\"nome\":\"${c[4]}\""); assertTrue("sem contorno: ${c[4]}", ini >= 0)
            val p = Regex("\\[(-?[0-9.]+),(-?[0-9.]+)\\]").find(txt, ini)!!
            val d = GeoPoint(p.groupValues[2].toDouble(), p.groupValues[1].toDouble()).distanceTo(GeoPoint(c[1].toDouble(), c[2].toDouble()))
            assertTrue("${c[4]} a ${d.toInt()} m", d < 5000)
        }
    }

    @Test fun buscaDeCidadeSemInternet() {
        assertEquals("Petrópolis", g.startingWith("petropolis").first().name)
        assertEquals("Juiz de Fora", g.startingWith("Juiz de").first().name)
        assertTrue(g.startingWith("zzqqxxw").isEmpty() && g.startingWith("pe").isEmpty())
    }

    @Test fun contornoDeAreaConhecida() {
        val quadrado = listOf(-22.80 to -43.30, -22.80 to -43.29, -22.79 to -43.29, -22.79 to -43.30).map { GeoPoint(it.first, it.second) }
        val k = KnownRisk(true, GeoPoint(-22.795, -43.295), 300, "x", "y", "z", listOf(quadrado))
        assertTrue(k.near(GeoPoint(-22.7999, -43.2999)) && k.contains(GeoPoint(-22.7999, -43.2999))) // canto: fora do círculo, dentro do contorno
        assertFalse(k.contains(GeoPoint(-22.7999, -43.3001)))
    }
}
