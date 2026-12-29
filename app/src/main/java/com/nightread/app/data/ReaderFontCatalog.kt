package com.nightread.app.data

/**
 * Single source of truth for embedded reader `@font-face` declarations and
 * font-family CSS/JS resolution shared by the paginator and HTML converters.
 */
object ReaderFontCatalog {
    private const val FONT_BASE_URL = "https://nightread.fonts"

    private data class FontFaceSpec(
        val cssFamily: String,
        val fileName: String,
        val weightRange: String
    )

    private val fontFaces = listOf(
        FontFaceSpec("NR-Merriweather", "merriweather.ttf", "400"),
        FontFaceSpec("NR-Literata", "literata.ttf", "400"),
        FontFaceSpec("NR-Lora", "lora.ttf", "400"),
        FontFaceSpec("NR-EBGaramond", "eb_garamond.ttf", "400"),
        FontFaceSpec("NR-PTSerif", "pt_serif.ttf", "400"),
        FontFaceSpec("NR-Spectral", "spectral.ttf", "400"),
        FontFaceSpec("NR-Roboto", "roboto.ttf", "100 900"),
        FontFaceSpec("NR-RobotoCondensed", "roboto_condensed.ttf", "100 900"),
        FontFaceSpec("NR-JetBrainsMono", "jetbrains_mono.ttf", "100 900")
    )

    fun fontFacesCss(indent: String = "", displaySwap: Boolean = false): String {
        val swap = if (displaySwap) " font-display: swap;" else ""
        return fontFaces.joinToString("\n") { spec ->
            "$indent@font-face { font-family: '${spec.cssFamily}'; src: url('$FONT_BASE_URL/${spec.fileName}') format('truetype'); font-weight: ${spec.weightRange}; font-style: normal;$swap }"
        }
    }

    fun resolvePaginatorCssFontStack(fontFamily: String): String {
        return when (fontFamily.trim().lowercase()) {
            "merriweather" -> "'NR-Merriweather', 'Noto Serif', serif"
            "literata" -> "'NR-Literata', 'Noto Serif', serif"
            "lora" -> "'NR-Lora', 'Noto Serif', serif"
            "eb garamond", "eb_garamond", "garamond" -> "'NR-EBGaramond', 'Noto Serif', serif"
            "pt serif", "pt_serif" -> "'NR-PTSerif', 'Noto Serif', serif"
            "spectral" -> "'NR-Spectral', 'Noto Serif', serif"
            "roboto condensed", "sans-serif-condensed" -> "'NR-RobotoCondensed', 'sans-serif-condensed', sans-serif"
            "roboto", "sansserif", "sans-serif", "default", "opendyslexic" -> "'NR-Roboto', 'Noto Sans', sans-serif"
            "monospace", "jetbrains mono", "jetbrains_mono" -> "'NR-JetBrainsMono', 'Roboto Mono', monospace"
            else -> "Georgia, 'Noto Serif', 'Droid Serif', serif"
        }
    }

    fun resolveConverterCssFontStack(fontFamily: String): String {
        return when (fontFamily.trim().lowercase()) {
            "merriweather" -> "'NR-Merriweather', 'Noto Serif', serif"
            "literata" -> "'NR-Literata', 'Noto Serif', serif"
            "lora" -> "'NR-Lora', 'Noto Serif', serif"
            "eb garamond", "eb_garamond", "garamond" -> "'NR-EBGaramond', 'Noto Serif', serif"
            "pt serif", "pt_serif" -> "'NR-PTSerif', 'Noto Serif', serif"
            "spectral" -> "'NR-Spectral', 'Noto Serif', serif"
            "roboto condensed", "sans-serif-condensed" -> "'NR-RobotoCondensed', sans-serif"
            "roboto", "sans serif", "sansserif", "sans-serif" -> "'NR-Roboto', sans-serif"
            "georgia", "serif", "times new roman" -> "Georgia, 'Noto Serif', serif"
            "monospace", "jetbrains mono", "jetbrains_mono" -> "'NR-JetBrainsMono', monospace"
            else -> "'NR-Merriweather', 'Noto Serif', serif"
        }
    }

