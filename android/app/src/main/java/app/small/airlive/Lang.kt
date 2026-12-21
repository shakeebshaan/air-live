package app.small.airlive

import androidx.compose.runtime.staticCompositionLocalOf

/*
 * Air Live 4.13 V11 Hindi, Telugu or Urdu: words only. Numbers, units, dates' numbers and charts stay as they are
 * (Western digits). The lookup is the exact English text -> the language's text; T() (ClearKit.kt) and every kit
 * component that draws words pass through it when the language is not English (one map lookup); anything not in the
 * table stays English. Lines built around your numbers ("6,214 steps so far") have no templates: they stay English.
 * The tables (LangHi.kt, LangTe.kt, LangUr.kt) were written by hand for this app; nothing is translated on the phone or
 * online. Urdu reads right to left inside each line; the screens keep their left-to-right layout so every chart, time
 * axis, number row and clock reads the same as in English (ClearLook.kt says it on the setting).
 */

/** The app's language. [own] = its name in its own script, [english] = its name in English. */
enum class AppLang(val code: String, val own: String, val english: String, val rtl: Boolean) {
    EN("en", "English", "English", false),
    HI("hi", "हिन्दी", "Hindi", false),
    TE("te", "తెలుగు", "Telugu", false),
    UR("ur", "اردو", "Urdu", true);

    /** The setting's chip: the name in its own script, then in English ("हिन्दी · Hindi"); Urdu leads with a
     *  left-to-right mark so the pair keeps this order. */
    val chip: String get() = if (this == EN) own else (if (rtl) "‎" else "") + "$own · $english"

    companion object {
        fun of(code: String?): AppLang = entries.firstOrNull { it.code == code } ?: EN
    }
}

/** One language's words: the exact English text gives its text; a miss gives the English back. */
class Words(val lang: AppLang, private val map: Map<String, String>) {
    operator fun get(en: String): String = map[en] ?: en
    fun has(en: String): Boolean = map.containsKey(en)
    val size: Int get() = map.size
}

/** The words the screens draw with (null = English: T() draws the text as it is). Provided by MainActivity. */
val LocalWords = staticCompositionLocalOf<Words?> { null }

object Lang {
    const val PREF = "v11.lang"

    /**
     * Coverage, measured by LangTest from the sources: [SCANNED] = the distinct word literals with no number inside that
     * the CLEAR screens pass to T(), card, section, row, screen, button, chip, note and pill slots and the tab bar;
     * [COVERED] = how many of them each table holds. LangTest fails when either drifts more than 10 % from the sources.
     */
    const val SCANNED = 2748
    val COVERED: Map<AppLang, Int> = mapOf(AppLang.HI to 1519, AppLang.TE to 1519, AppLang.UR to 1519)

    private val cache = HashMap<AppLang, Words>()

    /** The words for [l] (null for English), built once per language on first use. */
    fun words(l: AppLang): Words? = if (l == AppLang.EN) null else synchronized(cache) { cache.getOrPut(l) { Words(l, build(rows(l))) } }

    fun words(o: OutUi): Words? = words(lang(o))

    fun lang(o: OutUi): AppLang = chosen(o.pref(PREF))

    /** The language a kept choice gives: English while [Flags.LANGUAGES] is off (4.15), whatever was kept. */
    fun chosen(code: String?): AppLang = if (Flags.LANGUAGES) AppLang.of(code) else AppLang.EN

    /** A table as written: English, its text, English, its text ... */
    fun rows(l: AppLang): Array<String> = when (l) {
        AppLang.HI -> LangHi.rows
        AppLang.TE -> LangTe.rows
        AppLang.UR -> LangUr.rows
        AppLang.EN -> emptyArray()
    }

    internal fun build(rows: Array<String>): Map<String, String> {
        val m = HashMap<String, String>(rows.size)
        var i = 0
        while (i + 1 < rows.size) { m[rows[i]] = rows[i + 1]; i += 2 }
        return m
    }

    /** The honest line under the setting, in English. */
    fun coverage(l: AppLang): String =
        if (l == AppLang.EN) "Hindi, Telugu or Urdu: words only. Numbers, units, dates' numbers and charts stay as they are."
        else "Words on screens, cards, buttons and Settings in ${l.english}: ${Fmt.count(COVERED[l] ?: 0)} of ${Fmt.count(SCANNED)}; " +
            "sentences built around your numbers stay English."

    /** The same line in the language itself (null for English). */
    fun coverageOwn(l: AppLang): String? {
        val n = Fmt.count(COVERED[l] ?: 0)
        val m = Fmt.count(SCANNED)
        return when (l) {
            AppLang.EN -> null
            AppLang.HI -> "स्क्रीन, कार्ड, बटन और सेटिंग्स के शब्द हिन्दी में: $m में से $n; आपकी संख्याओं वाले वाक्य अंग्रेज़ी में ही रहते हैं।"
            AppLang.TE -> "స్క్రీన్‌లు, కార్డులు, బటన్‌లు, సెట్టింగ్‌లలోని పదాలు తెలుగులో: ${m}లో $n; మీ సంఖ్యలతో కూడిన వాక్యాలు ఇంగ్లీషులోనే ఉంటాయి."
            AppLang.UR -> "اسکرینوں، کارڈوں، بٹنوں اور سیٹنگز کے الفاظ اردو میں: $m میں سے $n؛ آپ کے نمبروں والے جملے انگریزی میں ہی رہتے ہیں۔"
        }
    }
}
