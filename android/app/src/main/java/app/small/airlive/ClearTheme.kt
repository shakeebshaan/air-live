package app.small.airlive

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 4.0 CLEAR: design/clear DESIGN.md section 1 in Compose: the colours of both themes, Inter's type scale, spacing,
 * shapes, motion and the words-and-formats rules of section 2. Every screen draws only from here.
 */
@Immutable
data class AirColors(
    val dark: Boolean,
    val bg: Color, val surface: Color, val surface2: Color, val scrim: Color,
    val text: Color, val text2: Color,
    val accent: Color, val onAccent: Color, val accentC: Color, val onAccentC: Color,
    val outline: Color, val divider: Color, val grid: Color, val usualBand: Color,
    val good: Color, val goodC: Color, val watch: Color, val watchC: Color, val low: Color, val lowC: Color,
    /** Heart zones 1 (warm-up) to 5 (max): more effort, more contrast. */
    val z: List<Color>,
    val deep: Color, val core: Color, val rem: Color, val awake: Color,
    val series: Color, val seriesPrev: Color, val live: Color,
)

private fun c(hex: Long) = Color(0xFF000000 or hex)

val LightAir = AirColors(
    dark = false,
    bg = c(0xF2F4F7), surface = c(0xFFFFFF), surface2 = c(0xE9EDF2), scrim = c(0x12151A),
    text = c(0x12151A), text2 = c(0x4A5362),
    accent = c(0x1F5AD1), onAccent = c(0xFFFFFF), accentC = c(0xE4ECFC), onAccentC = c(0x173F96),
    outline = c(0x7C8593), divider = c(0xDCE0E6), grid = c(0xD3D8DF), usualBand = c(0xE6EAF0),
    good = c(0x00775A), goodC = c(0xE1F3EC), watch = c(0x9A5700), watchC = c(0xFBEFD9), low = c(0xBF3B0C), lowC = c(0xFBE6DE),
    z = listOf(c(0xB56B33), c(0xC25A2E), c(0xB23A2A), c(0x8F2230), c(0x5E1630)),
    deep = c(0x2E2F8F), core = c(0x4F6BD8), rem = c(0x2F86BF), awake = c(0xA86500),
    series = c(0x1F5AD1), seriesPrev = c(0x5B6575), live = c(0xC4302B),
)

val DarkAir = AirColors(
    dark = true,
    bg = c(0x0D0F12), surface = c(0x171A1F), surface2 = c(0x21252C), scrim = c(0x000000),
    text = c(0xF1F3F6), text2 = c(0xB7BFCB),
    accent = c(0x8DB3FF), onAccent = c(0x0B1A3A), accentC = c(0x1C2B4B), onAccentC = c(0xC9DAFF),
    outline = c(0x7D8696), divider = c(0x2A2F37), grid = c(0x2E333B), usualBand = c(0x242A33),
    good = c(0x4FD1A5), goodC = c(0x123629), watch = c(0xF5B54A), watchC = c(0x3A2B10), low = c(0xFF8F6B), lowC = c(0x40201A),
    z = listOf(c(0x9C6A44), c(0xC77A4F), c(0xE8875F), c(0xFF9E86), c(0xFFC2B3)),
    deep = c(0x9AA2FF), core = c(0x6E86E8), rem = c(0x6CC3F0), awake = c(0xF0A93C),
    series = c(0x8DB3FF), seriesPrev = c(0xA2ABB8), live = c(0xFF6B63),
)

/**
 * 4.13 V12 sunlight mode: LightAir for reading outdoors: near-white grounds, black text, text2 at 7:1 or more on every
 * ground, accent and status colours darkened to 4.5:1 or more, outlines and dividers stronger, zones and sleep stages
 * darker but as far apart as in LightAir (LookTest checks every pair). It beats the dark theme and the skins while on.
 */
val SunAir = LightAir.copy(
    bg = c(0xF3F4F6), surface = c(0xFFFFFF), surface2 = c(0xE4E7EC),
    text = c(0x000000), text2 = c(0x2B323C),
    accent = c(0x0B3FA8), onAccent = c(0xFFFFFF), accentC = c(0xD3DFF8), onAccentC = c(0x082766),
    outline = c(0x404752), divider = c(0x8E96A2), grid = c(0x9EA6B1), usualBand = c(0xD9DFE8),
    good = c(0x005A41), goodC = c(0xD2EEE2), watch = c(0x6B3B00), watchC = c(0xF7E3C2), low = c(0x962805), lowC = c(0xF8DACE),
    z = listOf(c(0x9C5A1E), c(0xA8431A), c(0x8E271B), c(0x721425), c(0x480C24)),
    deep = c(0x1E1F6E), core = c(0x3048B0), rem = c(0x0A6A8A), awake = c(0x7E4A00),
    series = c(0x0B3FA8), seriesPrev = c(0x3A4452), live = c(0xA41F1B),
)

