package app.orbit

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Type scale from the spec (pt read as dp/sp). */
object OrbitType {
    val screenTitle = TextStyle(fontFamily = Inter, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.03).em)
    val sheetTitle = TextStyle(fontFamily = Inter, fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    val rowTitle = TextStyle(fontFamily = Inter, fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val body = TextStyle(fontFamily = Inter, fontSize = 14.5.sp, lineHeight = 21.sp)
    val caption = TextStyle(fontFamily = Inter, fontSize = 13.5.sp)
    val chip = TextStyle(fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    val accessory = TextStyle(fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    val tag = TextStyle(fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    val button = TextStyle(fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    val status = TextStyle(fontFamily = Inter, fontSize = 25.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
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
fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier,
              track: Color = Orbit.c.screen2, thumb: Color = Orbit.c.screen) {
    Row(modifier.fillMaxWidth().clip(CircleShape).background(track).padding(4.dp)) {
        options.forEach { (key, label) ->
            val on = key == selected
            Box(
                Modifier.weight(1f).height(36.dp)
                    .then(if (on) Modifier.shadow(3.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.10f))
                        .clip(CircleShape).background(thumb) else Modifier.clip(CircleShape))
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

// ---------------------------------------------------------------- second pass (screens 09-22)

/** Icons the core icon set lacks, as Material paths. */
object OrbitIcons {
    private fun icon(name: String, path: String) = androidx.compose.ui.graphics.vector.ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(androidx.compose.ui.graphics.vector.addPathNodes(path), fill = androidx.compose.ui.graphics.SolidColor(Color.Black)).build()
    val Bolt = icon("bolt", "M11,21h-1l1,-7H7.5c-0.88,0 -0.33,-0.75 -0.31,-0.78C8.48,10.94 10.42,7.54 13.01,3h1l-1,7h3.51c0.4,0 0.62,0.19 0.4,0.66C12.97,17.55 11,21 11,21z")
    val Car = icon("car", "M18.92,6.01C18.72,5.42 18.16,5 17.5,5h-11c-0.66,0 -1.21,0.42 -1.42,1.01L3,12v8c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-1h12v1c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-8l-2.08,-5.99zM6.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,13 6.5,13s1.5,0.67 1.5,1.5S7.33,16 6.5,16zM17.5,16c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM5,11l1.5,-4.5h11L19,11L5,11z")
    val Group = icon("group", "M16,11c1.66,0 2.99,-1.34 2.99,-3S17.66,5 16,5c-1.66,0 -3,1.34 -3,3s1.34,3 3,3zM8,11c1.66,0 2.99,-1.34 2.99,-3S9.66,5 8,5C6.34,5 5,6.34 5,8s1.34,3 3,3zM8,13c-2.33,0 -7,1.17 -7,3.5L1,19h14v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5zM16,13c-0.29,0 -0.62,0.02 -0.97,0.05 1.16,0.84 1.97,1.97 1.97,3.45L17,19h6v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5z")
    val Pause = icon("pause", "M6,19h4L10,5L6,5v14zM14,5v14h4L18,5h-4z")
    val Download = icon("download", "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z")
    val Server = icon("server", "M4,3h16c0.55,0 1,0.45 1,1v6c0,0.55 -0.45,1 -1,1H4c-0.55,0 -1,-0.45 -1,-1V4c0,-0.55 0.45,-1 1,-1zM4,13h16c0.55,0 1,0.45 1,1v6c0,0.55 -0.45,1 -1,1H4c-0.55,0 -1,-0.45 -1,-1v-6c0,-0.55 0.45,-1 1,-1zM7,8.5c0.83,0 1.5,-0.67 1.5,-1.5S7.83,5.5 7,5.5 5.5,6.17 5.5,7 6.17,8.5 7,8.5zM7,18.5c0.83,0 1.5,-0.67 1.5,-1.5s-0.67,-1.5 -1.5,-1.5 -1.5,0.67 -1.5,1.5 0.67,1.5 1.5,1.5z")
}

/** Section header: 12.5 semibold ink-3 capitals, 6 % tracking, 20 above and 8 below. */
@Composable
fun SectionHeader(text: String) {
    Text(text.uppercase(), Modifier.padding(top = 20.dp, bottom = 8.dp, start = 4.dp), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.06.em, color = Orbit.c.ink3)
}

/** Grouped list: screen-2 container, radius 18, hairlines between rows. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Orbit.c.screen2).padding(horizontal = 15.dp), content = content)
}

/** A grouped-list row: 36 icon tile, title, subtitle, and a trailing chevron, text action or control. */
@Composable
fun GroupRow(
    title: String, subtitle: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = Orbit.c.accentInk, iconBg: Color = Orbit.c.accentSoft, divider: Boolean = false,
    action: String? = null, actionColor: Color = Orbit.c.accentInk, chevron: Boolean = false, titleColor: Color = Orbit.c.ink,
    onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    Column {
        if (divider) Hairline()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 53.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(iconBg), contentAlignment = Alignment.Center) {
                    Icon(it, null, tint = iconTint, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(13.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = OrbitType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = titleColor)
                subtitle?.let { Text(it, style = OrbitType.caption, color = Orbit.c.ink3) }
            }
            trailing?.let { Spacer(Modifier.width(10.dp)); it() }
            action?.let { Spacer(Modifier.width(10.dp)); Text(it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = actionColor) }
            if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Orbit.c.ink3, modifier = Modifier.size(22.dp))
        }
    }
}

/** Toggle: 51 × 31 track, accent when on, line-2 when off; 27 white knob with a soft shadow. */
@Composable
fun OrbitToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val x by androidx.compose.animation.core.animateDpAsState(if (checked) 22.dp else 2.dp, label = "knob")
    Box(
        Modifier.size(51.dp, 31.dp).clip(CircleShape).background(if (checked) Orbit.c.accent else Orbit.c.line2)
            .clickable { onChange(!checked) }
            .semantics { role = androidx.compose.ui.semantics.Role.Switch; this.selected = checked },
    ) {
        Box(Modifier.offset(x = x, y = 2.dp).size(27.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White))
    }
}

/** Text field: screen-2 fill, 1 dp line border, radius 17, small label above the value. */
@Composable
fun LabeledField(
    value: String, onChange: (String) -> Unit, label: String, placeholder: String = "", modifier: Modifier = Modifier,
    isError: Boolean = false, keyboard: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
) {
    val ink = Orbit.c.ink
    // Tapping anywhere on the field, its label included, puts the cursor in it.
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Orbit.c.screen2)
            .border(1.dp, if (isError) OrbitColors.Sos else Orbit.c.line, RoundedCornerShape(17.dp))
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { focus.requestFocus() }
            .padding(horizontal = 15.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Orbit.c.ink3)
        androidx.compose.foundation.text.BasicTextField(
            value, onChange, singleLine = true, keyboardOptions = keyboard,
            textStyle = TextStyle(fontFamily = Inter, fontSize = 17.sp, color = ink), cursorBrush = androidx.compose.ui.graphics.SolidColor(Orbit.c.accent),
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp).focusRequester(focus),
            decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, fontSize = 17.sp, color = Orbit.c.ink3); inner() } },
        )
    }
}

