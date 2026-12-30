package com.nightread.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

internal object DictionaryLookupHelper {
    private const val TAG = "DictionaryDownloader"

    fun getDictionaryFile(context: Context): File {
        val dir = File(context.filesDir, DictionaryDownloader.DICT_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return File(dir, DictionaryDownloader.DICT_FILE_NAME)
    }

    fun initDictionaryFromAssets(context: Context) {
        val file = getDictionaryFile(context)
        if (file.exists() && file.length() > 0 && isSqliteReadable(file)) {
            return
        }
        try {
            context.assets.open("dictionary.db").use { input ->
                FileOutputStream(file).use { output ->
                    input.copyTo(output)
                }
            }
            if (isSqliteReadable(file)) {
                return
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to copy dictionary.db from assets, seeding built-in sqlite", e)
        }
        createSeededSqliteDictionary(file)
    }

    fun isSqliteReadable(file: File): Boolean {
        return try {
            val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            db.use { database ->
                database.rawQuery("SELECT COUNT(*) FROM dict", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getInt(0) > 0
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createSeededSqliteDictionary(file: File) {
        try {
            if (file.exists()) file.delete()
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            db.execSQL("CREATE TABLE IF NOT EXISTS dict (word TEXT, translation TEXT);")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_word ON dict(word);")
            db.beginTransaction()
            try {
                val stmt = db.compileStatement("INSERT INTO dict (word, translation) VALUES (?, ?);")
                for ((w, t) in DictionaryLexiconData.COMMON_EN_RU) {
                    stmt.bindString(1, w)
                    stmt.bindString(2, t)
                    stmt.executeInsert()
                }
                for ((w, t) in DictionaryLexiconData.COMMON_RU_EN) {
                    stmt.bindString(1, w)
                    stmt.bindString(2, t)
                    stmt.executeInsert()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            db.close()
        } catch (ex: Exception) {
            Log.e(TAG, "Error creating seeded sqlite dictionary", ex)
        }
    }

    fun isDictionaryDownloaded(context: Context): Boolean {
        val file = getDictionaryFile(context)
        return file.exists() && file.length() > 0
    }

    suspend fun lookupOffline(context: Context, rawText: String): DictionaryLookupResult = withContext(Dispatchers.IO) {
        val trimmed = rawText.trim()
        val cleaned = DictionaryMorphologyHelper.normalizeToken(trimmed)
        val direction = DictionaryMorphologyHelper.detectDirection(trimmed)
        if (cleaned.isEmpty()) {
            return@withContext DictionaryLookupResult(
                query = rawText,
                normalizedQuery = "",
                matchedLemma = null,
                translation = null,
                dictionaryAvailable = isDictionaryDownloaded(context),
                direction = direction
            )
        }

        initDictionaryFromAssets(context)
        val dictFile = getDictionaryFile(context)
        var db: SQLiteDatabase? = null
        try {
            if (dictFile.exists() && dictFile.length() > 0) {
                db = runCatching {
                    SQLiteDatabase.openDatabase(dictFile.path, null, SQLiteDatabase.OPEN_READONLY)
                }.getOrNull()
            }

            val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.size <= 1) {
                val (lemma, translation) = lookupSingleWord(db, cleaned, direction)
                return@withContext DictionaryLookupResult(
                    query = rawText,
                    normalizedQuery = cleaned,
                    matchedLemma = lemma,
                    translation = translation,
                    isPhrase = false,
                    dictionaryAvailable = dictFile.exists(),
                    direction = direction
                )
            }

            // First try full phrase / idiom match
            val normalizedPhrase = words.map { DictionaryMorphologyHelper.normalizeToken(it) }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            val directPhrase = when (direction) {
                DictionaryDirection.RU_EN -> {
                    DictionaryLexiconData.COMMON_RU_EN[normalizedPhrase]
                        ?: DictionaryLexiconData.COMMON_RU_EN[normalizedPhrase.replace('ё', 'е')]
                        ?: queryDbExact(db, normalizedPhrase)
                        ?: DictionaryLexiconData.INVERTED_EN_RU[normalizedPhrase]
                        ?: DictionaryLexiconData.INVERTED_EN_RU[normalizedPhrase.replace('ё', 'е')]
                }
                else -> {
                    queryDbExact(db, normalizedPhrase)
                        ?: DictionaryLexiconData.COMMON_EN_RU[normalizedPhrase]
                        ?: DictionaryLexiconData.COMMON_RU_EN[normalizedPhrase]
                }
            }
            if (!directPhrase.isNullOrBlank()) {
                return@withContext DictionaryLookupResult(
                    query = rawText,
                    normalizedQuery = normalizedPhrase,
                    matchedLemma = normalizedPhrase,
                    translation = directPhrase,
                    isPhrase = true,
                    dictionaryAvailable = dictFile.exists(),
                    direction = direction
                )
            }

            // Word-by-word offline gloss for multi-word selections
            val limitedTokens = words.take(18)
            val glosses = ArrayList<WordGloss>(limitedTokens.size)
            val glossSummaryParts = ArrayList<String>(limitedTokens.size)
            var matchedAny = false

            for (rawToken in limitedTokens) {
                val norm = DictionaryMorphologyHelper.normalizeToken(rawToken)
                if (norm.isEmpty()) continue
                val tokenDir = DictionaryMorphologyHelper.detectDirection(norm)
                    .let { if (it == DictionaryDirection.UNKNOWN) direction else it }
                val (lemma, translation) = lookupSingleWord(db, norm, tokenDir)
                if (!translation.isNullOrBlank()) {
                    matchedAny = true
                    val primaryMeaning = translation.substringBefore(',').substringBefore(';').trim()
                    glossSummaryParts.add(primaryMeaning)
                } else {
                    glossSummaryParts.add(norm)
                }
                glosses.add(WordGloss(token = norm, lemma = lemma, translation = translation))
            }

            val combinedTranslation = if (matchedAny) {
                glossSummaryParts.joinToString(" ") +
                    if (words.size > limitedTokens.size) " …" else ""
            } else {
                null
            }

            DictionaryLookupResult(
                query = rawText,
                normalizedQuery = normalizedPhrase,
                matchedLemma = null,
                translation = combinedTranslation,
                isPhrase = true,
                wordBreakdown = glosses,
                dictionaryAvailable = dictFile.exists(),
                direction = direction
            )
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun lookupSingleWord(
        db: SQLiteDatabase?,
        word: String,
        direction: DictionaryDirection = DictionaryMorphologyHelper.detectDirection(word)
    ): Pair<String?, String?> {
        if (direction == DictionaryDirection.RU_EN) {
            val ruCandidates = DictionaryMorphologyHelper.generateRussianLemmaCandidates(word)
            for (candidate in ruCandidates) {
                DictionaryLexiconData.COMMON_RU_EN[candidate]?.let { return candidate to it }
                val noYo = candidate.replace('ё', 'е')
                if (noYo != candidate) {
                    DictionaryLexiconData.COMMON_RU_EN[noYo]?.let { return candidate to it }
                }
            }
            for (candidate in ruCandidates) {
                queryDbExact(db, candidate)?.let { return candidate to it }
                DictionaryLexiconData.INVERTED_EN_RU[candidate]?.let { return candidate to it }
                val noYo = candidate.replace('ё', 'е')
                if (noYo != candidate) {
                    queryDbExact(db, noYo)?.let { return noYo to it }
                    DictionaryLexiconData.INVERTED_EN_RU[noYo]?.let { return noYo to it }
                }
            }
            if (db != null) {
                queryDbReverseRussian(db, ruCandidates)?.let { return it }
                // Prefix fallback for longer Russian inflected words in local SQLite
                if (word.length >= 5) {
                    val stem = word.substring(0, (word.length - 2).coerceAtLeast(4))
                    queryDbPrefix(db, stem)?.let { (matchedWord, trans) ->
                        if (matchedWord.any { DictionaryMorphologyHelper.isCyrillicChar(it) }) {
                            return matchedWord to trans
                        }
                    }
                    queryDbReverseRussianPrefix(db, stem)?.let { return it }
                }
            }
            return null to null
        }

        val candidates = DictionaryMorphologyHelper.generateEnglishLemmaCandidates(word)
        for (candidate in candidates) {
            queryDbExact(db, candidate)?.let { return candidate to it }
            DictionaryLexiconData.COMMON_EN_RU[candidate]?.let { return candidate to it }
        }
        return null to null
    }

    private fun queryDbReverseRussian(db: SQLiteDatabase, candidates: List<String>): Pair<String, String>? {
        val searchCandidates = candidates
            .filter { it.length >= 2 && it.any { ch -> DictionaryMorphologyHelper.isCyrillicChar(ch) } }
            .take(8)
        for (candidate in searchCandidates) {
            val candLower = candidate.lowercase(Locale.ROOT)
            val candNoYo = candLower.replace('ё', 'е')
            val results = LinkedHashMap<String, Int>()
            try {
                val sql = if (candNoYo != candLower) {
                    "SELECT word, translation FROM dict WHERE LOWER(translation) LIKE ? OR LOWER(translation) LIKE ? LIMIT 80"
                } else {
                    "SELECT word, translation FROM dict WHERE LOWER(translation) LIKE ? LIMIT 80"
                }
                val args = if (candNoYo != candLower) {
                    arrayOf("%$candLower%", "%$candNoYo%")
                } else {
                    arrayOf("%$candLower%")
                }
                db.rawQuery(sql, args).use { cursor ->
                    while (cursor.moveToNext()) {
                        val enWord = cursor.getString(0)?.trim().orEmpty()
                        val ruTrans = cursor.getString(1)?.trim().orEmpty()
                        if (enWord.isEmpty() || ruTrans.isEmpty()) continue
                        if (!enWord.any { DictionaryMorphologyHelper.isLatinChar(it) }) continue
                        val score = DictionaryMorphologyHelper.scoreRussianReverseMatch(candLower, candNoYo, enWord, ruTrans)
                        if (score > 0) {
                            val existing = results[enWord]
                            if (existing == null || score > existing) {
                                results[enWord] = score
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                continue
            }
            if (results.isNotEmpty()) {
                val topMatches = results.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length })
                    .take(4)
                    .map { it.key }
                return candidate to topMatches.joinToString(", ")
            }
        }
        return null
    }

    private fun queryDbReverseRussianPrefix(db: SQLiteDatabase, stem: String): Pair<String, String>? {
        if (stem.length < 4) return null
        val stemLower = stem.lowercase(Locale.ROOT)
        val results = LinkedHashMap<String, Int>()
        return try {
            db.rawQuery(
                "SELECT word, translation FROM dict WHERE LOWER(translation) LIKE ? LIMIT 40",
                arrayOf("%$stemLower%")
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val enWord = cursor.getString(0)?.trim().orEmpty()
                    val ruTrans = cursor.getString(1)?.trim().orEmpty()
                    if (enWord.isEmpty() || ruTrans.isEmpty()) continue
                    if (!enWord.any { DictionaryMorphologyHelper.isLatinChar(it) }) continue
                    val tokens = DictionaryMorphologyHelper.CYRILLIC_WORD_REGEX
                        .findAll(ruTrans.lowercase(Locale.ROOT))
                        .map { it.value }
                        .toList()
                    val matchToken = tokens.firstOrNull { it.startsWith(stemLower) && it.length <= stemLower.length + 5 }
                    if (matchToken != null) {
                        val score = 30 - (matchToken.length - stemLower.length).coerceAtLeast(0) * 3 - (ruTrans.length / 18)
                        val existing = results[enWord]
                        if (existing == null || score > existing) {
                            results[enWord] = score
                        }
                    }
                }
            }
            if (results.isNotEmpty()) {
                val top = results.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length })
                    .take(4)
                    .map { it.key }
                stem to top.joinToString(", ")
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDbExact(db: SQLiteDatabase?, word: String): String? {
        if (db == null || word.isBlank()) return null
        return try {
            db.rawQuery(
                "SELECT translation FROM dict WHERE LOWER(word) = ? LIMIT 1",
                arrayOf(word.lowercase(Locale.ROOT))
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDbPrefix(db: SQLiteDatabase, stem: String): Pair<String, String>? {
        return try {
            db.rawQuery(
                "SELECT word, translation FROM dict WHERE LOWER(word) LIKE ? ORDER BY LENGTH(word) ASC LIMIT 1",
                arrayOf("${stem.lowercase(Locale.ROOT)}%")
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val w = cursor.getString(0).orEmpty()
                    val t = cursor.getString(1).orEmpty()
                    if (t.isNotBlank()) w to t else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
