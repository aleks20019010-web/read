package com.nightread.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.nightread.app.R
import com.nightread.app.data.DiscoveredWebDavServer
import com.nightread.app.data.KaraDavConfig
import com.nightread.app.data.KaraDavDiscoveryHelper
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncNetworkChecker
import com.nightread.app.data.SyncProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Диалог настройки и проверки подключения KaraDAV (WebDAV).
 */
internal object KaraDavConfigDialogHelper {
    fun showKaraDavConfigDialog(
        fragment: Fragment,
        onActiveDialogChanged: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        onConfigured: () -> Unit
    ) {
        val ctx = fragment.context ?: return
        val current = KaraDavManager.getConfig(ctx)
        val density = fragment.resources.displayMetrics.density
        val smallGap = (10 * density).toInt()

        val textSecondary = GlassDialogHelper.TEXT_SECONDARY
        val goldColor = GlassDialogHelper.GOLD

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun addFieldLabel(label: String, topMargin: Int = smallGap): TextView {
            return TextView(ctx).apply {
                text = label
                textSize = 12f
                setTextColor(textSecondary)
                setPadding(0, topMargin, 0, (4 * density).toInt())
            }.also { container.addView(it) }
        }

        fun makeInput(initialValue: String, hintText: String, inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT): EditText {
            return GlassDialogHelper.makeInput(
                context = ctx,
                initialText = initialValue,
                hint = hintText,
                inputTypeFlags = inputTypeFlags,
                singleLine = true
            ).also { container.addView(it) }
        }

        addFieldLabel("Адрес сервера KaraDAV (URL)", topMargin = 0)
        val etUrl = makeInput(
            initialValue = current.serverUrl,
            hintText = "http://192.168.1.100:8080",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        TextView(ctx).apply {
            text = "Укажите IP и порт ПК в домашней сети Wi-Fi/LAN или нажмите «Найти сервер»"
            textSize = 11f
            setTextColor(textSecondary)
            setPadding(0, (4 * density).toInt(), 0, 0)
        }.also { container.addView(it) }

        val btnDiscover = MaterialButton(
            ctx,
            null,
            com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = "Найти сервер в сети"
            isAllCaps = false
            setTextColor(goldColor)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
        }
        container.addView(btnDiscover)

        val txtDiscoverStatus = TextView(ctx).apply {
            textSize = 12f
            setTextColor(textSecondary)
            visibility = View.GONE
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        container.addView(txtDiscoverStatus)

        val discoveredListContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        container.addView(discoveredListContainer)

        addFieldLabel("Папка на сервере")
        val etFolder = makeInput(
            initialValue = current.syncFolder.ifBlank { "/Books" },
            hintText = "/Books"
        )

        addFieldLabel("Логин (если требуется)")
        val etUser = makeInput(
            initialValue = current.username,
            hintText = "Оставьте пустым для анонимного доступа"
        )

        addFieldLabel("Пароль (если требуется)")
        val etPass = makeInput(
            initialValue = current.password,
            hintText = "Пароль",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )

        val cbInsecureSsl = CheckBox(ctx).apply {
            text = "Разрешить самоподписанный HTTPS (SSL)"
            isChecked = current.allowInsecureSsl
            setPadding(0, smallGap, 0, 0)
        }.also { GlassDialogHelper.styleCheckBox(it) }
        container.addView(cbInsecureSsl)

        val txtTestResult = TextView(ctx).apply {
            textSize = 13f
            visibility = View.GONE
            setPadding(0, smallGap, 0, (4 * density).toInt())
        }
        container.addView(txtTestResult)

        val btnTest = MaterialButton(
            ctx,
            null,
            com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = fragment.getString(R.string.sync_karadav_btn_test)
            isAllCaps = false
            setTextColor(goldColor)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        }
        container.addView(btnTest)

        val scrollView = NestedScrollView(ctx).apply {
            addView(container)
        }
        scrollView.post {
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.56f).toInt()
            if (scrollView.height > maxH) {
                scrollView.layoutParams = scrollView.layoutParams.apply { height = maxH }
            }
        }

        fun collectConfig(): KaraDavConfig {
            return KaraDavConfig(
                serverUrl = etUrl.text.toString().trim(),
                username = etUser.text.toString().trim(),
                password = etPass.text.toString(),
                syncFolder = etFolder.text.toString().trim().ifEmpty { "/Books" },
                allowInsecureSsl = cbInsecureSsl.isChecked
            )
        }

        var discoveryJob: Job? = null
        val foundServers = mutableListOf<DiscoveredWebDavServer>()
        var userPickedServer = false

        fun applyDiscoveredServer(server: DiscoveredWebDavServer) {
            etUrl.setText(server.url)
            etUrl.setSelection(server.url.length)
            txtDiscoverStatus.visibility = View.VISIBLE
            txtDiscoverStatus.setTextColor(GlassDialogHelper.SUCCESS)
            val authHint = if (server.requiresAuth) " (нужен логин/пароль)" else ""
            val httpsHint = if (server.isHttps) " • проверьте SSL при необходимости" else ""
            txtDiscoverStatus.text = "Подставлен адрес: ${server.url}$authHint$httpsHint"
        }

        fun rebuildDiscoveredList() {
            discoveredListContainer.removeAllViews()
            if (foundServers.size <= 1) {
                discoveredListContainer.visibility = View.GONE
                return
            }
            discoveredListContainer.visibility = View.VISIBLE
            TextView(ctx).apply {
                text = "Найденные серверы (нажмите для выбора):"
                textSize = 11f
                setTextColor(textSecondary)
                setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
            }.also { discoveredListContainer.addView(it) }

            for (server in foundServers) {
                val authTag = if (server.requiresAuth) " • авторизация" else ""
                MaterialButton(
                    ctx,
                    null,
                    com.google.android.material.R.attr.borderlessButtonStyle
                ).apply {
                    text = "${server.name}\n${server.url}$authTag"
                    isAllCaps = false
                    textSize = 12f
                    gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                    setTextColor(goldColor)
                    backgroundTintList = ColorStateList.valueOf(Color.argb(36, 229, 192, 123))
                    cornerRadius = (10 * density).toInt()
                    setPadding(
                        (12 * density).toInt(),
                        (8 * density).toInt(),
                        (12 * density).toInt(),
                        (8 * density).toInt()
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (6 * density).toInt()
                    }
                    setOnClickListener {
                        userPickedServer = true
                        applyDiscoveredServer(server)
                    }
                }.also { discoveredListContainer.addView(it) }
            }
        }

        fun stopDiscovery(resetLabel: Boolean = true) {
            discoveryJob?.cancel()
            discoveryJob = null
            if (resetLabel) {
                btnDiscover.text = "Найти сервер в сети"
            }
        }

        fun startDiscovery(autoFillFirstIfEmpty: Boolean) {
            stopDiscovery(resetLabel = false)
            if (!SyncNetworkChecker(ctx).isLocalOrInternetConnected()) {
                txtDiscoverStatus.visibility = View.VISIBLE
                txtDiscoverStatus.setTextColor(GlassDialogHelper.DANGER)
                txtDiscoverStatus.text = "Подключитесь к Wi-Fi или локальной сети для поиска"
                btnDiscover.text = "Найти сервер в сети"
                return
            }
            foundServers.clear()
            discoveredListContainer.removeAllViews()
            discoveredListContainer.visibility = View.GONE
            txtDiscoverStatus.visibility = View.VISIBLE
            txtDiscoverStatus.setTextColor(textSecondary)
            txtDiscoverStatus.text = "Поиск WebDAV-серверов в локальной сети..."
            btnDiscover.text = "Остановить поиск"
            userPickedServer = false
            var autoFilledConfirmed = false

            discoveryJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
                val results = KaraDavDiscoveryHelper.discoverServers(
                    context = ctx,
                    onServerFound = { server ->
                        fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                            if (!fragment.isAdded || discoveryJob == null) return@launch
                            if (foundServers.none { it.url.equals(server.url, ignoreCase = true) }) {
                                foundServers.add(server)
                                rebuildDiscoveredList()
                                if (!autoFilledConfirmed && !userPickedServer && server.isConfirmedDav && etUrl.text.isNullOrBlank()) {
                                    autoFilledConfirmed = true
                                    applyDiscoveredServer(server)
                                } else {
                                    txtDiscoverStatus.visibility = View.VISIBLE
                                    txtDiscoverStatus.setTextColor(GlassDialogHelper.SUCCESS)
                                    txtDiscoverStatus.text = "Найдено серверов: ${foundServers.size} (поиск продолжается...)"
                                }
                            }
                        }
                    }
                )
                if (!fragment.isAdded) return@launch
                discoveryJob = null
                btnDiscover.text = "Найти сервер в сети"
                if (results.isEmpty()) {
                    txtDiscoverStatus.visibility = View.VISIBLE
                    txtDiscoverStatus.setTextColor(textSecondary)
                    txtDiscoverStatus.text = "Серверы не найдены. Убедитесь, что KaraDAV запущен и телефон в той же сети Wi-Fi."
                } else {
                    foundServers.clear()
                    foundServers.addAll(results)
                    rebuildDiscoveredList()
                    val best = results.first()
                    if (!userPickedServer && (etUrl.text.isNullOrBlank() || (autoFillFirstIfEmpty && best.isConfirmedDav) || (results.size == 1 && best.isConfirmedDav))) {
                        applyDiscoveredServer(best)
                    } else if (results.size > 1) {
                        txtDiscoverStatus.visibility = View.VISIBLE
                        txtDiscoverStatus.setTextColor(GlassDialogHelper.SUCCESS)
                        txtDiscoverStatus.text = "Найдено серверов: ${results.size}. Выберите нужный ниже."
                    }
                }
            }
        }

