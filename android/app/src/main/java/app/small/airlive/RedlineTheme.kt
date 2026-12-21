package app.small.airlive

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/*
 * Air Live 5.0 REDLINE (design/redline, option B; design/styles/KIT.md sections 1-3 and 4.2): "your body is a
 * Le Mans race car; the heart is its rev counter". Carbon black ground, asphalt panels, bone-white leaning numerals,
 * hazard yellow for gaps to a target, red for the redline. This file holds the look switch and REDLINE's tokens; the
 * CLEAR tokens stay in ClearTheme.kt, and AirType / Radius hand out whichever look is on (LookNow).
 */

/** The app's two looks. REDLINE is the app's one look since 6.0 (P-51); CLEAR stays for the renders and Show screens only. */
enum class AirLook(val label: String, val line: String) {
    REDLINE("Redline", "Race telemetry: carbon black, giant numbers, yellow gaps to your targets. Dark only."),
    CLEAR("Clear", "Plain cards and type, light or dark, with skins and sunlight mode.");

    companion object {
        /** A stored name; anything else (an older settings line) = the default, REDLINE. */
        fun of(name: String?): AirLook = entries.firstOrNull { it.name == name } ?: REDLINE
    }
}

/**
 * The look the type and shape tokens read. [AirTheme] sets it before its content composes and the activity's root keys
 * its whole tree on it, so a change restyles every screen at once (nothing is kept from the other look). Renders call
 * [AirTheme] with their own look, so a CLEAR render never sees REDLINE's type.
 */
object LookNow {
    @Volatile var look: AirLook = AirLook.CLEAR
    val redline: Boolean get() = look == AirLook.REDLINE
}

/** KIT 1.1 REDLINE palette (exact sRGB) and the shades the kit mixes from bone into carbon. */
object Rl {
    /**
     * 6.0 P-51: sunlight mode (On, or Automatic in bright light) draws the REDLINE pages in high-contrast colours: a pure
     * black ground, white words, greys and lines lifted towards white. Set by [AirTheme]; the activity's tree is keyed on
     * it, so every token is read afresh on a change. It never switches to the 5.x CLEAR pages.
     */
    @Volatile var sun: Boolean = false
    private val CARBON_N = Color(0xFF0B0B0C); private val CARBON_S = Color(0xFF000000)
    private val ASPHALT_N = Color(0xFF2A2B2E); private val ASPHALT_S = Color(0xFF26272A)
    private val PANEL2_N = Color(0xFF1C1D1F); private val PANEL2_S = Color(0xFF151618)
    private val TRACE_N = Color(0xFF3A3B40); private val TRACE_S = Color(0xFF8E8F94)
    private val BONE_N = Color(0xFFEFE8DA); private val BONE_S = Color(0xFFFFFFFF)
    private val GREY_N = Color(0xFFADA89C); private val GREY_S = Color(0xFFE6E2D9)
    private val DIM_N = Color(0xFF6E6C68); private val DIM_S = Color(0xFFB8B4AB)
    private val DIM2_N = Color(0xFF8C887F); private val DIM2_S = Color(0xFFD2CEC5)
    private val RED_TEXT_N = Color(0xFFFF6B4F); private val RED_TEXT_S = Color(0xFFFF9C87)
    val CARBON: Color get() = if (sun) CARBON_S else CARBON_N
    val ASPHALT: Color get() = if (sun) ASPHALT_S else ASPHALT_N
    val PANEL2: Color get() = if (sun) PANEL2_S else PANEL2_N
    val TRACE: Color get() = if (sun) TRACE_S else TRACE_N
    val RED = Color(0xFFE8200C)
    val YELLOW = Color(0xFFFFD100)
    val BONE: Color get() = if (sun) BONE_S else BONE_N
    /** Labels and "how" lines: the kit's GREY lifted a step so it holds 4.5:1 on asphalt and on panel 2 (RedlineLookTest). */
    val GREY: Color get() = if (sun) GREY_S else GREY_N
    val DIM: Color get() = if (sun) DIM_S else DIM_N
    /** Outlines and zone 1: DIM lifted to 3:1 on asphalt. */
    val DIM2: Color get() = if (sun) DIM2_S else DIM2_N
    /**
     * Round 5 C-110: a missed day's bar beside a met one (BONE). In sunlight BONE is white and DIM2 a light grey (1.57:1);
     * this mid grey is 4.6:1 against white and 4.5:1 against the black ground, so met and missed part in the sun too. The
     * night tone is a shade under DIM2 (3.2:1 against BONE, was 2.9:1), so the 3:1 floor for chart marks holds in both.
     */
    private val MISS_S = Color(0xFF777471)
    private val MISS_N = Color(0xFF85817A)
    val MISS: Color get() = if (sun) MISS_S else MISS_N
    /** Shift lights and segments, off and "flash" (KIT 4.2). */
    val OFF_A = Color(0xFF3A3936); val OFF_B = Color(0xFF4D420C); val OFF_C = Color(0xFF4F140C)
    val FL_A = Color(0xFF6E6C68); val FL_B = Color(0xFF7A690F); val FL_C = Color(0xFF7E1C10)
    /** Words in red: the redline red lifted until body text reads (4.5:1) on asphalt; graphics keep [RED]. */
    val RED_TEXT: Color get() = if (sun) RED_TEXT_S else RED_TEXT_N
    /** A red plate that carries words (the engaged tab): [RED] a step darker so bone words on it read (4.5:1). */
    val RED_PLATE = Color(0xFFC41B0B)
    /** An empty battery segment on the yellow sunstrip: YELLOW dimmed about a fifth towards CARBON (the off state, never an outline). */
    val BATT_OFF = Color(0xFFC9A503)
    /** Zone 4 (round 6 P-103: one zone palette, so zone 4 is this amber on every page, the strip and bars alike). */
    val AMBER = Color(0xFFFF9A1F)
    /**
     * Round 6 C-150: zone 2 in sunlight. Bone is white there and zone 1's grey and zone 3's yellow sat 1.6:1 and 1.07:1
     * from it; this mid grey parts from both at 3:1 (3.1 and 3.3) and reads 3:1 on the sunlight cards.
     */
    val Z2_SUN = Color(0xFF717171)

