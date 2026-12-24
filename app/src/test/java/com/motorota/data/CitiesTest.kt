package com.motorota.data

import com.motorota.routing.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class CitiesTest {
    companion object {
        private val caxias = GeoPoint(-22.7858, -43.3117)

        @BeforeClass @JvmStatic fun carrega() =
            Cities.load(listOf("src/main/assets", "app/src/main/assets").map { File(it, "municipios.csv") }.first { it.exists() }.readLines())
    }

    private fun one(q: String) = Cities.find(q, caxias).cities.firstOrNull()?.let { "${it.name}-${it.uf}" }

    /** pedido real de 23/12/2026 que foi parar em "Rincão do Gramado" */
    @Test fun cidadeComEstado() {
        listOf("Gramado Rio Grande do Sul", "Gramado, Rio Grande do Sul", "Rio Grande do Sul Gramado", "Gramado no Rio Grande do Sul", "Gramado RS", "cidade de Gramado, RS")
            .forEach { assertEquals(it, "Gramado-RS", one(it)); assertTrue(it, Cities.find(it, caxias).sure) }
        assertEquals("Campo Grande-MS", one("Campo Grande Mato Grosso do Sul"))
        assertEquals("Bonito-PA", one("Bonito Pará"))
        assertEquals("São Paulo-SP", one("São Paulo"))
    }

    @Test fun homonimoMaisPertoPrimeiro() {
        assertEquals("Bom Jesus do Itabapoana-RJ", one("Bom Jesus do Itabapoana"))
        assertEquals("Santa Luzia-MG", one("Santa Luzia"))
        assertTrue(Cities.find("Santa Luzia", caxias).cities.size >= 3)
    }

    @Test fun oQueNaoEhCidade() {
        listOf("Xerém", "Xerém Rio de Janeiro", "Sabenauto Duque de Caxias", "Rua Rio Grande do Sul", "posto", "Barra da Tijuca").forEach { assertEquals(it, null, one(it)) }
    }

    @Test fun todasNoBrasilESemInternet() {
        assertTrue(Cities.startingWith("Petrop", caxias).first().name == "Petrópolis")
        assertTrue(Cities.startingWith("pe", caxias).isEmpty())
        val rio = Cities.find("Rio de Janeiro", caxias).cities.single()
        assertTrue(rio.point.distanceTo(caxias) < 25_000)
    }
}
