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
}