    /** Round 6 P-103: the one zone palette (zone 1..5): the Zones bars, the heart graph, HEART's strip and Live heart. */
    fun zone(z: Int): Color = when (z) { 1 -> DIM2; 2 -> if (sun) Z2_SUN else BONE; 3 -> YELLOW; 4 -> AMBER; 5 -> RED; else -> ASPHALT }
    /** The twill bands and the panel speck (KIT 1.2). */
    val TWILL = Color(0xFF131315)
    val SPECK_A = Color(0xFF3A3B3F); val SPECK_B = Color(0xFF1D1E20)
}

/**
 * The REDLINE colour roles (every AirColors role filled, so every screen restyles with no edits of its own): carbon ground,
 * asphalt cards, panel 2 under them, bone text, grey labels, yellow accent (targets, links, chosen chips), red live,
 * the zone livery (zone 1 dim, 2 bone, 3 yellow, 4 amber, 5 red: one zone palette on every page, round 6 P-103). Sleep stages keep the dark
 * theme's colours (the kit has none of its own). Contrast is checked in RedlineLookTest.
 */
val RedlineAir = AirColors(
    dark = true,
    bg = Rl.CARBON, surface = Rl.ASPHALT, surface2 = Rl.PANEL2, scrim = Color(0xFF000000),
    text = Rl.BONE, text2 = Rl.GREY,
    accent = Rl.YELLOW, onAccent = Rl.CARBON, accentC = Color(0xFF3D350A), onAccentC = Rl.YELLOW,
    outline = Rl.DIM2, divider = Rl.TRACE, grid = Color(0xFF34353A), usualBand = Rl.TRACE,
    good = Rl.BONE, goodC = Color(0xFF34322D), watch = Rl.YELLOW, watchC = Color(0xFF3A3208), low = Rl.RED_TEXT, lowC = Color(0xFF3F150E),
    z = listOf(Rl.DIM2, Rl.BONE, Rl.YELLOW, Rl.AMBER, Rl.RED),
    deep = Color(0xFF9AA2FF), core = Color(0xFF6E86E8), rem = Color(0xFF6CC3F0), awake = Color(0xFFF0A93C),
    series = Rl.BONE, seriesPrev = Rl.GREY, live = Rl.RED,
)

