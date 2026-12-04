package top.qxwkstudio.travel.ui.mine

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.qxwkstudio.travel.R
import top.qxwkstudio.travel.data.LocalData
import top.qxwkstudio.travel.net.HttpException
import top.qxwkstudio.travel.data.Prefs
import top.qxwkstudio.travel.data.SyncCredentials
import top.qxwkstudio.travel.data.db.AppDatabase
import top.qxwkstudio.travel.data.SyncConflict
import top.qxwkstudio.travel.data.SyncEngine
import top.qxwkstudio.travel.data.SyncEvents
import top.qxwkstudio.travel.data.SyncScheduler
import top.qxwkstudio.travel.data.SyncApi
import top.qxwkstudio.travel.databinding.ActivitySyncBinding
import top.qxwkstudio.travel.ui.common.LocalizedActivity
import top.qxwkstudio.travel.ui.common.Palette
import top.qxwkstudio.travel.ui.common.applyEdgeToEdge
import top.qxwkstudio.travel.ui.common.notify
import top.qxwkstudio.travel.ui.common.runIo

/** 可选同步：开关、通行证登录、服务器信息。数据 push/pull 后续接入。 */
class SyncActivity : LocalizedActivity() {

    private lateinit var binding: ActivitySyncBinding
    private var showingConflict = false
    private var credentialsLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        binding = ActivitySyncBinding.inflate(layoutInflater)
        applyEdgeToEdge(binding.topBar.root, binding.scroll) {
            val focused = currentFocus ?: return@applyEdgeToEdge
            binding.scroll.post {
                focused.requestRectangleOnScreen(
                    android.graphics.Rect(0, 0, focused.width, focused.height),
                    true,
                )
            }
        }
        setContentView(binding.root)

        binding.topBar.title.setText(R.string.sync_title)
        binding.topBar.btnBack.visibility = View.VISIBLE
        binding.topBar.btnBack.setOnClickListener { finish() }

        binding.inputServer.setText(Prefs.syncServer)
        binding.btnFetchServer.setOnClickListener { loadServer(manual = true) }
        binding.btnServerHistory.setOnClickListener { showServerHistory() }
        binding.btnLogin.setOnClickListener { login() }
        binding.btnLogout.setOnClickListener { confirmLogout() }
        binding.btnSyncNow.setOnClickListener { syncNow() }
        setupAgreementCheckbox()

