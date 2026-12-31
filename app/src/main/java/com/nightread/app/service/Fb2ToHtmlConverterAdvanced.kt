package com.nightread.app.service

import android.util.Log
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

object Fb2ToHtmlConverterAdvanced {

    private const val TAG = "Fb2Converter"

    fun convert(
        fb2Xml: String,
        theme: String,
        fontSize: Float,
        lineSpacing: Float,
        fontFamily: String,
        fontWeight: Int,
        fontAlignment: String,
        pageMargins: Boolean,
        paddingTop: Int,
        paddingBottom: Int,
        paddingLeft: Int,
        paddingRight: Int,
        paragraphIndent: Int = 12
    ): String {
        try {
            val factory = SAXParserFactory.newInstance()
            val saxParser = factory.newSAXParser()
            val handler = Fb2SaxHtmlHandler()

            val trimmedXml = fb2Xml.let { xml ->
                val firstLt = xml.indexOf('<')
                if (firstLt > 0) xml.substring(firstLt) else xml
            }

            val inputStream = ByteArrayInputStream(trimmedXml.toByteArray(Charsets.UTF_8))
            saxParser.parse(inputStream, handler)

            return Fb2HtmlTemplateHelper.buildDocument(
                htmlContent = handler.getHtml(),
                theme = theme,
                fontSize = fontSize,
                lineSpacing = lineSpacing,
                fontFamily = fontFamily,
                fontWeight = fontWeight,
                fontAlignment = fontAlignment,
                pageMargins = pageMargins,
                paddingTop = paddingTop,
                paddingBottom = paddingBottom,
                paddingLeft = paddingLeft,
                paragraphIndent = paragraphIndent
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error rendering FB2 via SAX, trying fallback", e)
            return try {
                val cleaned = fb2Xml.replace(Regex("<binary[^>]*>.*?</binary>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
                EpubToHtmlConverter.convert(
                    xhtmlContent = cleaned,
                    theme = theme,
                    fontSize = fontSize,
                    lineSpacing = lineSpacing,
                    fontFamily = fontFamily,
                    fontWeight = fontWeight,
                    fontAlignment = fontAlignment,
                    pageMargins = pageMargins,
                    paddingTop = paddingTop,
                    paddingBottom = paddingBottom,
                    paddingLeft = paddingLeft,
                    paddingRight = paddingRight,
                    paragraphIndent = paragraphIndent
                )
            } catch (e2: Exception) {
                Log.e(TAG, "Fallback rendering also failed", e2)
                val safeText = fb2Xml.take(20000).replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br/>")
                "<html><body><div id=\"column-container\"><p>$safeText</p></div></body></html>"
            }
        }
    }
}
