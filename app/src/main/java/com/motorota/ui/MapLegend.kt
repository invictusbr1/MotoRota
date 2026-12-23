package com.motorota.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motorota.AppViewModel

/** O que cada cor quer dizer: roxo é risco, laranja a vermelho é trânsito lento. */
@Composable
fun MapLegend(vm: AppViewModel, modifier: Modifier = Modifier) {
    val risk = Color(android.graphics.Color.parseColor(if (vm.night) MapLayers.RISK_NIGHT else MapLayers.RISK_DAY))
    val rows = listOfNotNull(
        if (vm.riskOnMap && vm.knownRisksOn) "Risco de assalto" to listOf(risk.copy(alpha = 0.3f), risk) else null,
        if (vm.trafficOn && com.motorota.data.Traffic.enabled) "Trânsito lento" to listOf(Color(0xFFF97316), Color(0xFFE11D1D), Color(0xFF991B1B)) else null,
    )
    if (rows.isEmpty()) return
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).background(if (LocalLight.current) Color.White else Panel).border(1.dp, if (LocalLight.current) Color(0xFFDCE2EA) else PanelBorder, RoundedCornerShape(10.dp)).padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        rows.forEach { (name, colors) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(26.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(colors)))
                Spacer(Modifier.width(7.dp))
                Text(name, color = buttonInk(), fontSize = 12.sp)
            }
        }
    }
}