        btnDiscover.setOnClickListener {
            if (discoveryJob != null) {
                stopDiscovery()
                txtDiscoverStatus.visibility = View.VISIBLE
                txtDiscoverStatus.setTextColor(textSecondary)
                txtDiscoverStatus.text = if (foundServers.isEmpty()) "Поиск остановлен" else "Найдено серверов: ${foundServers.size}"
            } else {
                startDiscovery(autoFillFirstIfEmpty = true)
            }
        }

        btnTest.setOnClickListener {
            stopDiscovery()
            val testCfg = collectConfig()
            txtTestResult.visibility = View.VISIBLE
            txtTestResult.setTextColor(textSecondary)
            txtTestResult.text = "Проверка подключения..."
            btnTest.isEnabled = false
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                val res = KaraDavManager.testConnection(testCfg, ctx)
                if (!fragment.isAdded) return@launch
                btnTest.isEnabled = true
                txtTestResult.text = res.message
                txtTestResult.setTextColor(
                    if (res.success) GlassDialogHelper.SUCCESS else GlassDialogHelper.DANGER
                )
            }
        }

        dismissActiveDialog()
        val dialog = GlassDialogHelper.showDialog(
            context = ctx,
            title = "Настройка KaraDAV (WebDAV)",
            iconRes = R.drawable.ic_cloud_sync,
            contentView = scrollView,
            wrapContentInCard = true,
            positiveText = "Сохранить",
            positiveAutoDismiss = false,
            onPositive = { dlg ->
                stopDiscovery()
                val cfg = collectConfig()
                val normalizedUrl = KaraDavManager.normalizeServerUrl(cfg.serverUrl)
                if (normalizedUrl.isBlank()) {
                    txtTestResult.visibility = View.VISIBLE
                    txtTestResult.setTextColor(GlassDialogHelper.DANGER)
                    txtTestResult.text = "Введите адрес сервера KaraDAV"
                    return@showDialog
                }
                KaraDavManager.saveConfig(ctx, cfg)
                if (SettingsManager.isKaraDavAutoSyncEnabled(ctx)) {
                    com.nightread.app.service.AutoSyncScheduler.scheduleAutoSync(
                        context = ctx,
                        forceReplace = true,
                        targetProvider = SyncProvider.KARADAV,
                        resetFromUserChange = false
                    )
                }
                CustomToast.show(ctx, "Настройки KaraDAV сохранены")
                dlg.dismiss()
                onConfigured()
            },
            negativeText = "Отмена"
        )
        dialog.setOnDismissListener {
            stopDiscovery(resetLabel = false)
        }
        onActiveDialogChanged(dialog)

        if (current.serverUrl.isBlank()) {
            startDiscovery(autoFillFirstIfEmpty = true)
        }
    }

    fun testSavedKaraDavConnection(
        fragment: Fragment,
        btnKaraDavTest: Button,
        onOpenConfig: () -> Unit
    ) {
        val ctx = fragment.context ?: return
        val cfg = KaraDavManager.getConfig(ctx)
        if (!cfg.isConfigured) {
            onOpenConfig()
            return
        }
        if (!SyncNetworkChecker(ctx).isLocalOrInternetConnected()) {
            CustomToast.show(ctx, "Нет подключения к сети Wi-Fi / LAN")
            return
        }
        btnKaraDavTest.isEnabled = false
        btnKaraDavTest.text = "Проверка..."
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val res = KaraDavManager.testConnection(cfg, ctx)
            if (!fragment.isAdded) return@launch
            btnKaraDavTest.isEnabled = true
            btnKaraDavTest.text = fragment.getString(R.string.sync_karadav_btn_test)
            CustomToast.show(ctx, res.message)
        }
    }

}