/**
 * 4.2 G20 skins inside CLEAR (PRO LOOK: a skin may change emphasis, never the fonts or the palette): each skin gives the
 * accent role (buttons, links, selected chips, the chart line) to another of CLEAR's own colours and keeps every ground,
 * text, zone, sleep stage and status colour as it is. Neon = CLEAR's green (good), Blood = CLEAR's live red, Ice =
 * CLEAR's REM blue in dark and its navy in light; Black saver = the dark theme on pure black grounds (OLED). Contrast is
 * checked in ShowTest. G15 Sky only chooses light or dark ([sky] is kept for the theme's callers; no tint).
 */
fun airColors(dark: Boolean, skin: Skin = Skin.CLEAR, @Suppress("UNUSED_PARAMETER") sky: SkyPhase? = null, sun: Boolean = false): AirColors {
    if (sun) return SunAir // 4.13 V12: sunlight beats the dark theme and the skins
    val b = if (dark) DarkAir else LightAir
    return when (skin) {
        Skin.CLEAR -> b
        Skin.NEON -> b.copy(accent = b.good, onAccent = if (dark) b.bg else b.onAccent, accentC = b.goodC, onAccentC = b.text, series = b.good)
        Skin.BLOOD -> b.copy(accent = b.live, onAccent = if (dark) b.bg else b.onAccent, accentC = b.lowC, onAccentC = b.text, series = b.live)
        Skin.ICE -> if (dark) b.copy(accent = b.rem, onAccent = b.bg, series = b.rem)
            else b.copy(accent = b.onAccentC, series = b.onAccentC)
        Skin.BLACK -> DarkAir.copy(
            bg = c(0x000000), surface = c(0x0A0B0D), surface2 = c(0x16181C), divider = c(0x1E2126), grid = c(0x24272D), usualBand = c(0x15181D),
        )
    }
}

val LocalAir = staticCompositionLocalOf { LightAir }

/** The current theme's colours. */
val air: AirColors
    @Composable @ReadOnlyComposable get() = LocalAir.current

// ---------------------------------------------------------------- type (DESIGN.md 1.3)

object Inter {
    val text = FontFamily(
        Font(R.font.inter_regular, FontWeight.Normal),
        Font(R.font.inter_medium, FontWeight.Medium),
        Font(R.font.inter_semibold, FontWeight.SemiBold),
    )
    val display = FontFamily(Font(R.font.inter_display_semibold, FontWeight.SemiBold))
}

/** CLEAR's type tokens. Numbers use tabular figures; text uses the distinct l / I forms; letter spacing 0 everywhere. */
internal object ClearType {
    private const val NUM = "tnum"
    private const val TXT = "cv05, cv08"
    private fun t(size: Int, line: Int, w: FontWeight, display: Boolean = false, feat: String = TXT) =
        TextStyle(fontFamily = if (display) Inter.display else Inter.text, fontWeight = w, fontSize = size.sp, lineHeight = line.sp,
            letterSpacing = 0.sp, fontFeatureSettings = feat)

    val hero = t(88, 96, FontWeight.SemiBold, true, NUM)
    val numXL = t(48, 56, FontWeight.SemiBold, true, NUM)
    val numL = t(36, 44, FontWeight.SemiBold, true, NUM)
    val headline = t(26, 32, FontWeight.SemiBold)
    val titleL = t(22, 28, FontWeight.SemiBold)
    val titleM = t(20, 26, FontWeight.SemiBold)
    val titleS = t(18, 24, FontWeight.SemiBold)
    val unit = t(18, 24, FontWeight.Medium, feat = NUM)
    val body = t(16, 24, FontWeight.Normal)
    // C-8 (critic round 1): no tnum in the text styles: Inter's tabular hyphen is a wide glyph, so "10-second" or "Wi-Fi"
    // showed a gap on both sides of the hyphen. Live numbers use [num] / [unit]; [T] keeps hyphens narrow in those too.
    val bodyStrong = t(16, 24, FontWeight.Medium)
    val secondary = t(14, 20, FontWeight.Normal)
    val label = t(14, 20, FontWeight.Medium)
    val nav = t(13, 16, FontWeight.Medium)
    /** Numbers inside body text (values in rows, tables). */
    val num = t(16, 24, FontWeight.Medium, feat = NUM)
}

