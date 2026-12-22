package com.motorota.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motorota.nav.Forks
import com.motorota.nav.Instructions
import com.motorota.nav.NavState
import com.motorota.routing.RouteHint
import com.motorota.routing.RouteResult
import com.motorota.routing.formatDistance
import kotlin.math.cos
import kotlin.math.sin

private val Right = Color(0xFF4ADE80) // a pista certa: verde, a única cor viva do desenho
private val Wrong = Color(0xFF566273)

/** Cartão grande da aproximação: desenho da bifurcação, qual pegar, placa e faixas. */
@Composable
fun TurnView(route: RouteResult, hint: RouteHint, st: NavState) {
    val pass = Forks.toPass(route, hint, st.alongM)
    val lanes = Forks.lanesFor(route, hint)
    Column(Modifier.background(Color(0xFF0D2A55)).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ManeuverPicture(hint, pass, 100.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (st.distToHintM < 30) "AGORA" else formatDistance(st.distToHintM),
                    fontSize = 38.sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1,
                )
                Text(
                    Instructions.short(hint).replace(" na bifurcação", "").replaceFirstChar { it.uppercase() },
                    fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (Forks.side(hint) != 0 && pass > 0) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (pass == 1) "PASSE 1 ENTRADA ANTES" else "PASSE $pass ENTRADAS ANTES",
                        fontSize = 14.sp, fontWeight = FontWeight.Black, color = Color(0xFF1F1300),
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFFBBF24)).padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }
        if (hint.sign.isNotBlank()) {
            // igual à placa verde da rodovia: o olho procura a mesma coisa lá fora
            Spacer(Modifier.height(8.dp))
            Text(
                hint.sign.replace("sentido ", "").replace("pela ", "").replace(", ", "  ·  ").replaceFirstChar { it.uppercase() },
                fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF00693E))
                    .border(2.dp, Color.White, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
        if (lanes != null) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                lanes.forEach { l ->
                    Box(
                        Modifier.weight(1f, fill = false).width(58.dp).height(40.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (l.follow) Right else Color(0xFF1B2430)),
                        contentAlignment = Alignment.Center,
                    ) { ManeuverIcon(RouteHint(0, l.cmd, 0), 32.dp, if (l.follow) Color(0xFF052E16) else Wrong) }
                }
            }
        }
    }
}

/**
 * Desenho do cruzamento como ele é: a pista certa em verde com seta, as outras em cinza e, no tronco,
 * as entradas do mesmo lado que ainda faltam passar. Sem dado das outras pistas, fica o ícone comum.
 */
@Composable
fun ManeuverPicture(hint: RouteHint?, pass: Int, size: Dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(16.dp)).background(Color(0xFF0B1220)),
        contentAlignment = Alignment.Center,
    ) {
        val round = hint != null && hint.cmd in 13..14 && hint.exit > 0
        if (hint == null || (!round && (hint.others.isEmpty() || hint.cmd in setOf(10, 11, 15)))) {
            ManeuverIcon(hint, size * 0.72f, Right)
        } else Canvas(Modifier.size(size)) { if (round) roundabout(hint) else fork(hint, pass) }
    }
}

private fun dir(deg: Float) = Math.toRadians(deg.toDouble()).let { Offset(sin(it).toFloat(), -cos(it).toFloat()) }

private fun DrawScope.arrow(tip: Offset, deg: Float, w: Float) {
    val d = dir(deg); val n = Offset(-d.y, d.x)
    drawPath(Path().apply {
        val a = tip + d * (w * 1.5f); val b = tip + n * (w * 1.35f); val c = tip - n * (w * 1.35f)
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close()
    }, Right)
}

private fun DrawScope.fork(hint: RouteHint, pass: Int) {
    val s = size.minDimension; val w = s * 0.11f
    val node = Offset(s * 0.5f, s * 0.60f); val foot = Offset(s * 0.5f, s * 1.02f)
    val (good, others) = Forks.drawAngles(hint)
    fun way(deg: Float, len: Float): Pair<Path, Offset> {
        val end = node + dir(deg) * len
        val mid = node + Offset(0f, -len * 0.30f)
        return Path().apply { moveTo(foot.x, foot.y); lineTo(node.x, node.y); quadraticBezierTo(mid.x, mid.y, end.x, end.y) } to end
    }
    others.forEach { drawPath(way(it, s * 0.46f).first, Wrong, style = Stroke(w * 0.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    val side = Forks.side(hint)
    for (i in 0 until pass.coerceAtMost(2)) { // entradas que ainda vêm antes
        val from = Offset(node.x, foot.y - s * (0.06f + 0.13f * i))
        drawLine(Wrong, from, from + dir(60f * side) * (s * 0.32f), w * 0.7f, StrokeCap.Round)
    }
    val (path, end) = way(good, s * 0.36f)
    drawPath(path, Right, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    arrow(end, good, w)
}

private fun DrawScope.roundabout(hint: RouteHint) {
    val s = size.minDimension; val w = s * 0.10f; val r = s * 0.20f
    val c = Offset(s * 0.5f, s * 0.48f)
    drawCircle(Wrong, r, c, style = Stroke(w * 0.8f))
    // no Brasil roda no sentido anti-horário: entra por baixo e a 1ª saída é a da direita
    val out = hint.angle.toFloat().coerceIn(-170f, 130f)
    for (i in 1 until hint.exit.coerceAtMost(5)) {
        val a = 150f + (out - 150f) * i / hint.exit
        drawLine(Wrong, c + dir(a) * r, c + dir(a) * (s * 0.36f), w * 0.8f, StrokeCap.Round)
    }
    drawLine(Right, Offset(c.x, s * 1.02f), c + Offset(0f, r), w, StrokeCap.Round)
    // arco do Canvas: 0 = leste, horário. A entrada (sul) é 90; o ângulo da rota (0 = norte) é a - 90
    drawArc(Right, 90f, (out - 90f) - 90f, false, c - Offset(r, r), androidx.compose.ui.geometry.Size(2 * r, 2 * r), style = Stroke(w))
    val end = c + dir(out) * (s * 0.34f)
    drawLine(Right, c + dir(out) * r, end, w, StrokeCap.Round)
    arrow(end, out, w)
}