        render()
        loadServer()
        validateSession()
    }

    override fun onResume() {
        super.onResume()
        render()
        showNextConflict()
    }

    private fun render() {
        val loggedIn = Prefs.syncToken.isNotBlank()
        binding.textLastSync.text = if (Prefs.syncLastAt > 0L) {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(Prefs.syncLastAt))
        } else {
            getString(R.string.sync_never)
        }
        binding.textLastDetail.visibility = if (Prefs.syncLastAt > 0L) View.VISIBLE else View.GONE
        if (Prefs.syncLastAt > 0L) {
            binding.textLastDetail.text = when {
                !Prefs.syncLastOk -> getString(
                    when (Prefs.syncLastError) {
                        "auth" -> R.string.sync_error_auth
                        "network" -> R.string.sync_error_network
                        "server" -> R.string.sync_error_server
                        else -> R.string.sync_error_unknown
                    },
                )
                Prefs.syncLastPushed == 0 && Prefs.syncLastPulled == 0 && Prefs.syncLastConflicts == 0 ->
                    getString(R.string.sync_last_no_change)
                else -> getString(
                    R.string.sync_last_detail,
                    Prefs.syncLastPushed,
                    Prefs.syncLastPulled,
                    Prefs.syncLastConflicts,
                )
            }
        }
        binding.groupLogin.visibility = if (loggedIn) View.GONE else View.VISIBLE
        binding.groupAccount.visibility = if (loggedIn) View.VISIBLE else View.GONE
        binding.btnSyncNow.isEnabled = loggedIn && Prefs.syncEnabled
        if (loggedIn) {
            binding.textSyncUser.text = Prefs.syncNickname.ifBlank { getString(R.string.sync_logged_in) }
            binding.textSyncUuid.text = getString(R.string.sync_uuid, Prefs.syncUuid)
        } else if (!credentialsLoaded) {
            applySavedCredentials()
        }
    }

    private fun applySavedCredentials() {
        val saved = SyncCredentials.load(this)
        if (saved == null) {
            binding.btnLogin.setText(R.string.sync_credential_save)
            return
        }
        binding.inputAccount.setText(saved.first)
        binding.inputPassword.setText(saved.second)
        binding.btnLogin.setText(R.string.sync_one_tap_login)
        credentialsLoaded = true
    }

    /**
     * 拉一次服务器信息。
     *
     * [manual] = 用户点「获取」：额外校验/保存地址、按钮转圈，失败文案是「获取失败」；
     * 自动拉（进页面、切回前台）不打断用户，失败只提示网络问题。两种情况共用同一段解析。
     */
    /** 下拉：官方示例固定第一项，其后是最近保存过的服务器。 */
    private fun showServerHistory() {
        val example = top.qxwkstudio.travel.data.Prefs.EXAMPLE_SYNC_SERVER
        val items = (listOf(example) + top.qxwkstudio.travel.data.Prefs.syncServerHistory()).distinct()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(androidx.core.content.ContextCompat.getColor(this@SyncActivity, R.color.card))
                setStroke(
                    dp(1),
                    androidx.core.content.ContextCompat.getColor(this@SyncActivity, R.color.border),
                )
            }
            elevation = dp(8).toFloat()
        }

        lateinit var popup: android.widget.PopupWindow
        items.forEach { url ->
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            val row = android.widget.TextView(this).apply {
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = androidx.core.content.ContextCompat.getDrawable(this@SyncActivity, tv.resourceId)
                setTextColor(androidx.core.content.ContextCompat.getColor(this@SyncActivity, R.color.fg))
                text = if (url == example) {
                    val prefix = getString(R.string.sync_server_example)
                    android.text.SpannableString("$prefix  $url").apply {
                        setSpan(
                            android.text.style.ForegroundColorSpan(
                                com.google.android.material.color.MaterialColors.getColor(
                                    this@SyncActivity,
                                    com.google.android.material.R.attr.colorPrimary,
                                    0,
                                ),
                            ),
                            0,
                            prefix.length,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                } else {
                    url
                }
                setOnClickListener {
                    binding.inputServer.setText(url)
                    binding.inputServer.setSelection(binding.inputServer.text.length)
                    popup.dismiss()
                }
            }
            container.addView(
                row,
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val width = binding.inputServer.width.coerceAtLeast(dp(220))
        popup = android.widget.PopupWindow(
            container,
            width,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT),
            )
            showAsDropDown(binding.inputServer, 0, dp(6))
        }
    }

    private fun loadServer(manual: Boolean = false) {
        val server = normalizedServer()
        if (server == null) {
            if (manual) notify(R.string.sync_server_invalid)
            setServerInfo(serverName = "—", photo = "—", version = "—")
            return
        }
        if (manual) {
            Prefs.saveSyncServer(this, server)
            binding.btnFetchServer.isEnabled = false
            binding.btnFetchServer.setText(R.string.sync_fetching)
        }
        lifecycleScope.runIo({ SyncApi.server(server) }) { result ->
            if (manual) {
                binding.btnFetchServer.isEnabled = true
                binding.btnFetchServer.setText(R.string.sync_server_fetch)
            }
            val info = result.getOrNull()?.getOrNull()
            if (info == null) {
                binding.textServerName.setText(
                    if (manual) R.string.sync_server_fetch_failed else R.string.sync_network_failed,
                )
                setServerInfo(photo = "—", version = "—")
                return@runIo
            }
            binding.textServerName.text = info.serverName.ifBlank { getString(R.string.sync_server_unknown) }
            binding.textPhotoSupport.setText(
                if (info.supportsPhotoUpload) R.string.sync_photo_yes else R.string.sync_photo_no,
            )
            binding.textVersionSupport.text = versionLabel(info)
        }
    }

    private fun setServerInfo(serverName: String? = null, photo: String, version: String) {
        serverName?.let { binding.textServerName.text = it }
        binding.textPhotoSupport.text = photo
        binding.textVersionSupport.text = version
    }

    /** 服务端支持版本是一段 versionCode 区间，按「20300~20999」这种紧凑写法展示。 */
    private fun versionLabel(info: SyncApi.ServerInfo): String {
        val range = info.supportedVersions
        return if (range.size >= 2) "${range[0]}~${range[1]}" else "—"
    }

    private fun validateSession() {
        val token = Prefs.syncToken
        if (token.isBlank()) return
        lifecycleScope.runIo({ SyncApi.me(Prefs.syncServer, token) }) { result ->
            val error = result.exceptionOrNull()
            if (error != null) {
                // 只有服务端明确答 401 才算登录失效；断网 / 超时 / 5xx 只是这次没验成，
                // 清 token 会把用户平白踢回登录页
                if ((error as? HttpException)?.code == 401) {
                    // Token 过期只清 token，保留开关、同步数据和本地加密凭证。
                    Prefs.clearSyncSession(this)
                    Prefs.saveSyncResult(this, 0, 0, 0, false, "auth")
                    credentialsLoaded = false
                    SyncScheduler.cancel()
                    render()
                } else {
                    notify(R.string.sync_network_failed)
                }
                return@runIo
            }
            val session = result.getOrNull()?.getOrNull() ?: return@runIo
            Prefs.saveSyncSession(
                this, session.token, session.uuid, session.nickname, session.avatar, session.color,
            )
            render()
        }
    }

    private fun login() {
        if (!binding.checkSyncAgreement.isChecked) {
            notify(R.string.sync_agreement_required)
            return
        }
        val server = normalizedServer() ?: run {
            notify(R.string.sync_server_invalid)
            return
        }
        val account = binding.inputAccount.text?.toString()?.trim().orEmpty()
        val password = binding.inputPassword.text?.toString().orEmpty()
        if (account.isBlank() || password.isBlank()) {
            notify(R.string.sync_login_empty)
            return
        }
        Prefs.saveSyncServer(this, server)
        binding.btnLogin.isEnabled = false
        binding.btnLogin.setText(R.string.sync_logging_in)
        lifecycleScope.runIo({ SyncApi.login(server, account, password) }) { result ->
            binding.btnLogin.isEnabled = true
            binding.btnLogin.setText(
                if (credentialsLoaded) R.string.sync_one_tap_login else R.string.sync_credential_save,
            )
            val session = result.getOrNull()?.getOrNull()
            if (session == null) {
                notify(R.string.sync_login_failed, long = true)
                return@runIo
            }
            confirmLogin(session, account, password)
        }
    }

    private fun normalizedServer(): String? {
        val raw = binding.inputServer.text?.toString()?.trim().orEmpty()
            .trimEnd('/')
            .removeSuffix("/api")
        if (!raw.startsWith("https://")) return null
        return raw
    }

    private fun syncNow() {
        if (!binding.checkSyncAgreement.isChecked) {
            notify(R.string.sync_agreement_required)
            return
        }
        val server = normalizedServer() ?: run {
            notify(R.string.sync_server_invalid)
            return
        }
        Prefs.saveSyncServer(this, server)
        val token = Prefs.syncToken
        if (token.isBlank()) {
            notify(R.string.sync_login_required)
            return
        }
        binding.btnSyncNow.isEnabled = false
        binding.btnSyncNow.setText(R.string.sync_syncing)
        lifecycleScope.runIo({ SyncScheduler.runNow(this, true) }) { result ->
            binding.btnSyncNow.setText(R.string.sync_now)
            val report = result.getOrNull()?.getOrNull()
            if (report == null) {
                when {
                    Prefs.syncToken.isBlank() -> notify(R.string.sync_login_required, long = true)
                    Prefs.syncServer.isBlank() -> notify(R.string.sync_server_invalid, long = true)
                    else -> notify(R.string.sync_failed, long = true)
                }
            } else {
                notify(getString(R.string.sync_done, report.pushed, report.pulled, report.conflicts), long = true)
            }
            render()
            showNextConflict()
        }
    }

    private fun confirmLogin(session: SyncApi.Session, account: String, password: String) {
        val different = Prefs.syncUuid.isNotBlank() && Prefs.syncUuid != session.uuid
        if (!different) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sync_login_confirm_title)
                .setMessage(getString(R.string.sync_login_confirm_message, session.nickname))
                .setPositiveButton(R.string.sync_login) { _, _ -> commitLogin(session, wipeLocal = false, account, password) }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_login_confirm_title)
            .setMessage(R.string.sync_login_switch_message)
            .setPositiveButton(R.string.sync_login_keep) { _, _ -> commitLogin(session, wipeLocal = false, account, password) }
            .setNeutralButton(R.string.sync_login_wipe) { _, _ -> confirmWipeThenLogin(session, account, password) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun confirmWipeThenLogin(session: SyncApi.Session, account: String, password: String) {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.sync_wipe_warning)
            .setPositiveButton(R.string.sync_login_wipe) { _, _ -> commitLogin(session, wipeLocal = true, account, password) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun commitLogin(session: SyncApi.Session, wipeLocal: Boolean, account: String, password: String) {
        lifecycleScope.runIo({
            if (wipeLocal) LocalData.wipe(this, AppDatabase.get(this))
        }) {
            if (wipeLocal) {
                Prefs.clearSyncData(this)
                notify(R.string.sync_wipe_done, long = true)
            } else if (Prefs.syncUuid.isNotBlank() && Prefs.syncUuid != session.uuid) {
                Prefs.clearSyncData(this)
            }
            SyncScheduler.cancel()
            Prefs.saveSyncSession(
                this, session.token, session.uuid, session.nickname, session.avatar, session.color,
            )
            SyncCredentials.save(this, account, password)
            credentialsLoaded = true
            binding.inputPassword.text?.clear()
            render()
            notify(R.string.sync_login_success)
            SyncScheduler.request(500)
        }
    }

    private fun showNextConflict() {
        if (showingConflict) return
        val conflict = Prefs.syncConflicts().firstOrNull() ?: return
        showingConflict = true
        val local = conflict.localJson?.let { summary(conflict.entityType, it) } ?: getString(R.string.sync_local_deleted)
        val remote = summary(conflict.entityType, conflict.remoteJson)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_conflict_title)
            .setMessage(getString(R.string.sync_conflict_message, local, remote))
            .setPositiveButton(R.string.sync_use_local) { _, _ ->
                lifecycleScope.runIo({
                    // 与自动同步互斥：否则 sync 结束时会用启动快照覆盖用户刚做的选择
                    SyncScheduler.runExclusive {
                        SyncEngine.resolveWithLocal(AppDatabase.get(this), conflict)
                    }
                }) { ok ->
                    showingConflict = false
                    render()
                    if (ok.getOrNull() == true) SyncEvents.notifyChanged()
                    showNextConflict()
                }
            }
            .setNegativeButton(R.string.sync_use_remote) { _, _ ->
                lifecycleScope.runIo({
                    SyncScheduler.runExclusive {
                        SyncEngine.resolveWithRemote(this, AppDatabase.get(this), conflict)
                    }
                }) {
                    showingConflict = false
                    SyncEvents.notifyChanged()
                    render()
                    showNextConflict()
                }
            }
            .setNeutralButton(R.string.sync_later) { _, _ -> showingConflict = false }
            .setOnCancelListener { showingConflict = false }
            .show()
    }

    private fun summary(type: String, raw: String): String {
        val o = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return "—"
        val name = if (type == "trip") {
            o["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        } else {
            o["city_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        val at = o["client_modified_at"]?.jsonPrimitive?.contentOrNull
        return if (at != null) name + " · " + at else name
    }

    private fun confirmLogout() {
        // 不用 setItems：Material3 下选项列表没有渲染出来，弹窗只剩取消键。
        // 明确放「仅退出 / 退出并重置」两个动作，取消固定在下面。
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_logout_confirm)
            .setMessage(R.string.sync_logout_message)
            .setPositiveButton(R.string.sync_logout_keep) { _, _ -> doLogout(wipeLocal = false) }
            .setNeutralButton(R.string.sync_logout_wipe) { _, _ -> doLogout(wipeLocal = true) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun doLogout(wipeLocal: Boolean) {
        SyncScheduler.cancel()
        Prefs.clearSyncSession(this)
        // 保留数据退出时不动 revision/cursor：清掉它们会让重登变成「全量拉取 + 每条 revision 冲突」
        if (wipeLocal) Prefs.clearSyncData(this)
        Prefs.saveSyncEnabled(this, false)
        SyncCredentials.clear(this)
        credentialsLoaded = false
        binding.inputPassword.text?.clear()
        if (wipeLocal) {
            lifecycleScope.runIo({ LocalData.wipe(this, AppDatabase.get(this)) }) {
                render()
                notify(R.string.sync_wipe_done, long = true)
            }
        } else {
            render()
        }
    }

    private fun setupAgreementCheckbox() {
        val full = getString(R.string.sync_agreement_accept)
        val link = getString(R.string.sync_agreement_link)
        val spannable = android.text.SpannableString(full)
        val start = full.indexOf(link)
        if (start >= 0) {
            spannable.setSpan(
                object : android.text.style.ClickableSpan() {
                    override fun onClick(widget: View) {
                        runCatching {
                            startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    android.net.Uri.parse(SYNC_AGREEMENT_URL),
                                ),
                            )
                        }.onFailure {
                            notify(R.string.common_open_url_failed, long = true)
                        }
                    }

                    override fun updateDrawState(ds: android.text.TextPaint) {
                        ds.color = Palette.accent(this@SyncActivity)
                        ds.isUnderlineText = true
                    }
                },
                start,
                start + link.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        binding.checkSyncAgreement.text = spannable
        binding.checkSyncAgreement.movementMethod =
            android.text.method.LinkMovementMethod.getInstance()
        binding.checkSyncAgreement.isChecked = Prefs.syncAgreementAccepted
        binding.checkSyncAgreement.setOnCheckedChangeListener { _, checked ->
            Prefs.saveSyncAgreementAccepted(this, checked)
        }
    }

    companion object {
        private const val SYNC_AGREEMENT_URL = "https://travel.qxwkstudio.top/legal/sync"

        fun intent(context: android.content.Context): Intent =
            Intent(context, SyncActivity::class.java)
    }
}