/**
 * The type tokens every screen reads: CLEAR's (Inter) or, while the look is REDLINE (5.0, [LookNow]), REDLINE's (Saira,
 * RedlineTheme.kt). The look is fixed for a whole composition (the app's root keys on it), so the ~260 screens restyle
 * with no edits of their own.
 */
object AirType {
    private val r: Boolean get() = LookNow.redline
    val hero: TextStyle get() = if (r) RlType.hero else ClearType.hero
    val numXL: TextStyle get() = if (r) RlType.numXL else ClearType.numXL
    val numL: TextStyle get() = if (r) RlType.numL else ClearType.numL
    val headline: TextStyle get() = if (r) RlType.headline else ClearType.headline
    val titleL: TextStyle get() = if (r) RlType.titleL else ClearType.titleL
    val titleM: TextStyle get() = if (r) RlType.titleM else ClearType.titleM
    val titleS: TextStyle get() = if (r) RlType.titleS else ClearType.titleS
    val unit: TextStyle get() = if (r) RlType.unit else ClearType.unit
    val body: TextStyle get() = if (r) RlType.body else ClearType.body
    val bodyStrong: TextStyle get() = if (r) RlType.bodyStrong else ClearType.bodyStrong
    val secondary: TextStyle get() = if (r) RlType.secondary else ClearType.secondary
    val label: TextStyle get() = if (r) RlType.label else ClearType.label
    val nav: TextStyle get() = if (r) RlType.nav else ClearType.nav
    /** Numbers inside body text (values in rows, tables). */
    val num: TextStyle get() = if (r) RlType.num else ClearType.num
}

// ---------------------------------------------------------------- spacing, shapes, motion (DESIGN.md 1.4 - 1.6)

object Space {
    val s1 = 4.dp; val s2 = 8.dp; val s3 = 12.dp; val s4 = 16.dp; val s5 = 20.dp; val s6 = 24.dp; val s8 = 32.dp; val s10 = 40.dp; val s12 = 48.dp
    /** Screen side margin (compact). */
    val side = 16.dp
    val cardGap = 12.dp
    val target = 48.dp
    /** 6.0 row 5: the room under the last card of every scrolling page (a tab or a deeper page), clear of the tab bar. */
    val endPad = 48.dp
}

/** Shapes: CLEAR's rounded ones, or REDLINE's cut corners and slanted plates (5.0) while that look is on. */
object Radius {
    private val csm = RoundedCornerShape(8.dp)
    private val cmd = RoundedCornerShape(12.dp)
    private val ccard = RoundedCornerShape(16.dp)
    private val csheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    private val cfull = RoundedCornerShape(percent = 50)
    val sm: Shape get() = if (LookNow.redline) RlShape.sm else csm
    val md: Shape get() = if (LookNow.redline) RlShape.md else cmd
    val card: Shape get() = if (LookNow.redline) RlShape.card else ccard
    val sheet: Shape get() = if (LookNow.redline) RlShape.sheet else csheet
    val full: Shape get() = if (LookNow.redline) RlShape.lean else cfull
}

object Motion {
    val standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val decelerate = CubicBezierEasing(0f, 0f, 0f, 1f)
    val accelerate = CubicBezierEasing(0.3f, 0f, 1f, 1f)
    const val SHORT = 150
    const val MEDIUM = 200
    const val LONG = 250
    const val SCREEN = 300
    const val COUNT = 300
}

/**
 * DESIGN.md 1.1: Material 3 roles from the tokens; the rest are in [AirColors]. No dynamic colour. 5.0: [look] picks the
 * look (CLEAR by default, so every render that does not name one stays as it was; the app's root passes the stored one).
 * REDLINE is dark only and ignores the skins; sunlight mode beats every look (CLEAR's sunlight colours and type).
 */
