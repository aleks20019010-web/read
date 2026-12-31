package com.nightread.app.data

/**
 * Результат слияния заметок и закладок одной книги (удалённых, legacy и локальных).
 */
internal data class BookMetaMergeResult(
    val notesToUpsert: List<NoteEntity>,
    val bookmarksToUpsert: List<BookmarkEntity>,
    val mergedNotes: Map<String, NoteSyncPayload>,
    val mergedBookmarks: Map<String, BookmarkSyncPayload>,
    val downloadedCount: Int,
    val uploadedCount: Int,
    val bookNeedsUpload: Boolean
)

/**
 * Чистая логика дедупликации и слияния заметок и закладок по книге.
 */
internal object CloudBookMetaMergeHelper {

    fun mergeBookMeta(
        syncKey: String,
        remoteBundle: BookMetaBundlePayload?,
        localNotes: List<NoteEntity>,
        localBookmarks: List<BookmarkEntity>,
        legacyNotes: List<NoteSyncPayload>,
        legacyBookmarks: List<BookmarkSyncPayload>,
        deletedNoteKeys: Set<String>,
        deletedBookmarkKeys: Set<String>,
        tombstoneCutoff: Long,
        resolveLocalSha1: (rawBookId: String, title: String, syncKey: String) -> String
    ): BookMetaMergeResult {
        val notesToUpsert = mutableListOf<NoteEntity>()
        val bookmarksToUpsert = mutableListOf<BookmarkEntity>()
        var downloadedCount = 0
        var uploadedCount = 0
        var bookNeedsUpload = legacyNotes.isNotEmpty() || legacyBookmarks.isNotEmpty()

        // 1) Deduplicate incoming remote + legacy notes for this book
        val incomingNotesByUuid = LinkedHashMap<String, NoteSyncPayload>()
        for (r in (remoteBundle?.notes.orEmpty() + legacyNotes)) {
            val rUuid = r.syncUuid.ifBlank {
                NoteManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
            }
            val rUpd = maxOf(r.updatedAt, r.timestamp)
            val delKey = NoteManager.buildSyncKey(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
            val normalized = r.copy(
                syncKey = syncKey,
                syncUuid = rUuid,
                updatedAt = rUpd,
                isDeleted = r.isDeleted || (!r.isDeleted && r.syncUuid.isBlank() && delKey in deletedNoteKeys)
            )
            val prev = incomingNotesByUuid[rUuid]
            if (prev == null || normalized.updatedAt > prev.updatedAt || (normalized.isDeleted && !prev.isDeleted && normalized.updatedAt >= prev.updatedAt)) {
                incomingNotesByUuid[rUuid] = normalized
            }
        }

        // 2) Merge notes with local DB
        val localNoteByUuid = HashMap<String, NoteEntity>(localNotes.size)
        val localNoteByLegacyUuid = HashMap<String, NoteEntity>(localNotes.size)
        val localNoteByIdentity = HashMap<String, NoteEntity>(localNotes.size)
        for (ln in localNotes) {
            localNoteByUuid[ln.syncUuid] = ln
            localNoteByLegacyUuid[NoteManager.deterministicLegacyUuid(ln.bookTitle, ln.charOffset, ln.selectedText, ln.noteText)] = ln
            localNoteByIdentity[NoteManager.buildContentIdentityKey(ln.bookTitle, ln.charOffset, ln.selectedText, ln.noteText)] = ln
        }

        val mergedNoteMap = LinkedHashMap<String, NoteSyncPayload>()
        val consumedLocalNoteUuids = HashSet<String>()

        for ((rUuid, r) in incomingNotesByUuid) {
            val rLegacyUuid = NoteManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
            val rIdentity = NoteManager.buildContentIdentityKey(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
            val matchedLocal = localNoteByUuid[rUuid]
                ?: localNoteByLegacyUuid[rUuid]
                ?: localNoteByUuid[rLegacyUuid]
                ?: localNoteByIdentity[rIdentity]

            if (matchedLocal == null) {
                if (!r.isDeleted) {
                    val resolvedBookId = resolveLocalSha1(r.bookId, r.bookTitle, syncKey)
                    notesToUpsert.add(
                        NoteEntity(
                            bookId = resolvedBookId,
                            bookTitle = r.bookTitle,
                            selectedText = r.selectedText,
                            noteText = r.noteText,
                            charOffset = r.charOffset,
                            timestamp = r.timestamp,
                            locatorJson = r.locatorJson,
                            color = r.color,
                            syncUuid = rUuid,
                            updatedAt = maxOf(r.updatedAt, r.timestamp),
                            isDeleted = false,
                            anchorSnippet = r.anchorSnippet
                        )
                    )
                    downloadedCount++
                    mergedNoteMap[rUuid] = r
                } else if (r.updatedAt >= tombstoneCutoff) {
                    mergedNoteMap[rUuid] = r
                } else {
                    bookNeedsUpload = true
                }
            } else {
                consumedLocalNoteUuids.add(matchedLocal.syncUuid)
                val localUpd = maxOf(matchedLocal.updatedAt, matchedLocal.timestamp)
                val remoteUpd = maxOf(r.updatedAt, r.timestamp)
                val canonicalUuid = if (matchedLocal.syncUuid == rUuid) {
                    rUuid
                } else if (r.syncUuid.isNotBlank() && (remoteUpd >= localUpd || matchedLocal.syncUuid.isBlank())) {
                    r.syncUuid
                } else {
                    matchedLocal.syncUuid
                }
                if (canonicalUuid != matchedLocal.syncUuid || canonicalUuid != rUuid) {
                    bookNeedsUpload = true
                }

                val remoteWins = remoteUpd > localUpd ||
                    (remoteUpd == localUpd && r.isDeleted && !matchedLocal.isDeleted)

                if (remoteWins) {
                    if (!r.isDeleted || !matchedLocal.isDeleted || matchedLocal.syncUuid != canonicalUuid) {
                        notesToUpsert.add(
                            matchedLocal.copy(
                                selectedText = r.selectedText.ifBlank { matchedLocal.selectedText },
                                noteText = r.noteText,
                                charOffset = r.charOffset,
                                timestamp = r.timestamp,
                                locatorJson = r.locatorJson ?: matchedLocal.locatorJson,
                                color = r.color,
                                syncUuid = canonicalUuid,
                                updatedAt = remoteUpd,
                                isDeleted = r.isDeleted,
                                anchorSnippet = r.anchorSnippet.ifBlank { matchedLocal.anchorSnippet }
                            )
                        )
                        if (!r.isDeleted && matchedLocal.isDeleted) downloadedCount++
                    }
                    if (!r.isDeleted || remoteUpd >= tombstoneCutoff) {
                        mergedNoteMap[canonicalUuid] = r.copy(syncUuid = canonicalUuid, updatedAt = remoteUpd)
                    }
                } else {
                    if (matchedLocal.syncUuid != canonicalUuid) {
                        notesToUpsert.add(matchedLocal.copy(syncUuid = canonicalUuid))
                    }
                    if (localUpd > remoteUpd || matchedLocal.isDeleted != r.isDeleted ||
                        matchedLocal.noteText != r.noteText || matchedLocal.color != r.color ||
                        r.syncUuid.isBlank()
                    ) {
                        bookNeedsUpload = true
                    }
                    if (!matchedLocal.isDeleted || localUpd >= tombstoneCutoff) {
                        mergedNoteMap[canonicalUuid] = matchedLocal.toSyncPayload(syncKey, canonicalUuid, localUpd)
                    }
                }
            }
        }

        for (ln in localNotes) {
            if (ln.syncUuid in consumedLocalNoteUuids) continue
            val localUpd = maxOf(ln.updatedAt, ln.timestamp)
            if (ln.isDeleted && localUpd < tombstoneCutoff) continue
            bookNeedsUpload = true
            uploadedCount++
            mergedNoteMap[ln.syncUuid] = ln.toSyncPayload(syncKey, ln.syncUuid, localUpd)
        }

        // 3) Deduplicate incoming remote + legacy bookmarks for this book
        val incomingBmsByUuid = LinkedHashMap<String, BookmarkSyncPayload>()
        for (r in (remoteBundle?.bookmarks.orEmpty() + legacyBookmarks)) {
            val rUuid = r.syncUuid.ifBlank {
                BookmarkSyncManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.snippet)
            }
            val rUpd = maxOf(r.updatedAt, r.timestamp)
            val delKey = BookmarkSyncManager.buildSyncKey(r.bookTitle, r.charOffset, r.snippet)
            val normalized = r.copy(
                syncKey = syncKey,
                syncUuid = rUuid,
                updatedAt = rUpd,
                isDeleted = r.isDeleted || (!r.isDeleted && r.syncUuid.isBlank() && delKey in deletedBookmarkKeys)
            )
            val prev = incomingBmsByUuid[rUuid]
            if (prev == null || normalized.updatedAt > prev.updatedAt || (normalized.isDeleted && !prev.isDeleted && normalized.updatedAt >= prev.updatedAt)) {
                incomingBmsByUuid[rUuid] = normalized
            }
        }

        val localBmByUuid = HashMap<String, BookmarkEntity>(localBookmarks.size)
        val localBmByLegacyUuid = HashMap<String, BookmarkEntity>(localBookmarks.size)
        val localBmByIdentity = HashMap<String, BookmarkEntity>(localBookmarks.size)
        for (lb in localBookmarks) {
            localBmByUuid[lb.syncUuid] = lb
            localBmByLegacyUuid[BookmarkSyncManager.deterministicLegacyUuid(lb.bookTitle, lb.charOffset, lb.snippet)] = lb
            localBmByIdentity[BookmarkSyncManager.buildSyncKey(lb.bookTitle, lb.charOffset, lb.snippet)] = lb
        }

        val mergedBmMap = LinkedHashMap<String, BookmarkSyncPayload>()
        val consumedLocalBmUuids = HashSet<String>()

        for ((rUuid, r) in incomingBmsByUuid) {
            val rLegacyUuid = BookmarkSyncManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.snippet)
            val rIdentity = BookmarkSyncManager.buildSyncKey(r.bookTitle, r.charOffset, r.snippet)
            val matchedLocal = localBmByUuid[rUuid]
                ?: localBmByLegacyUuid[rUuid]
                ?: localBmByUuid[rLegacyUuid]
                ?: localBmByIdentity[rIdentity]

            if (matchedLocal == null) {
                if (!r.isDeleted) {
                    val resolvedBookSha1 = resolveLocalSha1(r.bookSha1, r.bookTitle, syncKey)
                    bookmarksToUpsert.add(
                        BookmarkEntity(
                            bookSha1 = resolvedBookSha1,
                            bookTitle = r.bookTitle,
                            charOffset = r.charOffset,
                            pageIndex = r.pageIndex,
                            snippet = r.snippet,
                            timestamp = r.timestamp,
                            syncUuid = rUuid,
                            updatedAt = maxOf(r.updatedAt, r.timestamp),
                            isDeleted = false,
                            anchorSnippet = r.anchorSnippet
                        )
                    )
                    downloadedCount++
                    mergedBmMap[rUuid] = r
                } else if (r.updatedAt >= tombstoneCutoff) {
                    mergedBmMap[rUuid] = r
                } else {
                    bookNeedsUpload = true
                }
            } else {
                consumedLocalBmUuids.add(matchedLocal.syncUuid)
                val localUpd = maxOf(matchedLocal.updatedAt, matchedLocal.timestamp)
                val remoteUpd = maxOf(r.updatedAt, r.timestamp)
                val canonicalUuid = if (matchedLocal.syncUuid == rUuid) {
                    rUuid
                } else if (r.syncUuid.isNotBlank() && (remoteUpd >= localUpd || matchedLocal.syncUuid.isBlank())) {
                    r.syncUuid
                } else {
                    matchedLocal.syncUuid
                }
                if (canonicalUuid != matchedLocal.syncUuid || canonicalUuid != rUuid) {
                    bookNeedsUpload = true
                }

                val remoteWins = remoteUpd > localUpd ||
                    (remoteUpd == localUpd && r.isDeleted && !matchedLocal.isDeleted)

                if (remoteWins) {
                    if (!r.isDeleted || !matchedLocal.isDeleted || matchedLocal.syncUuid != canonicalUuid) {
                        bookmarksToUpsert.add(
                            matchedLocal.copy(
                                charOffset = r.charOffset,
                                pageIndex = r.pageIndex,
                                snippet = r.snippet.ifBlank { matchedLocal.snippet },
                                timestamp = r.timestamp,
                                syncUuid = canonicalUuid,
                                updatedAt = remoteUpd,
                                isDeleted = r.isDeleted,
                                anchorSnippet = r.anchorSnippet.ifBlank { matchedLocal.anchorSnippet }
                            )
                        )
                        if (!r.isDeleted && matchedLocal.isDeleted) downloadedCount++
                    }
                    if (!r.isDeleted || remoteUpd >= tombstoneCutoff) {
                        mergedBmMap[canonicalUuid] = r.copy(syncUuid = canonicalUuid, updatedAt = remoteUpd)
                    }
                } else {
                    if (matchedLocal.syncUuid != canonicalUuid) {
                        bookmarksToUpsert.add(matchedLocal.copy(syncUuid = canonicalUuid))
                    }
                    if (localUpd > remoteUpd || matchedLocal.isDeleted != r.isDeleted ||
                        matchedLocal.snippet != r.snippet || r.syncUuid.isBlank()
                    ) {
                        bookNeedsUpload = true
                    }
                    if (!matchedLocal.isDeleted || localUpd >= tombstoneCutoff) {
                        mergedBmMap[canonicalUuid] = matchedLocal.toSyncPayload(syncKey, canonicalUuid, localUpd)
                    }
                }
            }
        }

        for (lb in localBookmarks) {
            if (lb.syncUuid in consumedLocalBmUuids) continue
            val localUpd = maxOf(lb.updatedAt, lb.timestamp)
            if (lb.isDeleted && localUpd < tombstoneCutoff) continue
            bookNeedsUpload = true
            uploadedCount++
            mergedBmMap[lb.syncUuid] = lb.toSyncPayload(syncKey, lb.syncUuid, localUpd)
        }

        return BookMetaMergeResult(
            notesToUpsert = notesToUpsert,
            bookmarksToUpsert = bookmarksToUpsert,
            mergedNotes = mergedNoteMap,
            mergedBookmarks = mergedBmMap,
            downloadedCount = downloadedCount,
            uploadedCount = uploadedCount,
            bookNeedsUpload = bookNeedsUpload
        )
    }

    private fun NoteEntity.toSyncPayload(
        syncKey: String,
        syncUuid: String,
        updatedAt: Long
    ): NoteSyncPayload = NoteSyncPayload(
        syncKey = syncKey,
        bookId = bookId,
        bookTitle = bookTitle,
        selectedText = selectedText,
        noteText = noteText,
        charOffset = charOffset,
        timestamp = timestamp,
        locatorJson = locatorJson,
        color = color,
        syncUuid = syncUuid,
        updatedAt = updatedAt,
        isDeleted = isDeleted,
        anchorSnippet = anchorSnippet
    )

    private fun BookmarkEntity.toSyncPayload(
        syncKey: String,
        syncUuid: String,
        updatedAt: Long
    ): BookmarkSyncPayload = BookmarkSyncPayload(
        syncKey = syncKey,
        bookSha1 = bookSha1,
        bookTitle = bookTitle,
        charOffset = charOffset,
        pageIndex = pageIndex,
        snippet = snippet,
        timestamp = timestamp,
        syncUuid = syncUuid,
        updatedAt = updatedAt,
        isDeleted = isDeleted,
        anchorSnippet = anchorSnippet
    )
}
