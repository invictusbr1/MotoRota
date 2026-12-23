package com.motorota.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import com.motorota.AppViewModel

/** O que cada cor quer dizer (roxo é risco, laranja a vermelho é trânsito lento). Tocar na linha liga ou desliga aquela cor no mapa. */
@Composable
fun MapLegend(vm: AppViewModel, modifier: Modifier = Modifier) {
    val risk = Color(android.graphics.Color.parseColor(if (vm.night) MapLayers.RISK_NIGHT else MapLayers.RISK_DAY))
    val light = LocalLight.current
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(if (light) Color.White else Panel)
            .border(1.dp, if (light) Color(0xFFDCE2EA) else PanelBorder, RoundedCornerShape(12.dp)),
    ) {
        if (vm.knownRisksOn) LegendRow("Risco de assalto", vm.riskOnMap, listOf(risk.copy(alpha = 0.3f), risk)) { vm.toggleRiskOnMap() }
        if (com.motorota.data.Traffic.enabled) {
            LegendRow("Trânsito lento", vm.trafficOn, listOf(Color(0xFFF97316), Color(0xFFE11D1D), Color(0xFF991B1B))) { vm.toggleTraffic() }
        }
    }
}

@Composable
private fun LegendRow(name: String, on: Boolean, colors: List<Color>, onToggle: () -> Unit) {
    Row(
        Modifier.toggleable(value = on, role = Role.Switch) { onToggle() }.heightIn(min = 40.dp).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (on) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, contentDescription = null,
            tint = if (on) buttonInk() else TextDim, modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(8.dp))
        val bar = if (on) Brush.horizontalGradient(colors) else Brush.horizontalGradient(listOf(TextDim.copy(alpha = 0.35f), TextDim.copy(alpha = 0.35f)))
        Spacer(Modifier.width(24.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(bar))
        Spacer(Modifier.width(7.dp))
        Text(name, color = if (on) buttonInk() else TextDim, fontSize = 13.sp)
    }
}
