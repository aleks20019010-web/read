package com.nightread.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

internal data class KaraDavDigestChallenge(
    val realm: String,
    val nonce: String,
    val qop: String?,
    val opaque: String?,
    val algorithm: String
)

internal object KaraDavProtocolHelper {
    const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<D:propfind xmlns:D="DAV:">
  <D:prop>
    <D:displayname/>
    <D:getcontentlength/>
    <D:getlastmodified/>
    <D:getetag/>
    <D:resourcetype/>
  </D:prop>
</D:propfind>"""

    @Volatile
    var cachedDigestChallenge: KaraDavDigestChallenge? = null

    private val digestNonceCounter = AtomicInteger(0)

    fun resetDigestState() {
        cachedDigestChallenge = null
        digestNonceCounter.set(0)
    }

    fun updateDigestChallenge(parsed: KaraDavDigestChallenge) {
        if (cachedDigestChallenge?.nonce != parsed.nonce) {
            digestNonceCounter.set(0)
        }
        cachedDigestChallenge = parsed
    }

    // ==================== WebDAV XML Parser ====================

    fun parsePropfindResponse(
        xml: String,
        config: KaraDavConfig,
        requestedFolder: String?
    ): List<ResourceItem> {
        if (xml.isBlank()) return emptyList()
        val baseHttpUrl = KaraDavConfigStore.normalizeServerUrl(config.serverUrl).toHttpUrlOrNull()
        val basePathRaw = baseHttpUrl?.encodedPath?.let { percentDecode(it) }?.let { KaraDavConfigStore.normalizePath(it) } ?: "/"
        val basePrefix = if (basePathRaw == "/") "" else basePathRaw
        val normalizedQueryFolder = requestedFolder?.let { KaraDavConfigStore.normalizePath(it) }

        val result = mutableListOf<ResourceItem>()

        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val parser = factory.newPullParser()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (_: Exception) {
        }
        parser.setInput(StringReader(xml))

        var inResponse = false
        var inPropstat = false
        var inProp = false
        var inResourceType = false

        var href = ""
        var propstatStatus = ""
        var displayName = ""
        var contentLength: Long? = null
        var lastModified = ""
        var etag = ""
        var isCollection = false

        // Track current winning propstat values
        var curDisplayName = ""
        var curContentLength: Long? = null
        var curLastModified = ""
        var curEtag = ""
        var curIsCollection = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            val localName = parser.name?.lowercase()
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (localName) {
                        "response" -> {
                            inResponse = true
                            inPropstat = false
                            inProp = false
                            inResourceType = false
                            propstatStatus = ""
                            href = ""
                            displayName = ""
                            contentLength = null
                            lastModified = ""
                            etag = ""
                            isCollection = false
                        }
                        "propstat" -> if (inResponse) {
                            inPropstat = true
                            propstatStatus = ""
                            curDisplayName = ""
                            curContentLength = null
                            curLastModified = ""
                            curEtag = ""
                            curIsCollection = false
                        }
                        "prop" -> if (inPropstat) {
                            inProp = true
                        }
                        "resourcetype" -> if (inProp) {
                            inResourceType = true
                        }
                        "collection" -> if (inResourceType) {
                            curIsCollection = true
                        }
                        "href" -> if (inResponse && !inPropstat) {
                            href = parser.nextText().trim()
                        }
                        "status" -> if (inPropstat && !inProp) {
                            propstatStatus = parser.nextText().trim()
                        }
                        "displayname" -> if (inProp) {
                            curDisplayName = parser.nextText().trim()
                        }
                        "getcontentlength" -> if (inProp) {
                            curContentLength = parser.nextText().trim().toLongOrNull()
                        }
                        "getlastmodified" -> if (inProp) {
                            curLastModified = parser.nextText().trim()
                        }
                        "getetag" -> if (inProp) {
                            curEtag = parser.nextText().trim().trim('"')
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (localName) {
                        "resourcetype" -> inResourceType = false
                        "prop" -> inProp = false
                        "propstat" -> {
                            if (inPropstat) {
                                val statusOk = propstatStatus.isBlank() || propstatStatus.contains(" 200 ")
                                if (statusOk) {
                                    if (curDisplayName.isNotEmpty()) displayName = curDisplayName
                                    if (curContentLength != null) contentLength = curContentLength
                                    if (curLastModified.isNotEmpty()) lastModified = curLastModified
                                    if (curEtag.isNotEmpty()) etag = curEtag
                                    if (curIsCollection) isCollection = true
                                }
                                inPropstat = false
                            }
                        }
                        "response" -> {
                            if (inResponse && href.isNotEmpty()) {
                                val logicalPath = hrefToLogicalPath(href, basePrefix)
                                val isSelf = normalizedQueryFolder != null && logicalPath == normalizedQueryFolder
                                if (!isSelf && logicalPath != "/") {
                                    val fallbackName = logicalPath.substringAfterLast('/').ifEmpty { "root" }
                                    val cleanDisplayName = displayName.trimEnd('/').substringAfterLast('/').trim()
                                    val finalName = cleanDisplayName.ifBlank { fallbackName }
                                    val modString = lastModified.ifBlank { etag }
                                    result.add(
                                        ResourceItem(
                                            name = finalName,
                                            type = if (isCollection) "dir" else "file",
                                            path = logicalPath,
                                            size = contentLength,
                                            modified = modString.ifBlank { null }
                                        )
                                    )
                                }
                            }
                            inResponse = false
                            inPropstat = false
                            inProp = false
                            inResourceType = false
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        return result
    }

    private fun hrefToLogicalPath(rawHref: String, basePrefix: String): String {
        var pathPart = rawHref.trim()
        val schemeIdx = pathPart.indexOf("://")
        if (schemeIdx > 0) {
            val afterScheme = pathPart.substring(schemeIdx + 3)
            val slashIdx = afterScheme.indexOf('/')
            pathPart = if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/"
        }
        val qIdx = pathPart.indexOf('?')
        if (qIdx >= 0) pathPart = pathPart.substring(0, qIdx)
        val fIdx = pathPart.indexOf('#')
        if (fIdx >= 0) pathPart = pathPart.substring(0, fIdx)

        var decoded = KaraDavConfigStore.normalizePath(percentDecode(pathPart))
        if (basePrefix.isNotEmpty() && decoded.startsWith(basePrefix, ignoreCase = true)) {
            val rest = decoded.substring(basePrefix.length)
            if (rest.isEmpty() || rest.startsWith("/")) {
                decoded = KaraDavConfigStore.normalizePath(rest)
            }
        }
        return decoded
    }

    /**
     * Percent-decode UTF-8 bytes without turning '+' into space (unlike URLDecoder).
     */
    private fun percentDecode(input: String): String {
        val bytes = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '%' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3)
                val value = hex.toIntOrNull(16)
                if (value != null) {
                    bytes.write(value)
                    i += 3
                    continue
                }
            }
            val utf8 = c.toString().toByteArray(StandardCharsets.UTF_8)
            bytes.write(utf8)
            i++
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    // ==================== HTTP Digest Auth (RFC 2617 / 7616) ====================

    fun parseDigestChallenge(header: String): KaraDavDigestChallenge? {
        val body = header.trim().removePrefix("Digest").removePrefix("digest").trim()
        val params = mutableMapOf<String, String>()
        val regex = Regex("""([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
        for (match in regex.findAll(body)) {
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            params[key] = value
        }
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val rawQop = params["qop"]?.split(',')?.map { it.trim().lowercase() }
        val qop = when {
            rawQop == null -> null
            "auth" in rawQop -> "auth"
            else -> rawQop.firstOrNull()
        }
        val algorithm = params["algorithm"] ?: "MD5"
        return KaraDavDigestChallenge(
            realm = realm,
            nonce = nonce,
            qop = qop,
            opaque = params["opaque"],
            algorithm = algorithm
        )
    }

    fun buildDigestHeader(
        challenge: KaraDavDigestChallenge,
        method: String,
        uri: String,
        username: String,
        password: String
    ): String {
        val algoName = when {
            challenge.algorithm.startsWith("SHA-256", ignoreCase = true) -> "SHA-256"
            else -> "MD5"
        }
        val cnonceBytes = ByteArray(8)
        SecureRandom().nextBytes(cnonceBytes)
        val cnonce = cnonceBytes.joinToString("") { "%02x".format(it) }
        val nc = String.format("%08x", digestNonceCounter.incrementAndGet())

        var ha1 = hashHex(algoName, "$username:${challenge.realm}:$password")
        if (challenge.algorithm.endsWith("-sess", ignoreCase = true)) {
            ha1 = hashHex(algoName, "$ha1:${challenge.nonce}:$cnonce")
        }
        val ha2 = hashHex(algoName, "$method:$uri")

        val responseHash = if (challenge.qop != null) {
            hashHex(algoName, "$ha1:${challenge.nonce}:$nc:$cnonce:${challenge.qop}:$ha2")
        } else {
            hashHex(algoName, "$ha1:${challenge.nonce}:$ha2")
        }

        val sb = StringBuilder()
        sb.append("""Digest username="${escapeQuotes(username)}", """)
        sb.append("""realm="${escapeQuotes(challenge.realm)}", """)
        sb.append("""nonce="${escapeQuotes(challenge.nonce)}", """)
        sb.append("""uri="${escapeQuotes(uri)}", """)
        sb.append("""algorithm=${challenge.algorithm}, """)
        if (challenge.qop != null) {
            sb.append("""qop=${challenge.qop}, nc=$nc, cnonce="$cnonce", """)
        }
        if (!challenge.opaque.isNullOrEmpty()) {
            sb.append("""opaque="${escapeQuotes(challenge.opaque)}", """)
        }
        sb.append("""response="$responseHash"""")
        return sb.toString()
    }

    private fun escapeQuotes(s: String): String = s.replace("\"", "\\\"")

    private fun hashHex(algorithm: String, input: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