@Composable
fun AirTheme(dark: Boolean, skin: Skin = Skin.CLEAR, sky: SkyPhase? = null, sun: Boolean = false, look: AirLook = AirLook.CLEAR, content: @Composable () -> Unit) {
    // 6.0 P-51: sunlight mode no longer switches to CLEAR: REDLINE draws in its high-contrast colours (Rl.sun, RedlineSunAir)
    val eff = look
    LookNow.look = eff
    Rl.sun = sun && eff == AirLook.REDLINE
    val c = if (eff == AirLook.REDLINE) (if (sun) RedlineSunAir else RedlineAir) else airColors(dark || skin == Skin.BLACK, skin, sky, sun)
    val scheme = if (c.dark) darkColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentC, onPrimaryContainer = c.onAccentC,
        secondaryContainer = c.accentC, onSecondaryContainer = c.onAccentC,
        background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.surface2,
        onSurfaceVariant = c.text2, surfaceContainer = c.surface, surfaceContainerLow = c.surface, surfaceContainerHigh = c.surface2,
        surfaceContainerHighest = c.surface2, outline = c.outline, outlineVariant = c.divider, error = c.low, errorContainer = c.lowC,
        scrim = c.scrim,
    ) else lightColorScheme(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentC, onPrimaryContainer = c.onAccentC,
        secondaryContainer = c.accentC, onSecondaryContainer = c.onAccentC,
        background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.surface2,
        onSurfaceVariant = c.text2, surfaceContainer = c.surface, surfaceContainerLow = c.surface, surfaceContainerHigh = c.surface2,
        surfaceContainerHighest = c.surface2, outline = c.outline, outlineVariant = c.divider, error = c.low, errorContainer = c.lowC,
        scrim = c.scrim,
    )
    val type = Typography(
        displayLarge = AirType.hero, displayMedium = AirType.numXL, displaySmall = AirType.numL,
        headlineMedium = AirType.headline, titleLarge = AirType.titleL, titleMedium = AirType.titleM, titleSmall = AirType.titleS,
        bodyLarge = AirType.body, bodyMedium = AirType.secondary, bodySmall = AirType.secondary,
        labelLarge = AirType.bodyStrong, labelMedium = AirType.label, labelSmall = AirType.nav,
    )
    val shapes = if (eff == AirLook.REDLINE) Shapes(small = RlShape.sm, medium = RlShape.md, large = RlShape.card, extraLarge = RlShape.sheet)
        else Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(28.dp))
    MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes) {
        CompositionLocalProvider(LocalAir provides c, content = content)
    }
}

// ---------------------------------------------------------------- words and formats (DESIGN.md 2): the same everywhere

object Fmt {
    private const val MINUS = '−'
    private const val THIN = '\u202F' // round 6 C-149: narrow no-break space, so "38 %" never breaks
    private const val DASH = '–'