/** 6.0 P-51: the REDLINE roles in sunlight mode (high contrast; the same roles, words and lines lifted towards white). */
val RedlineSunAir = RedlineAir.copy(
    bg = Color(0xFF000000), surface = Color(0xFF26272A), surface2 = Color(0xFF151618),
    text = Color(0xFFFFFFFF), text2 = Color(0xFFE6E2D9), onAccent = Color(0xFF000000),
    outline = Color(0xFFD2CEC5), divider = Color(0xFF8E8F94), grid = Color(0xFF6A6B70), usualBand = Color(0xFF55565B),
    good = Color(0xFFFFFFFF), low = Color(0xFFFF9C87),
    z = listOf(Color(0xFFD2CEC5), Rl.Z2_SUN, Rl.YELLOW, Rl.AMBER, Rl.RED), // round 6 C-150: zone 2 parts from 1 and 3 in the sun
    series = Color(0xFFFFFFFF), seriesPrev = Color(0xFFE6E2D9),
)

/**
 * KIT 1.3 REDLINE type, bundled (SIL OFL 1.1, licences on Privacy and licences): Saira at normal width for body text,
 * Saira condensed (wdth 75, bold) for labels and titles in capitals, Saira Italic heavy for every number, Saira Stencil One
 * for page and section titles. Each role is its own family, so [Caps.on] can tell the capital roles by identity.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
object Saira {
    private fun v(w: Int, wd: Float) = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(wd))

    /** Body text: normal width. */
    val text = FontFamily(
        Font(R.font.saira_vf, FontWeight.Normal, variationSettings = v(400, 100f)),
        Font(R.font.saira_vf, FontWeight.Medium, variationSettings = v(500, 100f)),
        Font(R.font.saira_vf, FontWeight.SemiBold, variationSettings = v(600, 100f)),
        Font(R.font.saira_vf, FontWeight.Bold, variationSettings = v(700, 100f)),
    )
    /** Labels and small titles (capitals): condensed bold. */
    val cond = FontFamily(
        Font(R.font.saira_vf, FontWeight.Medium, variationSettings = v(600, 75f)),
        Font(R.font.saira_vf, FontWeight.SemiBold, variationSettings = v(700, 75f)),
        Font(R.font.saira_vf, FontWeight.Bold, variationSettings = v(700, 75f)),
    )
    /** Units (the one lower-case role): the same cut as [cond], a family of its own so it is never set in capitals. */
    val unit = FontFamily(
        Font(R.font.saira_vf, FontWeight.Medium, variationSettings = v(600, 75f)),
        Font(R.font.saira_vf, FontWeight.SemiBold, variationSettings = v(700, 75f)),
    )
    /** Numbers: Saira Italic heavy, mid width (tiles, rows, deltas). */
    val num = FontFamily(
        Font(R.font.saira_italic_vf, FontWeight.Bold, variationSettings = v(800, 62.5f)),
        Font(R.font.saira_italic_vf, FontWeight.Black, variationSettings = v(900, 62.5f)),
        Font(R.font.saira_italic_vf, FontWeight.SemiBold, variationSettings = v(800, 62.5f)),
        Font(R.font.saira_italic_vf, FontWeight.Medium, variationSettings = v(800, 62.5f)),
        Font(R.font.saira_italic_vf, FontWeight.Normal, variationSettings = v(800, 62.5f)),
    )
    /** Giant numerals: Saira Italic 900 at width 50 (the rev counter, the steps). */
    val hero = FontFamily(Font(R.font.saira_italic_vf, FontWeight.Black, variationSettings = v(900, 50f)))
    /** Zone words and other big words: Saira Italic 900 at width 75. */
    val word = FontFamily(Font(R.font.saira_italic_vf, FontWeight.Black, variationSettings = v(900, 75f)))
    /** Page and section titles (capitals). */
    val stencil = FontFamily(Font(R.font.saira_stencil_one, FontWeight.Normal))
}

/** REDLINE sets labels and titles in capitals (KIT 1.3: "everything is capitals except units"). */
object Caps {
    fun on(style: androidx.compose.ui.text.TextStyle): Boolean {
        val f = style.fontFamily ?: return false
        return f === Saira.cond || f === Saira.stencil
    }

    /** Units the app writes after a number; they keep their own case in capitals ("5.9 km", "149 bpm", "6:23 /km"). */
    private val UNITS = setOf(
        "km", "m", "mi", "bpm", "kcal", "cal", "min", "h", "s", "ms", "kg", "g", "cm", "mm", "°c", "/km", "/min", "/mi",
        "ml/kg/min", "x", "×",
    )

