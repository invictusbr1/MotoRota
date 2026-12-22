package com.motorota.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Manchetes recentes (Google Notícias, grátis e sem chave) para o Jarvis não inventar fato atual. */
object News {
    suspend fun search(q: String): String = withContext(Dispatchers.IO) {
        val r = Http.request(
            "https://news.google.com/rss/search?q=" + URLEncoder.encode("$q when:7d", "UTF-8") + "&hl=pt-BR&gl=BR&ceid=BR:pt-419",
            readTimeoutMs = 8_000,
        )
        if (!r.ok) return@withContext "Não consegui consultar as notícias agora (${r.reason()})."
        parse(r.text).ifEmpty { return@withContext "Nenhuma notícia recente sobre isso." }.joinToString("; ")
    }

    internal fun parse(rss: String): List<String> =
        Regex("<item>.*?<title>(.*?)</title>.*?<pubDate>(.*?)</pubDate>", RegexOption.DOT_MATCHES_ALL).findAll(rss).take(6).map { m ->
            val title = m.groupValues[1].replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")
            val whenTxt = runCatching {
                ZonedDateTime.parse(m.groupValues[2], DateTimeFormatter.RFC_1123_DATE_TIME)
                    .withZoneSameInstant(ZoneId.of("America/Sao_Paulo")).format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
            }.getOrDefault("")
            "$title ($whenTxt)"
        }.toList()
}