    /** 47 min, 6 h 27 m, 8 h (P-13: a whole hour has no "0 m"): no-break spaces, so a duration never splits over two lines at large text. */
    fun dur(min: Int): String = when {
        abs(min) < 60 -> "$min\u00A0min"
        min % 60 == 0 -> "${min / 60}\u00A0h"
        else -> "${min / 60}\u00A0h\u00A0${abs(min % 60)}\u00A0m"
    }
    fun durS(sec: Long): String = dur((sec / 60).toInt())
    /** 06:18. */
    fun clock(t: LocalTime): String = String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    fun clock(minOfDay: Int): String = String.format(Locale.US, "%02d:%02d", (minOfDay / 60) % 24, minOfDay % 60)
    /** Mon 16 Nov (+ year when not this year). */
    fun date(d: LocalDate, today: LocalDate = LocalDate.now()): String {
        val s = "${d.dayOfWeek.getDisplayName(DateStyle.SHORT, Locale.UK)} ${d.dayOfMonth} ${d.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3)}"
        return if (d.year == today.year) s else "$s ${d.year}"
    }
    /** 16 Nov (axis labels). */
    fun dayMonth(d: LocalDate): String = "${d.dayOfMonth} ${d.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3)}"
    fun weekday(d: LocalDate): String = d.dayOfWeek.getDisplayName(DateStyle.SHORT, Locale.UK)
    /** 9,284. */
    fun count(n: Number): String = String.format(Locale.US, "%,d", n.toDouble().roundToInt())
    fun bpm(n: Number): String = "${n.toDouble().roundToInt()} bpm"
    /** 6.9 km · 640 m. */
    fun dist(m: Double): String = if (m < 1000) "${m.roundToInt()} m" else String.format(Locale.US, "%.1f km", m / 1000)
    /** 6:50 /km. */
    fun pace(secPerKm: Double): String = secPerKm.roundToInt().let { String.format(Locale.US, "%d:%02d /km", it / 60, it % 60) }
    fun kcal(n: Number): String = "${count(n)} kcal"
    fun kg(v: Double): String = String.format(Locale.US, "%.1f kg", v)
    /** 61 % (thin space). */
    fun pct(v: Number): String = "${v.toDouble().roundToInt()}$THIN%"
    /** 4.6 (BACKLOG 8b): a share of a whole in percent; above 0 but rounding to 0 reads "<1 %", never "0 %". */
    fun share(pctOfWhole: Double): String = if (pctOfWhole > 0 && pctOfWhole.roundToInt() == 0) "<1$THIN%" else pct(pctOfWhole)
    /** 55–61 (en dash, no spaces). */
    fun range(lo: Number, hi: Number, dec: Int = 0): String = "${num(lo.toDouble(), dec)}$DASH${num(hi.toDouble(), dec)}"
    /** A plain number with [dec] decimals and a real minus sign. */
    fun num(v: Double, dec: Int = 0): String {
        val s = if (dec == 0) String.format(Locale.US, "%,d", v.roundToInt()) else String.format(Locale.US, "%,.${dec}f", v)
        // 5.2 row 16a: a value that rounds to zero never carries a sign ("skin −0.0 °C" on their phone, 15 Dec)
        if (s.startsWith('-') && s.all { it == '-' || it == '0' || it == '.' || it == ',' }) return s.substring(1)
        return s.replace('-', MINUS)
    }
    /** +3 bpm · −0.2 kg (real minus sign, a plus on gains). */
    fun change(v: Double, dec: Int = 0, unit: String = ""): String {
        // round first, so a change too small to show reads "0.0", never "+0.0" or "−0.0" (4.7)
        val p = Math.pow(10.0, dec.toDouble())
        val r = if (dec == 0) v.roundToInt().toDouble() else Math.round(v * p) / p
        val s = when {
            r > 0 -> "+" + num(r, dec)
            r < 0 -> MINUS + num(-r, dec)
            else -> num(0.0, dec)
        }
        return if (unit.isEmpty()) s else "$s $unit"
    }

    /**
     * The vs-usual line: "4 above your usual (74–84)" or "normal for you (55–61)". 5.2 row 16 (C-48 a): the value and
     * the band are compared as written ([dec] decimals, YourUsual.side), so a gap that rounds to 0 is "normal for you".
     */
    fun vsUsual(v: Double, lo: Double, hi: Double, unit: String = "", dec: Int = 0): String {
        val u = if (unit.isEmpty()) "" else " $unit"
        val band = range(lo, hi, dec)
        val st = YourUsual.step(dec)
        val g = YourUsual.gap(v, lo, hi, st)
        return when (YourUsual.side(v, lo, hi, st)) {
            1 -> "${num(g, dec)}$u above your usual ($band)"
            -1 -> "${num(g, dec)}$u below your usual ($band)"
            else -> "normal for you ($band)"
        }
    }
}

/** Status tones (DESIGN.md 4.5): each has a colour pair, an icon shape and always a word. */
enum class Tone { GOOD, WATCH, LOW, NEUTRAL }

/**
 * The tone of a value against its usual band, for a number where [up] says which way is better (null = neither).
 * [step]: what the screen rounds the value and band to (5.2 row 16, C-48 a: compared as shown, YourUsual.side); 0 = raw.
 */
fun toneOf(v: Double, lo: Double, hi: Double, up: Boolean?, step: Double = 0.0): Tone {
    val side = YourUsual.side(v, lo, hi, step)
    return when {
        side == 0 -> Tone.GOOD
        up == null -> Tone.NEUTRAL
        (side > 0) == up -> Tone.GOOD
        else -> Tone.WATCH
    }
}

/** The pill word for a value against its usual band: Normal, Good (better than usual), Watch, or Higher / Lower ([step] as [toneOf]). */
fun toneWord(v: Double, lo: Double, hi: Double, up: Boolean?, step: Double = 0.0): String {
    val side = YourUsual.side(v, lo, hi, step)
    return when {
        side == 0 -> "Normal"
        up == null -> if (side > 0) "Higher" else "Lower"
        (side > 0) == up -> "Good"
        else -> "Watch"
    }
}
