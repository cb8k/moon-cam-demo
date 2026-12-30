package io.github.mooncam.app

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.Executors

/** User-reviewed Android share destination; URI and MIME claims are not trusted. */
class AgentArchiveActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var handoff: AgentHandoff
    private lateinit var preview: PhotoPreviewLoader
    private lateinit var body: LinearLayout
    private var saving = false
    private var pinnedDraftId: String? = null
    private var candidate: Uri? = null
    // Pin the target once. Do not re-read a changing "last project" after displaying it.
    private var target: AgentHandoff.Draft? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") { candidate = uri; render() }
        else if (!isFinishing && ::body.isInitialized) render()
    }

    override fun attachBaseContext(newBase: Context) {
        delegate.localNightMode = when {
            MoonAppearance.choice(newBase) == MoonAppearance.Choice.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            MoonAppearance.isDay(newBase) -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        super.attachBaseContext(MoonAppearance.withPalette(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handoff = AgentHandoff(this)
        preview = PhotoPreviewLoader(this)
        pinnedDraftId = if (intent.action == ACTION_PICK) intent.getStringExtra("moon_target_draft") else null
        target = when {
            pinnedDraftId != null -> handoff.recent().firstOrNull { it.id == pinnedDraftId }
            savedInstanceState == null -> handoff.last()
            else -> savedInstanceState.getString("target")?.let { runCatching { handoff.decode(org.json.JSONObject(it)) }.getOrNull() }
        }
        candidate = if (savedInstanceState != null) savedInstanceState.getString("candidate")?.let(Uri::parse)
            else if (intent.action == Intent.ACTION_SEND) {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
            } else null
        candidate = candidate?.takeIf { it.scheme == "content" }
        // Only the chosen image URI is consumed. Extra text or task metadata from the sender is ignored.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!saving) finish() }
        })
        val scroller = ScrollView(this).apply {
            isFillViewport = true; setBackgroundColor(getColor(R.color.chrome_bg))
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(body) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(23) + i.left, dp(15) + i.top, dp(23) + i.right, dp(22) + i.bottom)
            insets
        }
        scroller.addView(body)
        setContentView(scroller)
        WindowInsetsControllerCompat(window, scroller).apply {
            val light = MoonAppearance.isDay(this@AgentArchiveActivity)
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        render()
        if (savedInstanceState == null && intent.action == ACTION_PICK && target != null)
            picker.launch(arrayOf("image/jpeg", "image/png"))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("target", target?.let { handoff.encode(it).toString() })
        outState.putString("candidate", candidate?.toString())
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
    private fun label(s: String, size: Float, dim: Boolean = false) = TextView(this).apply {
        text = MoonI18n.tr(this, s); textSize = size
        setTextColor(getColor(if (dim) R.color.muted_white else R.color.chrome_fg))
    }
    private fun put(v: View, margin: Int = 0, height: Int = -2) {
        body.addView(v, LinearLayout.LayoutParams(-1, height).apply { topMargin = dp(margin) })
    }
    private fun action(name: String, run: () -> Unit) = label(name, 14f).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setBackgroundResource(R.drawable.moon_mode_outline)
        isFocusable = true
        setOnClickListener { run() }
    }

    private fun render() {
        body.removeAllViews()
        val draft = target
        val incoming = candidate
        put(label(MoonI18n.tr(this, "外部成片"), 11f, true).apply { letterSpacing = .19f })
        put(label(MoonI18n.tr(this, "导入成片"), 27f).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }, 4)
        if (draft == null) {
            put(label(MoonI18n.tr(this, "还没有待归档的照片。请先在 Moon 打开照片，点「AI 冲洗」并发送到外部应用。"), 14f, true), 20)
            put(action(MoonI18n.tr(this, "返回")) { finish() }, 20)
            return
        }
        if (incoming == null) {
            put(label(MoonI18n.tr(this, "选择一张由 Agent 保存的 PNG 或 JPEG。"), 14f, true), 18)
            put(action(MoonI18n.tr(this, "选择成片")) { picker.launch(arrayOf("image/jpeg", "image/png")) }, 18)
            put(action(MoonI18n.tr(this, "返回")) { finish() }, 12)
            return
        }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = MoonI18n.tr(this, "待归档成片") }
        put(image, 14, dp((resources.configuration.screenHeightDp * .34).toInt().coerceIn(135, 280)))
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundResource(R.drawable.moon_mode_outline)
        }
        val original = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = MoonI18n.tr(this, "实际提交的照片") }
        row.addView(original, LinearLayout.LayoutParams(dp(61), dp(53)).apply { marginEnd = dp(12) })
        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(MoonI18n.tr(this, "保存到这个照片项目"), 14f))
            addView(label(draft.title.ifBlank { "未记录配方" }, 12f, true))
        }
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        put(row, 13)
        val recent = handoff.recent()
        if (pinnedDraftId == null && recent.size > 1) put(action(MoonI18n.tr(this, "换归档目标")) {
            if (!saving) {
                val labels = recent.map {
                    val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                        java.text.DateFormat.SHORT).format(java.util.Date(it.time))
                    "${it.title} · $time"
                }
                androidx.appcompat.app.AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "选择待归档项目"))
                    .setItems(labels.toTypedArray()) { _, index -> target = recent[index]; render() }
                    .setNegativeButton(MoonI18n.tr(this, "取消"), null).show()
            }
        }, 6)
        val status = label(MoonI18n.tr(this, "另存为 AI 版本，不覆盖原片。"), 12f, true)
        put(status, 12)
        val save = action(MoonI18n.tr(this, "保存为新版本")) {
            if (saving) return@action
            saving = true
            status.text = MoonI18n.tr(this, "正在归档…")
            executor.execute {
                val result = runCatching { handoff.archive(incoming, draft) }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    saving = false
                    result.onSuccess { savedUri ->
                        if (pinnedDraftId != null) setResult(RESULT_OK, Intent().setData(savedUri))
                        handoff.forget(draft.id)
                        showMoonNotice(MoonI18n.tr(this, "成片已另存为新版本"))
                        finish()
                    }.onFailure {
                        status.text = MoonI18n.tr(this, "无法归档。请检查原片还在、成片为 PNG/JPEG 且小于 32 MB。")
                    }
                }
            }
        }.apply { isEnabled = false; alpha = .45f }
        put(save, 18)
        put(label(MoonI18n.tr(this, "取消"), 14f, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); isFocusable = true
            setOnClickListener { if (!saving) finish() }
        }, 4)
        var loaded = false
        var found = false
        fun update() {
            save.isEnabled = loaded && found && incoming != draft.source && incoming != draft.project
            save.alpha = if (save.isEnabled) 1f else .45f
            if (incoming == draft.source || incoming == draft.project) status.text = MoonI18n.tr(this, "这张已经在项目里，请选择 Agent 生成的新成片。")
        }
        put(action(MoonI18n.tr(this, "换一张成片")) { if (!saving) picker.launch(arrayOf("image/jpeg", "image/png")) }, 6)
        preview.show(image, incoming, 720, false) {
            loaded = it
            if (!it) status.text = MoonI18n.tr(this, "成片无法预览，请换一张 PNG 或 JPEG。")
            update()
        }
        preview.show(original, draft.source, 180, true) {
            found = it
            if (!it) status.text = MoonI18n.tr(this, "目标项目无法读取，请返回相册重新选择。")
            update()
        }
    }

    override fun onDestroy() {
        if (::preview.isInitialized) preview.close()
        executor.shutdown()
        super.onDestroy()
    }

    internal companion object {
        const val ACTION_PICK = "io.github.mooncam.app.PICK_AGENT_RESULT"
    }
}