    /** A number with its unit joined on: "6h", "30m", "7h05", "1h22m", "12km". */
    private val JOINED = Regex("""[−+±]?\d[\d.,:]*(h\d{0,2}m?|m|s|min|km|mi|ms|kg|g)""")

    /**
     * [t] in capitals, except a unit right after a number or joined to it ("6h 30m") ("SUN 6 DEC", but "5.9 km", "134–146 bpm"). Spaces of any
     * kind (the no-break ones in durations, the thin one before %) split the words.
     */
    fun up(t: String): String {
        val sb = StringBuilder(t.length)
        var i = 0
        var afterNum = false
        while (i < t.length) {
            if (t[i].isWhitespace()) { sb.append(t[i]); i++; continue }
            var j = i
            while (j < t.length && !t[j].isWhitespace()) j++
            val tok = t.substring(i, j)
            val core = tok.trimEnd(',', '.', ';', ':', ')', '·').lowercase(java.util.Locale.UK)
            if ((afterNum && core in UNITS) || JOINED.matches(core)) sb.append(tok) else sb.append(tok.uppercase(java.util.Locale.UK))
            afterNum = tok.trimEnd(',', '.', ';', ':', ')').lastOrNull()?.isDigit() == true
            i = j
        }
        return sb.toString()
    }
}

/** KIT 1.3 REDLINE sizes (sp); body 16 at normal width, labels 14 or more, numbers in Saira Italic with tabular figures. */
internal object RlType {
    private const val NUM = "tnum, lnum"
    private fun t(fam: FontFamily, size: Int, line: Int, w: FontWeight, feat: String? = null, track: Float = 0f) =
        TextStyle(fontFamily = fam, fontWeight = w, fontSize = size.sp, lineHeight = line.sp, letterSpacing = track.em, fontFeatureSettings = feat)

    val hero = t(Saira.hero, 96, 100, FontWeight.Black, NUM)
    val numXL = t(Saira.num, 56, 60, FontWeight.Black, NUM)
    val numL = t(Saira.num, 40, 46, FontWeight.Black, NUM)
    val headline = t(Saira.cond, 28, 32, FontWeight.Bold, track = 0.01f)
    val titleL = t(Saira.stencil, 26, 32, FontWeight.Normal, track = 0.02f)
    val titleM = t(Saira.stencil, 21, 26, FontWeight.Normal, track = 0.02f)
    val titleS = t(Saira.cond, 19, 24, FontWeight.Bold, track = 0.02f)
    val unit = t(Saira.unit, 18, 24, FontWeight.SemiBold, NUM)
    val body = t(Saira.text, 16, 24, FontWeight.Normal)
    val bodyStrong = t(Saira.text, 16, 24, FontWeight.SemiBold)
    val secondary = t(Saira.text, 14, 20, FontWeight.Normal)
    val label = t(Saira.cond, 14, 20, FontWeight.Bold, track = 0.03f)
    val nav = t(Saira.cond, 14, 16, FontWeight.Bold, track = 0.03f)
    val num = t(Saira.num, 17, 24, FontWeight.Bold, NUM)
}

/**
 * KIT 1.2 "forward lean": a block whose top edge is pushed right by [k] x its height (the kit's P(x, y, w, h, .3)), drawn
 * inside its own box: the top-left and bottom-right corners are cut. [maxLean] caps the push for tall blocks.
 */
class LeanShape(private val k: Float = 0.3f, private val maxLean: Float = 18f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val o = minOf(size.height * k, maxLean * density.density, size.width / 3f)
        return Outline.Generic(Path().apply {
            moveTo(o, 0f); lineTo(size.width, 0f); lineTo(size.width - o, size.height); lineTo(0f, size.height); close()
        })
    }

    override fun equals(other: Any?) = other is LeanShape && other.k == k && other.maxLean == maxLean
    override fun hashCode() = k.hashCode() * 31 + maxLean.hashCode()
}

/** REDLINE shapes: slanted plates and cut corners, never a 16 dp round card (KIT 1.2: the panel's cut corner is 18 dp). */
internal object RlShape {
    val sm = CutCornerShape(topEnd = 6.dp)
    val md = CutCornerShape(topEnd = 10.dp)
    val card = CutCornerShape(topEnd = 18.dp)
    val sheet = CutCornerShape(topStart = 0.dp, topEnd = 28.dp)
    val lean = LeanShape(0.3f)
}
