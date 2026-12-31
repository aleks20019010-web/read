package com.nightread.app.ui

import android.content.Context
import android.content.Intent
import android.text.InputType
import com.nightread.app.R
import com.nightread.app.data.BookmarkDatabase
import com.nightread.app.data.BookmarkEntity
import com.nightread.app.data.BookmarkSyncManager
import com.nightread.app.data.SyncOutboxManager
import com.nightread.app.service.ProgressSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object BookmarksItemDialogsHelper {

    fun confirmAndDeleteBookmark(
        context: Context,
        scope: CoroutineScope,
        bookmark: BookmarkEntity,
        onCancelled: () -> Unit = {}
    ) {
        GlassDialogHelper.showDialog(
            context = context,
            title = "Удалить закладку?",
            message = "Вы действительно хотите удалить эту закладку?",
            iconRes = R.drawable.ic_action_delete,
            iconTint = GlassDialogHelper.DANGER,
            positiveText = "Удалить",
            positiveDestructive = true,
            onPositive = {
                scope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val db = BookmarkDatabase.getDatabase(context)
                    BookmarkSyncManager.markDeletedKey(
                        context,
                        BookmarkSyncManager.buildSyncKey(
                            bookmark.bookTitle,
                            bookmark.charOffset,
                            bookmark.snippet
                        )
                    )
                    if (bookmark.syncUuid.isBlank()) {
                        val ensuredUuid = BookmarkSyncManager.deterministicLegacyUuid(
                            bookmark.bookTitle,
                            bookmark.charOffset,
                            bookmark.snippet
                        )
                        db.bookmarkDao().updateSyncMetadata(bookmark.id, ensuredUuid, now)
                    }
                    db.bookmarkDao().softDeleteBookmarkById(bookmark.id, now)
                    SyncOutboxManager.markBookmarksDirty(context, now, bookmark.bookSha1)
                    ProgressSyncWorker.schedulePendingSync(context)
                    withContext(Dispatchers.Main) {
                        CustomToast.show(context, "Закладка удалена")
                    }
                }
            },
            negativeText = "Отмена",
            onNegative = { onCancelled() },
            onCancel = { onCancelled() }
        )
    }

    fun showEditBookmarkDialog(
        context: Context,
        scope: CoroutineScope,
        bookmark: BookmarkEntity
    ) {
        val input = GlassDialogHelper.makeInput(
            context = context,
            initialText = bookmark.snippet,
            hint = "Текст закладки",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            singleLine = false,
            minLines = 2,
            maxLines = 5
        )

        GlassDialogHelper.showDialog(
            context = context,
            title = "Редактировать закладку",
            iconRes = R.drawable.ic_bookmark,
            contentView = input,
            positiveText = "Сохранить",
            onPositive = {
                val updatedText = input.text.toString()
                scope.launch(Dispatchers.IO) {
                    val db = BookmarkDatabase.getDatabase(context)
                    val now = System.currentTimeMillis()
                    val ensuredUuid = bookmark.syncUuid.takeIf { it.isNotBlank() }
                        ?: BookmarkSyncManager.deterministicLegacyUuid(
                            bookmark.bookTitle,
                            bookmark.charOffset,
                            bookmark.snippet
                        )
                    BookmarkSyncManager.unmarkDeletedKey(
                        context,
                        BookmarkSyncManager.buildSyncKey(
                            bookmark.bookTitle,
                            bookmark.charOffset,
                            updatedText
                        )
                    )
                    val updatedBookmark = bookmark.copy(
                        snippet = updatedText,
                        timestamp = now,
                        syncUuid = ensuredUuid,
                        updatedAt = now,
                        isDeleted = false
                    )
                    db.bookmarkDao().insertBookmark(updatedBookmark)
                    SyncOutboxManager.markBookmarksDirty(context, now, bookmark.bookSha1)
                    ProgressSyncWorker.schedulePendingSync(context)
                    withContext(Dispatchers.Main) {
                        CustomToast.show(context, "Закладка обновлена")
                    }
                }
            },
            negativeText = "Отмена"
        )
    }

    fun shareBookmark(context: Context, bookmark: BookmarkEntity) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Закладка из книги")
            val shareText = "Закладка из книги \"${bookmark.bookTitle}\" (Страница ${bookmark.pageIndex + 1}):\n\n${bookmark.snippet}"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Поделиться закладкой"))
    }
}