/** Slider: 6 dp track on screen-2, accent fill up to a 26 dp white knob with a hairline and shadow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrbitSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>) {
    Slider(
        value, onChange, valueRange = range,
        thumb = { Box(Modifier.size(26.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(Color.White).border(1.dp, Orbit.c.line, CircleShape)) },
        track = { st ->
            val f = (st.value - st.valueRange.start) / (st.valueRange.endInclusive - st.valueRange.start)
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Orbit.c.screen2)) {
                Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(Orbit.c.accent))
            }
        },
    )
}

/** Full-screen page: screen background, 26 bold title and an ink-3 explanation, scrolling content. */
@Composable
fun Page(title: String, subtitle: String? = null, close: () -> Unit, bottom: (@Composable ColumnScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    androidx.activity.compose.BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize(), color = Orbit.c.screen, contentColor = Orbit.c.ink) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .padding(horizontal = 22.dp).padding(top = 28.dp, bottom = 16.dp),
            ) {
                Text(title, style = OrbitType.screenTitle, color = Orbit.c.ink)
                subtitle?.let { Spacer(Modifier.height(6.dp)); Text(it, style = OrbitType.caption, color = Orbit.c.ink3) }
                content()
            }
            bottom?.let { Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 16.dp), content = it) }
        }
    }
}

