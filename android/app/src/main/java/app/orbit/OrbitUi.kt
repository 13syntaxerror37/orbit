package app.orbit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Type scale from the spec (pt read as dp/sp). */
object OrbitType {
    val screenTitle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.03).em)
    val sheetTitle = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    val rowTitle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val body = TextStyle(fontSize = 14.5.sp, lineHeight = 21.sp)
    val caption = TextStyle(fontSize = 13.5.sp)
    val chip = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    val accessory = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    val tag = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    val button = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    val status = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
}

/** Sheet grabber: 44 × 5, fully rounded, line-2, 15 below it. */
@Composable
fun Grabber(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(bottom = 15.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp, 5.dp).clip(CircleShape).background(Orbit.c.line2))
    }
}

/** Sheet title left (21 bold), accent-ink accessory right, 8 below. */
@Composable
fun SheetTitle(title: String, accessory: String? = null, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = OrbitType.sheetTitle, color = Orbit.c.ink, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        accessory?.let { Text(it, style = OrbitType.accessory, color = Orbit.c.accentInk) }
    }
}

/** 1 dp hairline in the line colour. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Orbit.c.line))
}

/** Body text in ink-2 (explanations under titles). */
@Composable
fun BodyText(text: String, modifier: Modifier = Modifier, color: Color = Orbit.c.ink2) {
    Text(text, modifier, style = OrbitType.body, color = color)
}

/** Circle with white bold initials at 36 % of the diameter. */
@Composable
fun InitialsAvatar(initials: String, color: Color, size: Dp = 42.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp)
    }
}

/** Battery: 25 × 13 outline (1.5 ink-3, radius 3), accent fill (red at 20 % or less), then the %. */
@Composable
fun Battery(pct: Int, modifier: Modifier = Modifier) {
    val low = pct <= 20
    val outline = Orbit.c.ink3
    val fill = if (low) OrbitColors.Sos else Orbit.c.accent
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(27.dp, 13.dp)) {
            val w = 25.dp.toPx(); val h = size.height; val s = 1.5.dp.toPx()
            drawRoundRect(outline, Offset(s / 2, s / 2), Size(w - s, h - s), CornerRadius(3.dp.toPx()), style = Stroke(s))
            // Terminal nub.
            drawRoundRect(outline, Offset(w + 0.5.dp.toPx(), h * 0.32f), Size(1.5.dp.toPx(), h * 0.36f), CornerRadius(1.dp.toPx()))
            val inset = s + 1.dp.toPx()
            val inner = (w - 2 * inset) * (pct.coerceIn(0, 100) / 100f)
            if (inner > 0f) drawRoundRect(fill, Offset(inset, inset), Size(inner.coerceAtLeast(1.5.dp.toPx()), h - 2 * inset), CornerRadius(1.5.dp.toPx()))
        }
        Spacer(Modifier.width(5.dp))
        Text("$pct%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (low) OrbitColors.Sos else Orbit.c.ink2, maxLines = 1)
    }
}

/** Place icon tile: 39 square, radius 12, accent-soft, accent-ink pin. */
@Composable
fun PlaceTile() {
    Box(Modifier.size(39.dp).clip(RoundedCornerShape(12.dp)).background(Orbit.c.accentSoft), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Place, null, tint = Orbit.c.accentInk, modifier = Modifier.size(20.dp))
    }
}

/** Capsule tag on screen-2. */
@Composable
fun Tag(text: String) {
    Text(text, Modifier.clip(CircleShape).background(Orbit.c.screen2).padding(horizontal = 7.dp, vertical = 4.dp),
        style = OrbitType.tag, color = Orbit.c.ink2, maxLines = 1)
}

/** See-through capsule over the map: glass, hairline border, soft shadow. */
@Composable
fun GlassChip(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val m = modifier.shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f))
    val inner: @Composable () -> Unit = {
        Row(Modifier.border(1.dp, Orbit.c.line, CircleShape).padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
    if (onClick != null) Surface(onClick = onClick, shape = CircleShape, color = Orbit.c.glass, contentColor = Orbit.c.ink, modifier = m) { inner() }
    else Surface(shape = CircleShape, color = Orbit.c.glass, contentColor = Orbit.c.ink, modifier = m) { inner() }
}

/** Primary button: full width, 52 tall, capsule, accent, white label. */
@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = CircleShape, modifier = modifier.fillMaxWidth().height(52.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Orbit.c.accent, contentColor = Color.White,
            disabledContainerColor = Orbit.c.screen2, disabledContentColor = Orbit.c.ink3),
        contentPadding = PaddingValues(horizontal = 28.dp),
    ) { Text(text, style = OrbitType.button) }
}