    fun isVariableSans(fontFamily: String): Boolean {
        return when (fontFamily.trim().lowercase()) {
            "roboto",
            "roboto condensed",
            "sans-serif-condensed",
            "sansserif",
            "sans-serif",
            "default",
            "monospace",
            "jetbrains mono",
            "jetbrains_mono" -> true
            else -> false
        }
    }

    fun paginatorResolveFontJs(indent: String = "                        "): String =
        listOf(
            "var f = (fontFamily || '').trim().toLowerCase();",
            "if (f === 'merriweather') return \"'NR-Merriweather', 'Noto Serif', serif\";",
            "if (f === 'literata') return \"'NR-Literata', 'Noto Serif', serif\";",
            "if (f === 'lora') return \"'NR-Lora', 'Noto Serif', serif\";",
            "if (f === 'eb garamond' || f === 'eb_garamond' || f === 'garamond') return \"'NR-EBGaramond', 'Noto Serif', serif\";",
            "if (f === 'pt serif' || f === 'pt_serif') return \"'NR-PTSerif', 'Noto Serif', serif\";",
            "if (f === 'spectral') return \"'NR-Spectral', 'Noto Serif', serif\";",
            "if (f === 'roboto condensed' || f === 'sans-serif-condensed') return \"'NR-RobotoCondensed', 'sans-serif-condensed', sans-serif\";",
            "if (f === 'roboto' || f === 'sansserif' || f === 'sans-serif' || f === 'default' || f === 'opendyslexic') return \"'NR-Roboto', 'Noto Sans', sans-serif\";",
            "if (f === 'monospace' || f === 'jetbrains mono' || f === 'jetbrains_mono') return \"'NR-JetBrainsMono', 'Roboto Mono', monospace\";",
            "return \"Georgia, 'Noto Serif', 'Droid Serif', serif\";"
        ).joinToString("\n") { "$indent$it" }

    fun converterResolveFontJs(indent: String = "                            "): String =
        listOf(
            "var nf = (newFamily || \"\").trim().toLowerCase();",
            "var cssFontFamily = \"'NR-Merriweather', 'Noto Serif', serif\";",
            "if (nf === \"merriweather\") cssFontFamily = \"'NR-Merriweather', 'Noto Serif', serif\";",
            "else if (nf === \"literata\") cssFontFamily = \"'NR-Literata', 'Noto Serif', serif\";",
            "else if (nf === \"lora\") cssFontFamily = \"'NR-Lora', 'Noto Serif', serif\";",
            "else if (nf === \"eb garamond\" || nf === \"eb_garamond\" || nf === \"garamond\") cssFontFamily = \"'NR-EBGaramond', 'Noto Serif', serif\";",
            "else if (nf === \"pt serif\" || nf === \"pt_serif\") cssFontFamily = \"'NR-PTSerif', 'Noto Serif', serif\";",
            "else if (nf === \"spectral\") cssFontFamily = \"'NR-Spectral', 'Noto Serif', serif\";",
            "else if (nf === \"roboto condensed\" || nf === \"sans-serif-condensed\") cssFontFamily = \"'NR-RobotoCondensed', sans-serif\";",
            "else if (nf === \"roboto\" || nf === \"sans serif\" || nf === \"sansserif\" || nf === \"sans-serif\") cssFontFamily = \"'NR-Roboto', sans-serif\";",
            "else if (nf === \"georgia\" || nf === \"serif\" || nf === \"times new roman\") cssFontFamily = \"Georgia, 'Noto Serif', serif\";",
            "else if (nf === \"monospace\" || nf === \"jetbrains mono\" || nf === \"jetbrains_mono\") cssFontFamily = \"'NR-JetBrainsMono', monospace\";"
        ).joinToString("\n") { "$indent$it" }
}