/** Appearance picker: three preview tiles (System / Light / Dark) with a radio under each. */
@Composable
fun AppearancePicker(selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(Appearance.SYSTEM to "System", Appearance.LIGHT to "Light", Appearance.DARK to "Dark").forEach { (key, label) ->
            val on = key == selected
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(15.dp)).clickable { onSelect(key) }
                    .semantics { this.selected = on; role = androidx.compose.ui.semantics.Role.RadioButton },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f / 1.25f).clip(RoundedCornerShape(15.dp))
                        .border(if (on) 2.dp else 1.dp, if (on) Orbit.c.accent else Orbit.c.line2, RoundedCornerShape(15.dp)).padding(if (on) 4.dp else 3.dp)
                        .clip(RoundedCornerShape(12.dp)),
                ) {
                    when (key) {
                        Appearance.LIGHT -> ThemePreview(false, Modifier.fillMaxSize())
                        Appearance.DARK -> ThemePreview(true, Modifier.fillMaxSize())
                        else -> Row(Modifier.fillMaxSize()) {
                            ThemePreview(false, Modifier.weight(1f).fillMaxHeight()); ThemePreview(true, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(18.dp).clip(CircleShape)
                            .then(if (on) Modifier.background(Orbit.c.accent) else Modifier.border(1.5.dp, Orbit.c.ink3, CircleShape)),
                        contentAlignment = Alignment.Center,
                    ) { if (on) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(13.dp)) }
                    Spacer(Modifier.width(6.dp))
                    Text(label, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = Orbit.c.ink)
                }
            }
        }
    }
}

/** A tiny home screen in one theme: map on top, sheet with two rows below. */
@Composable
private fun ThemePreview(dark: Boolean, modifier: Modifier) {
    val land = if (dark) Color(0xFF171B20) else Color(0xFFEEF1EC)
    val sheet = if (dark) Color(0xFF0E1013) else Color.White
    val line = if (dark) Color.White.copy(alpha = 0.25f) else Color(0xFF0D1015).copy(alpha = 0.25f)
    val accent = if (dark) OrbitColors.AccentDark else OrbitColors.Accent
    Column(modifier.background(land)) {
        Spacer(Modifier.weight(0.55f))
        Column(Modifier.weight(0.45f).fillMaxWidth().clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)).background(sheet).padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(12.dp, 2.dp).clip(CircleShape).background(line))
            repeat(2) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(accent)); Spacer(Modifier.width(4.dp))
                    Box(Modifier.weight(1f).height(2.dp).clip(CircleShape).background(line))
                }
            }
        }
    }
}

/** Banner over the map: 90 % wide, radius 19. Problems on sos red, confirmations on near-black. */
@Composable
fun MapBanner(title: String, subtitle: String? = null, problem: Boolean, action: String? = null, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val bg = if (problem) OrbitColors.Sos else Color(0xFF15181C).copy(alpha = 0.92f)
    val content: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 15.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                subtitle?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp) }
            }
            action?.let { Spacer(Modifier.width(10.dp)); Text(it, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
        }
    }
    val m = modifier.fillMaxWidth(0.9f)
    if (onClick != null) Surface(onClick = onClick, shape = RoundedCornerShape(19.dp), color = bg, shadowElevation = 8.dp, modifier = m) { content() }
    else Surface(shape = RoundedCornerShape(19.dp), color = bg, shadowElevation = 8.dp, modifier = m) { content() }
}

/** Dialog card: screen background, radius 25, 21 padding, over a dim. */
@Composable
fun OrbitDialog(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(25.dp), color = Orbit.c.screen, contentColor = Orbit.c.ink, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(21.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

/**
 * The Orbit logo (design/logo/orbit-logo.svg), drawn as the website does: a rounded
 * gradient square, a ring, a centre dot and an orbit dot that can circle slowly.
 */
@Composable
fun OrbitLogo(size: Dp, spin: Boolean = false) {
    val angle = if (spin) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "orbit")
        t.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(12_000, easing = androidx.compose.animation.core.LinearEasing)), label = "dot").value
    } else 0f
    Canvas(Modifier.size(size).semantics { contentDescription = "Orbit" }) {
        val u = this.size.width / 28f
        drawRoundRect(
            androidx.compose.ui.graphics.Brush.linearGradient(
                0f to Color(0xFF4FD1BC), 0.55f to Color(0xFF0F9D8A), 1f to Color(0xFF0A6E61),
                start = Offset.Zero, end = Offset(this.size.width, this.size.height)),
            cornerRadius = CornerRadius(9 * u, 9 * u),
        )
        val c = Offset(14 * u, 14 * u)
        drawCircle(Color.White.copy(alpha = 0.75f), 8.25f * u, c, style = Stroke(1.5f * u))
        drawCircle(Color.White, 3 * u, c)
        val a = Math.toRadians(angle.toDouble() - 90.0)
        drawCircle(Color.White, 2.5f * u, Offset(c.x + 9 * u * Math.cos(a).toFloat(), c.y + 9 * u * Math.sin(a).toFloat()))
    }
}
