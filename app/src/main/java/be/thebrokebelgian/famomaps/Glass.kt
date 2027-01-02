package be.thebrokebelgian.famomaps

import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.catalog.components.LiquidToggle
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Vormgeving overgenomen van TCS Shift: zwevende capsules en rustig glas, hier met hemelblauw.

val LocalBackdrop = staticCompositionLocalOf<Backdrop> { error("Geen backdrop") }

/** Vensters worden boven alles getekend, zodat hun glas het hele scherm kan breken. */
class Overlay {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
        private set
    fun show(c: @Composable () -> Unit) { content = c }
    fun close() { content = null }
}
val LocalOverlay = staticCompositionLocalOf<Overlay> { error("Geen overlay") }

val Drawer = CubicBezierEasing(.32f, .72f, 0f, 1f)

fun Modifier.scene(dark: Boolean): Modifier = drawWithCache {
    val base = Brush.linearGradient(
        if (dark) listOf(Color(0xFF14181C), Color(0xFF1C262E), Color(0xFF14181C)) else listOf(Color(0xFFF6F8FA), Color(0xFFE7EEF3), Color(0xFFF6F8FA)))
    val glows = if (dark) listOf(Color(0xFF0B5C8A), Color(0xFF24404F), Color(0xFF1B5878)) else listOf(Color(0xFFB3DDF5), Color(0xFFD8EAF4), Color(0xFFC3E2F3))
    val centers = listOf(Offset(size.width * .12f, size.height * .12f), Offset(size.width * .94f, size.height * .48f), Offset(size.width * .15f, size.height * .92f))
    val brushes = glows.mapIndexed { i, c ->
        Brush.radialGradient(listOf(c.copy(alpha = if (dark) .62f else .80f), c.copy(alpha = 0f)), centers[i], size.maxDimension * if (i == 1) .48f else .40f)
    }
    onDrawBehind { drawRect(base); brushes.forEach { drawRect(it) } }
}

enum class Material { CARD, MODAL }

@Composable
fun Modifier.glass(radius: Dp, material: Material = Material.CARD): Modifier {
    val dark = isDark
    val surface = when (material) {
        Material.MODAL -> if (dark) Color(0xFF1E2226).copy(alpha = .82f) else Color(0xFFFFFFFF).copy(alpha = .82f)
        Material.CARD -> if (dark) Color(0xFF1E2226).copy(alpha = .60f) else Color.White.copy(alpha = .58f)
    }
    // Voor Android 12 bestaat er geen blur: dan een bijna dekkend vlak, anders loopt de tekst eronder erdoor.
    val tint = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) surface.copy(alpha = .95f) else surface
    return drawBackdrop(backdrop = LocalBackdrop.current, shape = { RoundedCornerShape(radius) }, effects = {
        vibrancy()
        blur((if (material == Material.MODAL) 12.dp else 8.dp).toPx())
        val bend = (if (material == Material.MODAL) 24.dp else 16.dp).toPx()
        lens((if (material == Material.MODAL) 24.dp else 12.dp).toPx(), bend)
    }, onDrawSurface = { drawRect(tint) })
}

/** Zachte indruk en natrilling bij het aanraken. */
@Composable
fun liquidPress(source: MutableInteractionSource): Modifier {
    val press = remember { Animatable(0f) }
    val wobble = remember { Animatable(0f) }
    LaunchedEffect(source) {
        var heldAt = 0L
        var job: Job? = null
        source.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    heldAt = SystemClock.uptimeMillis(); job?.cancel()
                    job = launch { launch { press.animateTo(1f, spring(.46f, 570f, .001f)) }; launch { wobble.snapTo(0f) } }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    job?.cancel()
                    job = launch {
                        delay((90L - (SystemClock.uptimeMillis() - heldAt)).coerceAtLeast(0L))
                        launch { press.animateTo(0f, spring(.35f, 350f, .001f)) }
                        launch { wobble.animateTo(0f, spring(.29f, 386f, .001f), initialVelocity = 34f) }
                    }
                }
            }
        }
    }
    return Modifier.graphicsLayer {
        val p = press.value.coerceIn(0f, 1.2f)
        val w = wobble.value.coerceIn(-1f, 1f) * .018f
        scaleX = 1f + .055f * p + w
        scaleY = 1f + .055f * p - w
    }
}

