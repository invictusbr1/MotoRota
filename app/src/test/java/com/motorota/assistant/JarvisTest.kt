package com.motorota.assistant

import com.motorota.data.News
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisTest {
    @Test fun despedidaSoQuandoEhAFraseInteira() {
        listOf("valeu", "Deixa pra lá.", "obrigado Jarvis", "é só isso", "nada não").forEach { assertTrue(it, Jarvis.isGoodbye(it)) }
        listOf("cancela a rota", "deixa eu ligar pro meu pai", "esquece esse posto e procura outro").forEach { assertFalse(it, Jarvis.isGoodbye(it)) }
    }

    @Test fun descansoDoModeloSegueOQueOGroqDiz() {
        assertEquals(16_212L, GroqBrain.restMs(429, "Please try again in 15.7125s. Need more"))
        assertEquals(853_268L, GroqBrain.restMs(429, "Please try again in 14m12.768s."))
        assertEquals(1_000L, GroqBrain.restMs(429, "Please try again in 500ms."))
        assertEquals(30_000L, GroqBrain.restMs(429, "Request too large"))
    }

    @Test fun manchetesDoRss() {
        val rss = "<channel><title>x</title><item><title>Fla vence &amp; lidera - ge</title><link>a</link><pubDate>Tue, 22 Dec 2026 02:30:00 GMT</pubDate></item></channel>"
        assertEquals(listOf("Fla vence & lidera - ge (21/12 23:30)"), News.parse(rss))
    }

    @Test fun modoFaladoPeloPiloto() {
        val m = com.motorota.routing.Mode
        assertEquals(com.motorota.routing.Mode.SEGURA, m.spoken("isso, vai na mais segura"))
        assertEquals(com.motorota.routing.Mode.RAPIDA, m.spoken("não a segura, a rápida"))
        assertEquals(com.motorota.routing.Mode.DESEMPENHO, m.spoken("desempenho"))
        assertEquals(null, m.spoken("é essa mesmo"))
        assertEquals(null, m.spoken("segurança do trabalho, em Caxias"))
    }

    @Test fun destinoSemIA() {
        mapOf(
            "me leva pra Xerém" to "Xerém", "Traça a rota para Petrópolis pela mais segura" to "Petrópolis",
            "traçar rota pra distribuidora sabenauto lá em duque de caxias" to "distribuidora sabenauto lá em duque de caxias",
            "Jarvis, bora pra Barra da Tijuca, na rápida" to "Barra da Tijuca", "quero ir para o Rio Grande do Sul" to "Rio Grande do Sul",
            "faz uma rota até a Rua Uruguaiana, 50 por favor" to "Rua Uruguaiana, 50", "seleciona a rota para Teresópolis" to "Teresópolis",
            "coloca a rota pra Sky Automotive Duque de Caxias" to "Sky Automotive Duque de Caxias",
        ).forEach { (t, d) -> assertEquals(t, d, Quick.destination(t)) }
        listOf(
            "para num posto aí", "me leva pro posto mais perto", "bora pra um restaurante", "vamos parar", "quanto falta pra chegar",
            "tem radar até Petrópolis", "liga pro meu pai", "me leva para o hospital", "muda a rota para a mais rápida", "cancela a rota",
        ).forEach { assertEquals(it, null, Quick.destination(it)) }
    }

    @Test fun paradaSemIA() {
        mapOf(
            "para num posto aí" to "posto", "adiciona uma parada na Conecta Autopeças" to "Conecta Autopeças", "vamos parar no posto mais perto" to "posto",
            "passa na Sabenauto antes" to "Sabenauto", "coloca uma parada em Itaipava" to "Itaipava", "quero parar num restaurante" to "restaurante",
        ).forEach { (t, d) -> assertEquals(t, d, Quick.stop(t)) }
        listOf("para a rota", "para a música", "passa pra próxima", "para na próxima", "vamos parar no meio do caminho", "para de falar", "me leva pra Xerém")
            .forEach { assertEquals(it, null, Quick.stop(it)) }
    }

    @Test fun perguntasSemIA() {
        mapOf(
            "quanto falta pra chegar?" to Quick.Ask.REMAINING, "que horas eu chego?" to Quick.Ask.REMAINING, "Jarvis, quanto tempo falta" to Quick.Ask.REMAINING,
            "tem radar na frente?" to Quick.Ask.RADARS, "onde é o próximo radar" to Quick.Ask.RADARS, "como tá o trânsito?" to Quick.Ask.TRAFFIC,
            "onde eu tô?" to Quick.Ask.WHERE, "que lugar é esse" to Quick.Ask.WHERE, "cancela a rota" to Quick.Ask.END, "para a navegação" to Quick.Ask.END,
        ).forEach { (t, d) -> assertEquals(t, d, Quick.ask(t)) }
        listOf("quanto falta pro Natal", "como tá o trânsito na Dutra", "marca um radar aqui", "onde tá o meu pai", "que horas são", "para num posto")
            .forEach { assertEquals(it, null, Quick.ask(it)) }
    }

    @Test fun confirmacaoSemIA() {
        listOf("sim", "é", "isso, vai na segura", "é essa mesmo", "rápida", "pode ser", "bora", "desempenho")
            .forEach { assertEquals(it, true, Quick.answer(it)) }
        listOf("não", "não, não é essa não", "errado").forEach { assertEquals(it, false, Quick.answer(it)) }
        listOf("não, é Paty do Alferes", "tem posto no caminho?", "não a segura, a rápida", "").forEach { assertEquals(it, null, Quick.answer(it)) }
        assertEquals("Paty do Alferes", Quick.correction("não, é Paty do Alferes"))
        assertEquals("Caxias", Quick.correction("não não, é em Caxias"))
        assertEquals(null, Quick.correction("não, é essa aí"))
        assertEquals(com.motorota.routing.Mode.RAPIDA, Quick.change("muda pra rápida"))
        assertEquals(null, Quick.change("coloca uma música mais rápida"))
    }

    @Test fun escolheDaLista() {
        val l = listOf("Lupi Auto Peças Padre Miguel", "Lupi Auto Peças Rocha Miranda", "Sky Automotive Gramacho")
        assertEquals(1, Quick.pick("o segundo", l))
        assertEquals(0, Quick.pick("a de Padre Miguel", l))
        assertEquals(2, Quick.pick("Automotive", l))
        assertEquals(null, Quick.pick("Lupi", l))
        assertEquals(null, Quick.pick("quanto falta", l))
    }

    @Test fun lugarFaladoCurto() {
        assertEquals("Gramacho, Duque de Caxias", Quick.where("Sky Automotive", "12 km · Rod. Washington Luiz, 6685 - Gramacho, Duque de Caxias - RJ, 25265-008"))
        assertEquals("Rio de Janeiro", Quick.where("Xerém", "26 km · Rio de Janeiro"))
        assertEquals("", Quick.where("Casa", "3 km"))
    }

    @Test fun cotaDoGeminiDescansaAteOutroDia() {
        assertTrue(GroqBrain.restMs(429, "Please retry in 12h33m11.47s".replace("retry in", "try again in")) > 12 * 3_600_000L)
    }
}
