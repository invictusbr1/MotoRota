package com.motorota.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pedidos reais (registros do app) que levaram ao lugar errado ou certo. */
class PlaceMatchTest {
    private val sabenauto = "Chevrolet Sabenauto Duque de Caxias" to "Av. Brg. Lima e Silva, 512 - Bairro - Parque, Duque de Caxias - RJ, 25085-132"
    private val fortlub = "Fortlub - Duque de Caxias" to "Rod. Washington Luiz, 6685 - Gramacho, Duque de Caxias - RJ, 25265-008"
    private fun s(q: String, p: Pair<String, String>, area: Boolean = false) = PlaceMatch.score(q, p.first, p.second, area)

    @Test fun cidadeNaoServeParaQuemPediuComercio() {
        assertEquals(0.0, s("Distribuidora Alta Duque de Caxias", "Duque de Caxias" to "20 km · RJ", area = true), 0.0)
        assertEquals(1.0, s("Duque de Caxias", "Duque de Caxias" to "20 km · RJ", area = true), 0.0)
        assertEquals(1.0, s("Xerém, Duque de Caxias", "Xerém" to "3,6 km · Duque de Caxias · Rio de Janeiro", area = true), 0.0)
    }

    @Test fun erroDeVozAindaAcha() {
        listOf("Sabenalto, Duque de Caxias", "distribuidor Sabenalto", "concessionária Sabenauto Chevrolet em Caxias", "sabenauto Caxias")
            .forEach { assertEquals(it, 1.0, s(it, sabenauto), 0.0) }
        assertEquals(1.0, s("Forte Lub, Duque de Caxias", fortlub), 0.0)
        assertEquals(1.0, s("CF Moto Barra", "CFMOTO Barra" to "Av. Lúcio Costa, 6388 - Barra da Tijuca, Rio de Janeiro - RJ"), 0.0)
        assertTrue(s("Cia Araújo São Cristóvão", "AC Araujo Distribuidora de Auto Peças Ltda." to "R. Carneiro de Campos, 42 - Imperial de São Cristóvão, Rio de Janeiro - RJ") >= 0.5)
    }

    @Test fun mesmaCidadeNaoEhMesmoLugar() {
        assertEquals(0.0, s("Barra", "CFMOTO Barra" to "Av. Lúcio Costa, 6388 - Barra da Tijuca, Rio de Janeiro - RJ"), 0.0)
        assertEquals(0.0, s("Fortlub Duque de Caxias", sabenauto), 0.0)
        assertEquals(0.0, s("Distribuidora Alta Duque de Caxias", sabenauto), 0.0)
        assertEquals(0.0, s("Distribuidora Alta Duque de Caxias", "Distribuidora da Hora" to "2,4 km · Food · Mantiquira · Duque de Caxias · RJ"), 0.0)
        assertTrue(s("Distribuidora Forte Clube", "Forte Atacadista" to "Estr. União e Indústria, 9116 - Itaipava, Petrópolis - RJ") <= 0.5)
        assertEquals(0.0, s("Rio Grande do Sul Gramado", "Rio Grande do Sul - Gramado" to "342 km · Shop · Rua Paulo · Vila Belmiro · Santos · SP"), 0.0)
        assertEquals(1.0, s("Gramado, Rio Grande do Sul", "Gramado" to "1068 km · RS", area = true), 0.0)
    }

    /** pediu parada na Conecta Autopeças e o app escolheu a loja do lado (23/12/2026) */
    @Test fun outraLojaDoMesmoRamoNaoServe() {
        assertEquals(0.0, s("Conecta Autopeças", "Rron Autopeças Xérem" to "Estrada de Xerém · Duque de Caxias"), 0.0)
        assertEquals(1.0, s("conecta auto peças xerem", "Conecta Autopeças." to "1,5 km · Estr. de Xerém - Xerém, Duque de Caxias - RJ, 25241-390"), 0.0)
    }

    @Test fun enderecoComNumero() {
        assertEquals(1.0, s("Rua Lemos 129", "Rua Lemos, 129" to "4,1 km · Duque de Caxias · RJ"), 0.0)
        assertTrue(s("Rua Lemos 129", "Rua Lemos, 12" to "4,1 km · Duque de Caxias · RJ") < 1.0)
        assertEquals(1.0, s("Rua Rio Grande do Sul", "Rua Rio Grande do Sul" to "46 km · Paciência · Rio de Janeiro · RJ"), 0.0)
    }
}