/** Glasrand die boven en onder oplicht. */
@Composable
private fun rim(strong: Boolean): Brush {
    val dark = isDark
    val (a, b, c) = if (strong) Triple(.95f, .12f, .70f) else if (dark) Triple(.50f, .05f, .23f) else Triple(.96f, .05f, .72f)
    return Brush.linearGradient(listOf(Color.White.copy(alpha = a), Color.White.copy(alpha = b), Color.White.copy(alpha = c)))
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Column(modifier.fillMaxWidth().clip(shape).glass(26.dp)
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .10f), shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** Verwante rijen samen in één kaart, met een dunne lijn ertussen. */
@Composable
fun <T> GlassGroup(items: List<T>, row: @Composable (T) -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    Column(Modifier.fillMaxWidth().clip(shape).glass(26.dp).border(1.dp, line, shape)) {
        items.forEachIndexed { i, item ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = line)
            row(item)
        }
    }
}

/** Rij met een tegel links. */
@Composable
fun TileRow(tileColor: Color, tile: @Composable ColumnScope.() -> Unit, onClick: () -> Unit,
            trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.size(44.dp).clip(RoundedCornerShape(15.dp)).background(tileColor),
            Arrangement.Center, Alignment.CenterHorizontally, tile)
        Column(Modifier.weight(1f), content = content)
        trailing()
    }
}

@Composable
fun SectionTitle(title: String, total: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text(total, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Detail(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)

@Composable
fun FormButton(text: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val shaped = modifier.heightIn(min = 50.dp).then(liquidPress(source))
    val shape = RoundedCornerShape(24.dp)
    val padding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)
    if (primary) Button(onClick, shaped, enabled, shape, interactionSource = source, contentPadding = padding,
        colors = ButtonDefaults.buttonColors(accent, onAccent, scheme.onSurface.copy(alpha = .12f), scheme.onSurface.copy(alpha = .38f))) {
        Text(text, maxLines = 1)
    } else OutlinedButton(onClick, shaped, enabled, shape, interactionSource = source, contentPadding = padding,
        border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = .30f)),
        colors = ButtonDefaults.outlinedButtonColors(scheme.surface.copy(alpha = .30f), scheme.onSurface)) {
        Text(text, maxLines = 1)
    }
}

/** Vlak en rand die alle invoervelden delen. */
@Composable
fun Modifier.field(): Modifier {
    val shape = RoundedCornerShape(22.dp)
    val dark = isDark
    return clip(shape).background(Color.White.copy(alpha = if (dark) .07f else .40f))
        .border(1.dp, if (dark) Color.White.copy(alpha = .24f) else Famo.Night.copy(alpha = .16f), shape)
}

@Composable
fun ToggleRow(label: String, checked: Boolean, detail: String? = null, framed: Boolean = true, leading: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    val state = rememberUpdatedState(checked)
    val change = rememberUpdatedState(onChange)
    Row(Modifier.fillMaxWidth().then(if (framed) Modifier.field() else Modifier)
        .toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = if (framed) 16.dp else 0.dp, vertical = if (leading == null) 12.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        leading?.invoke()
        Column(Modifier.weight(1f)) { Text(label); if (detail != null) Detail(detail) }
        LiquidToggle(selected = { state.value }, onSelect = { change.value(it) }, backdrop = LocalBackdrop.current)
    }
}

