package com.motorota.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motorota.data.CityCrossing
import java.util.Locale

/** do cinza (nível 1) ao roxo vivo (5): risco é sempre roxo, para não confundir com trânsito */
fun riskColor(level: Int) = listOf(Color(0xFF475569), Color(0xFF64748B), Color(0xFF8F86B5), Color(0xFFAF7BD6), Color(0xFFCB5AE6), Color(0xFFE935F5))[level.coerceIn(0, 5)]

/** Cidades do caminho: barra com o risco de cada pedaço e a lista (as 3 piores; toque para ver todas). */
@Composable
fun RiskOnRoute(cities: List<CityCrossing>) {
    var all by remember(cities) { mutableStateOf(false) }
    val br = Locale("pt", "BR")
    Surface(
        color = SurfaceCard,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, PanelBorder, RoundedCornerShape(14.dp)).clickable { all = !all },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            val hot = cities.sumOf { it.hotKm }
            Text(
                "Assalto e violência no caminho" + if (hot >= 1) String.format(br, " · %.0f km em área crítica", hot) else "",
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            )
            Row(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape)) {
                cities.forEach { Box(Modifier.weight(it.km.toFloat().coerceAtLeast(0.1f)).height(9.dp).background(riskColor(it.city.level))) }
            }
            val shown = if (all) cities else cities.sortedByDescending { it.city.index }.take(3)
            shown.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(riskColor(c.city.level)))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${c.city.name}  ·  ${c.city.levelText}",
                        color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${String.format(br, "%,d", c.city.robberies)} roubos/ano" + if (c.city.estimated) " (est.)" else "",
                        color = TextDim, fontSize = 12.sp, maxLines = 1,
                    )
                }
            }
            if (cities.size > 3) Text(if (all) "Mostrar só as piores" else "Ver as ${cities.size} cidades do caminho", color = Color(0xFF93C5FD), fontSize = 12.5.sp)
        }
    }
}