/** Secondary button: same shape on screen-2 with ink label. */
@Composable
fun SecondaryButton(modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = CircleShape, modifier = modifier.fillMaxWidth().height(52.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Orbit.c.screen2, contentColor = Orbit.c.ink,
            disabledContainerColor = Orbit.c.screen2, disabledContentColor = Orbit.c.ink3),
        elevation = null, contentPadding = PaddingValues(horizontal = 28.dp),
    ) { ProvideTextStyle(OrbitType.button) { content() } }
}

/** Danger button: same shape, sos at 14 %, sos label. */
@Composable
fun DangerButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick, shape = CircleShape, modifier = modifier.fillMaxWidth().height(52.dp),
        colors = ButtonDefaults.buttonColors(containerColor = OrbitColors.Sos.copy(alpha = 0.14f), contentColor = OrbitColors.Sos),
        elevation = null,
    ) { Text(text, style = OrbitType.button) }
}

/** Text field on screen-2 with no outline until focused. */
@Composable
fun OrbitField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    isError: Boolean = false, supportingText: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, isError = isError, supportingText = supportingText,
        shape = RoundedCornerShape(15.dp), modifier = modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Orbit.c.screen2, focusedContainerColor = Orbit.c.screen2,
            unfocusedBorderColor = Color.Transparent, focusedBorderColor = Orbit.c.accent,
            unfocusedLabelColor = Orbit.c.ink3, focusedLabelColor = Orbit.c.accentInk,
        ),
    )
}

/** Trip thumbnail: 65 × 44, radius 12, map-land background, 3 dp rounded route in the member's colour. */
@Composable
fun RouteThumb(points: List<Pair<Double, Double>>, color: Color) {
    val land = if (Orbit.c.dark) Color(0xFF171B20) else Color(0xFFEEF1EC)
    Canvas(Modifier.size(65.dp, 44.dp).clip(RoundedCornerShape(12.dp)).background(land)) {
        if (points.size < 2) return@Canvas
        val lats = points.map { it.first }; val lons = points.map { it.second }
        val minLat = lats.min(); val maxLat = lats.max(); val minLon = lons.min(); val maxLon = lons.max()
        val pad = 8.dp.toPx()
        val w = size.width - 2 * pad; val h = size.height - 2 * pad
        // Keep the route's shape: one scale for both axes (longitude shrunk by latitude).
        val k = kotlin.math.cos(Math.toRadians((minLat + maxLat) / 2))
        val spanX = ((maxLon - minLon) * k).coerceAtLeast(1e-9); val spanY = (maxLat - minLat).coerceAtLeast(1e-9)
        val scale = minOf(w / spanX, h / spanY)
        val ox = pad + (w - spanX * scale) / 2; val oy = pad + (h - spanY * scale) / 2
        val path = Path()
        // At most ~60 points: plenty for 65 dp.
        val step = (points.size / 60).coerceAtLeast(1)
        points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }.forEachIndexed { i, (lat, lon) ->
            val x = (ox + (lon - minLon) * k * scale).toFloat(); val y = (oy + (maxLat - lat) * scale).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Segmented control (spec: Pause): capsule track on screen-2, selected segment on screen with a soft shadow. */
@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clip(CircleShape).background(Orbit.c.screen2).padding(4.dp)) {
        options.forEach { (key, label) ->
            val on = key == selected
            Box(
                Modifier.weight(1f).height(36.dp)
                    .then(if (on) Modifier.shadow(3.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.10f))
                        .clip(CircleShape).background(Orbit.c.screen) else Modifier.clip(CircleShape))
                    .clickable { onSelect(key) }
                    .semantics { this.selected = on; role = androidx.compose.ui.semantics.Role.Tab },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) Orbit.c.ink else Orbit.c.ink2, maxLines = 1)
            }
        }
    }
}