/** Keuze tussen enkele opties naast elkaar. */
@Composable
fun Choice(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            val on = o == selected
            Box(Modifier.weight(1f).field().then(if (on) Modifier.background(accent) else Modifier)
                .selectable(on, role = Role.Tab) { onSelect(o) }.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                Text(o, style = MaterialTheme.typography.labelLarge, color = if (on) onAccent else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

enum class Glyph(val path: String) {
    SEARCH("M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0 -13zM15.4 15.4L20 20"),
    MAP("M9 4L3.5 6.5v13L9 17l6 3 5.5 -2.5v-13L15 7zM9 4v13M15 7v13"),
    STAR("M12 3.8l2.5 5.2 5.7 .8 -4.1 4 1 5.7L12 16.8l-5.1 2.7 1 -5.7 -4.1 -4 5.7 -.8z"),
    GEAR("M10.39 5.29L10.63 2.80L13.37 2.80L13.61 5.29L15.61 6.12L17.53 4.52L19.48 6.47L17.88 8.39L18.71 10.39L21.20 10.63L21.20 13.37L18.71 13.61L17.88 15.61L19.48 17.53L17.53 19.48L15.61 17.88L13.61 18.71L13.37 21.20L10.63 21.20L10.39 18.71L8.39 17.88L6.47 19.48L4.52 17.53L6.12 15.61L5.29 13.61L2.80 13.37L2.80 10.63L5.29 10.39L6.12 8.39L4.52 6.47L6.47 4.52L8.39 6.12zM12 8.800a3.200 3.200 0 1 0 0 6.400a3.200 3.200 0 1 0 0 -6.400z"),
    LAYERS("M12 4l8.5 4.5L12 13 3.5 8.5zM3.5 12.5L12 17l8.5 -4.5M3.5 16.2L12 20.7l8.5 -4.5"),
    LOCATE("M12 5.500a6.500 6.500 0 1 0 0 13a6.500 6.500 0 1 0 0 -13zM12 2v3.500M12 18.500V22M2 12h3.500M18.500 12H22M12 10.800a1.200 1.200 0 1 0 0 2.400a1.200 1.200 0 1 0 0 -2.400z"),
    LETTER_N("M6 20V4l12 16V4"),
    NORTH("M12 4l5 15 -5 -3.500 -5 3.500z"),
    PIN("M12 21c-1.8 -4.5 -7 -6.5 -7 -11.5a7 7 0 0 1 14 0c0 5 -5.2 7 -7 11.5zM12 7.5a2.2 2.2 0 1 0 0 4.4a2.2 2.2 0 1 0 0 -4.4z"),
    TRAIN("M9 3h6a4 4 0 0 1 4 4v6a4 4 0 0 1 -4 4h-6a4 4 0 0 1 -4 -4v-6a4 4 0 0 1 4 -4zM5 10h14M8 18l-2 3M16 18l2 3"),
    CUBE("M12 3l8 4.500v9L12 21l-8 -4.500v-9zM12 12l8 -4.500M12 12L4 7.500M12 12v9"),
    FOOD("M7 3v6a2.5 2.5 0 0 0 5 0V3M9.5 3v18M17 21V3c-2.500 2 -3 6 -2.500 10H17"),
    SHOP("M5.5 8h13l1 12.5h-15zM8.5 10.5V7a3.500 3.500 0 0 1 7 0v3.500"),
    FIRM("M4 8h16v11.500H4zM9 8V5h6v3M4 13h16"),
    TICKET("M4 7h16v3.200a1.800 1.800 0 0 0 0 3.600V17H4v-3.200a1.800 1.800 0 0 0 0 -3.600zM14 7.500v9"),
    BIKE("M6 12.5a4 4 0 1 0 0 8a4 4 0 1 0 0 -8zM18 12.5a4 4 0 1 0 0 8a4 4 0 1 0 0 -8zM6 16.5L9.5 9h6L18 16.5M9.5 9l3.5 7.5H6M13 16.5L15.5 9M8 9h3M15.5 9L14.7 6H17"),
    CAR("M4 17v-4.500l2.200 -5.200a2 2 0 0 1 1.900 -1.300h7.800a2 2 0 0 1 1.900 1.300l2.200 5.200V17zM4.300 12h15.400M6.500 17v2.200M17.500 17v2.200M7.500 14.500h.1M16.500 14.500h.1"),
    WORKS("M5 20h14M9 20l3 -14 3 14M8.500 15h7M9.800 10.500h4.400"),
    WARN("M12 4l9 15.500H3zM12 10v4.500M12 17v.1"),
    WALK("M13 3.2a1.7 1.7 0 1 0 0 3.4a1.7 1.7 0 1 0 0 -3.4zM12.5 9L11 14l3.5 3 1 4.5M11 14l-1.5 4L7 21.5M12.5 9L9 10.5 7.8 13.5M12.5 9l2.3 3 2.7 .8"),
    BUS("M7 4h10a2.500 2.500 0 0 1 2.500 2.500V17h-15V6.500A2.500 2.500 0 0 1 7 4zM4.500 11.500h15M7.500 17v2.500M16.500 17v2.500M8 14.300h.1M16 14.300h.1"),
    TRAM("M8 5h8a2.500 2.500 0 0 1 2.500 2.500v7a2.500 2.500 0 0 1 -2.500 2.500h-8a2.500 2.500 0 0 1 -2.500 -2.500v-7a2.500 2.500 0 0 1 2.500 -2.500zM5.500 11h13M9 2.500h6M12 2.500v2.500M8.500 17l-2 3.500M15.500 17l2 3.500"),
    FERRY("M3 14.500l9 -3 9 3 -2.500 4.500h-13zM6 13.500V8h12v5.500M12 8V4.500M3 21c2 0 2 -1.200 4 -1.200s2.500 1.200 5 1.200 3 -1.200 5 -1.200 2 1.200 4 1.200"),
    CLOCK("M12 3.500a8.500 8.500 0 1 0 0 17a8.500 8.500 0 1 0 0 -17zM12 7.500V12l3 2"),
    BACK("M14.500 6l-6 6 6 6"),
    NEXT("M9.500 6l6 6 -6 6"),
    ROUTE("M6 16a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0 -5zM18 3a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0 -5zM8.5 18.5H15a3.5 3.5 0 0 0 0 -7H9a3.5 3.5 0 0 1 0 -7h6.5"),
    SWAP("M8 4v15M4.5 15.5L8 19l3.5 -3.5M16 20V5M12.5 8.5L16 5l3.5 3.5"),
    SOUND("M4 9.5v5h3.5L12 18.5v-13L7.5 9.5zM15.5 9a4 4 0 0 1 0 6M18 6.5a8 8 0 0 1 0 11"),
    MUTE("M4 9.5v5h3.5L12 18.5v-13L7.5 9.5zM16 9.500l5 5M21 9.500l-5 5"),
    LEFT("M19 20v-6a4 4 0 0 0 -4 -4H5M10 5l-5 5 5 5"),
    RIGHT("M5 20v-6a4 4 0 0 1 4 -4h10M14 5l5 5 -5 5"),
    SLIGHT_LEFT("M14 21v-7L6.500 6.500M6.500 13V6.500H13"),
    SLIGHT_RIGHT("M10 21v-7l7.500 -7.500M17.500 13V6.500H11"),
    SHARP_LEFT("M17 21V5L7 15M7 8v7h7"),
    SHARP_RIGHT("M7 21V5l10 10M17 8v7h-7"),
    STRAIGHT("M12 20V5M6 11l6 -6 6 6"),
    AROUND("M7 20V9a5 5 0 0 1 10 0v7M13 12.500l4 4 4 -4"),
    ROUNDABOUT("M12 21v-5M12 6a5 5 0 1 0 0 10a5 5 0 1 0 0 -10zM16 7.500l4 -4M16 3.500h4v4"),
    FLAG("M6 21V4M6 5c4 -2.500 7 2 12 0v8c-5 2 -8 -2.500 -12 0"),
    DOWN("M12 4v11M6.5 10L12 15.5l5.5 -5.5M5 20h14"),
    PHONE("M6.500 3.500h3l1.500 4.500 -2 1.500a11 11 0 0 0 5.500 5.500l1.500 -2 4.500 1.500v3a2 2 0 0 1 -2.200 2A16 16 0 0 1 4.500 5.700a2 2 0 0 1 2 -2.200z"),
    GLOBE("M12 3.500a8.500 8.500 0 1 0 0 17a8.500 8.500 0 1 0 0 -17zM3.500 12h17M12 3.500c-5 5 -5 12 0 17M12 3.500c5 5 5 12 0 17"),
    INFO("M12 3.500a8.500 8.500 0 1 0 0 17a8.500 8.500 0 1 0 0 -17zM12 11v5.500M12 7.600v.1"),
    CLOSE("M6 6l12 12M18 6L6 18"),
    MIC("M12 3.500a3 3 0 0 1 3 3v5a3 3 0 0 1 -6 0v-5a3 3 0 0 1 3 -3zM6 11a6 6 0 0 0 12 0M12 17v3.500M9 20.500h6"),
    PLUS("M12 5v14M5 12h14"),
    MINUS("M5 12h14"),
    TRASH("M5 7h14M9.5 7V4.500h5V7M7 7l1 13h8l1 -13")
}

@Composable
fun Icon(glyph: Glyph, size: Dp = 22.dp, tint: Color = LocalContentColor.current, width: Float = 1.8f) {
    val path = remember(glyph) { PathParser().parsePathString(glyph.path).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun RoundButton(glyph: Glyph, label: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.size(52.dp, 44.dp).then(liquidPress(source)).field()
        .clickable(source, null, role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) { Icon(glyph, 20.dp) }
}

@Composable
fun ProgressBar(share: Float) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .16f)
    val fill = accent
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        if (share > 0f) drawRoundRect(fill, size = Size((size.width * share).coerceAtLeast(size.height), size.height), cornerRadius = round)
    }
}

/** Formulier of vraag als glazen venster, met de knoppen altijd in beeld. */
@Composable
fun LiquidModal(title: String, onDismiss: () -> Unit, confirm: String? = null, onConfirm: () -> Unit = {}, enabled: Boolean = true,
                dismiss: String = "Annuleren", error: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val dark = isDark
    val shape = RoundedCornerShape(34.dp)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(.41f, 386f, .0005f)) }
    val scrim = Color.Black.copy(alpha = if (dark) .32f else .20f)
    Box(Modifier.fillMaxSize().background(scrim), contentAlignment = Alignment.Center) {
        val close = rememberUpdatedState(onDismiss)
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close.value() } })
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().graphicsLayer {
                val p = enter.value
                alpha = p.coerceIn(0f, 1f); scaleX = .90f + .10f * p; scaleY = .94f + .06f * p; translationY = (1f - p) * 28.dp.toPx()
            }.clip(shape).glass(34.dp, Material.MODAL).border(1.5.dp, rim(false), shape)
                .semantics { paneTitle = title }.pointerInput(Unit) { detectTapGestures {} }.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                    if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FormButton(dismiss, Modifier.weight(1f)) { onDismiss() }
                        if (confirm != null) FormButton(confirm, Modifier.weight(1f), primary = true, enabled = enabled, onClick = onConfirm)
                    }
                }
            }
        }
    }
}

/**
 * Paneel onderaan, zonder sluier: de kaart erboven blijft zichtbaar en bedienbaar, zodat je meteen ziet wat een keuze doet.
 * Hoogstens twee derde van het scherm; de rest scrolt.
 */
@Composable
fun LiquidSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(34.dp)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(.72f, 386f, .0005f)) }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = maxHeight * .66f).graphicsLayer {
            val p = enter.value
            alpha = p.coerceIn(0f, 1f); translationY = (1f - p) * 60.dp.toPx()
        }.clip(shape).glass(34.dp, Material.MODAL).border(1.5.dp, rim(false), shape)
            .semantics { paneTitle = title }.pointerInput(Unit) { detectTapGestures {} }.padding(start = 20.dp, end = 20.dp, top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    FormButton("Klaar", primary = true) { onDismiss() }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
            }
        }
    }
}

@Composable
fun ConfirmModal(title: String, text: String, action: String, onDismiss: () -> Unit, cancel: String = "Annuleren", onConfirm: () -> Unit) {
    LiquidModal(title, onDismiss, action, { onDismiss(); onConfirm() }, dismiss = cancel) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
