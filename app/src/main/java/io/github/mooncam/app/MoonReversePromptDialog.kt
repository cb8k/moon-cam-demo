package io.github.mooncam.app

import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.IOException
import java.util.concurrent.Executors
import okhttp3.Call

internal class MoonReversePromptDialog(
    private val activity: AppCompatActivity,
    private val store: GradePresetStore,
    private val initialText: String?,
    private val restored: MoonPromptIntake.Draft?,
    private val pick: () -> Unit,
    private val onLocate: (GradePreset) -> Unit,
    private val onSaved: (GradePreset) -> Unit,
    private val onDismiss: () -> Unit
) {
    private val dark = Color.rgb(20, 21, 24)
    private val surface = Color.rgb(34, 35, 39)
    private val light = Color.rgb(245, 245, 245)
    private val muted = Color.rgb(165, 165, 165)
    private val accent = Color.rgb(245, 245, 245)
    private val executor = Executors.newSingleThreadExecutor()
    private val dialog = ComponentDialog(activity)
    private lateinit var scroll: ScrollView
    private lateinit var sheet: LinearLayout
    private lateinit var image: ImageView
    private lateinit var notice: TextView
    private lateinit var choose: TextView
    private lateinit var submit: TextView
    private lateinit var textTab: TextView
    private lateinit var photoTab: TextView
    private lateinit var photoContent: LinearLayout
    private lateinit var paste: TextView
    private lateinit var name: EditText
    private lateinit var prompt: EditText
    private lateinit var save: TextView
    private var reverse = false
    private var busy = false
    private var choosing = false
    private var reference: Bitmap? = null
    @Volatile private var disposed = false
    @Volatile private var activeCall: Call? = null

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
            isFocusableInTouchMode = true
        }
        val header = row()
        val close = label("‹", 31f).apply {
            contentDescription = MoonI18n.tr(activity, "返回")
            gravity = Gravity.CENTER
            setOnClickListener { leave() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(label(MoonI18n.tr(activity, "导入提示词"), 19f, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(View(activity), LinearLayout.LayoutParams(dp(48), dp(48)))
        sheet.addView(header)
        scroll = ScrollView(activity).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER }
        val contents = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(12))
        }
        scroll.addView(contents)
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val tabs = row().apply { background = block(surface, 15); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        textTab = button(MoonI18n.tr(activity, "粘贴文字")) { setTab(false) }
        photoTab = button(MoonI18n.tr(activity, "从图提取")) { setTab(true) }
        tabs.addView(textTab, LinearLayout.LayoutParams(0, dp(42), 1f))
        tabs.addView(photoTab, LinearLayout.LayoutParams(0, dp(42), 1f))
        contents.addView(tabs)
        photoContent = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        contents.addView(photoContent)
        choose = button(MoonI18n.tr(activity, "选择图片")) { requestPicker() }
        photoContent.addView(section("风格参考图", choose), top(12))
        image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = MoonCoverPlaceholder(activity)
            clipToOutline = true
            contentDescription = MoonI18n.tr(activity, "预览参考图")
            setOnClickListener { requestPicker() }
        }
        photoContent.addView(image, LinearLayout.LayoutParams(-1, dp(184)).apply { topMargin = dp(3) })
        photoContent.addView(label(MoonI18n.tr(activity, "只提取风格。冲洗时保留原片的构图、画幅与人物姿态。"), 12f, muted), top(10))
        name = edit("方案名称（可选）", 32, false).apply { setText(restored?.title.orEmpty()) }
        name.minimumHeight = dp(45)
        contents.addView(name, top(14))
        paste = button(MoonI18n.tr(activity, "从剪贴板粘贴")) { pastePrompt() }
        submit = button(MoonI18n.tr(activity, "反推提示词")) { generate() }
        val action = row().apply { addView(paste); addView(submit) }
        contents.addView(section("提示词草稿", action), top(6))
        prompt = edit("输入或粘贴提示词，保存后可用于任意照片", MoonPromptIntake.MAX_TEXT, true).apply {
            setText(restored?.text ?: initialText.orEmpty())
        }
        contents.addView(prompt)
        // 反推保存写死创意·风格化，明说真实作用（QA UI-09）。
        contents.addView(label(activity.recipeCopy("保存进「我的提示词」；生成方式按「创意 · 风格化」处理"), 12f, muted), top(8))
        notice = label("", 12f, muted).apply { setLineSpacing(dp(3).toFloat(), 1f) }
        contents.addView(notice, top(10))

        save = button(MoonI18n.tr(activity, "保存为方案")) { savePrompt() }.apply { setTypeface(typeface, Typeface.BOLD) }
        sheet.addView(save, LinearLayout.LayoutParams(-1, dp(49)).apply {
            marginStart = dp(18); marginEnd = dp(18); bottomMargin = dp(12); topMargin = dp(4)
        })
        paintButton(save, accent)
        dialog.setContentView(sheet)
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        dialog.setOnDismissListener {
            disposed = true
            activeCall?.cancel()
            executor.shutdownNow()
            image.setImageDrawable(null)
            reference = null
            onDismiss()
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            statusBarColor = dark
            navigationBarColor = dark
        }
        sheet.requestFocus()
        setTab(false)
    }

    fun snapshot() = MoonPromptIntake.Draft(name.text.toString(), prompt.text.toString(),
        PresetCategory.STYLE.ordinal, isDirty())

    fun selectedReference(uri: Uri?) {
        choosing = false
        if (uri == null || disposed || busy || activity.isFinishing || activity.isDestroyed) return
        busy = true
        refresh("正在读取图片…")
        executor.execute {
            val decoded = runCatching { MoonReversePrompt.decodeReference(activity.contentResolver, uri) }
            activity.runOnUiThread {
                if (disposed || activity.isDestroyed) return@runOnUiThread
                busy = false
                decoded.onSuccess { reference = it; image.setImageBitmap(it); refresh() }
                    .onFailure { refresh("无法读取这张图片，请换一张。") }
            }
        }
    }

    private fun requestPicker() {
        if (busy || choosing) return
        choosing = true
        runCatching(pick).onFailure { choosing = false; refresh("无法打开系统选图器。") }
    }

    private fun setTab(showImage: Boolean) {
        if (busy) return
        reverse = showImage
        refresh()
    }

    private fun refresh(message: String? = null) {
        photoContent.visibility = if (reverse) View.VISIBLE else View.GONE
        paste.visibility = if (reverse) View.GONE else View.VISIBLE
        submit.visibility = if (reverse) View.VISIBLE else View.GONE
        choose.text = MoonI18n.tr(activity, if (reference == null) "选择图片" else "更换")
        val selectable = reverse && reference != null && !busy
        submit.isEnabled = selectable
        save.isEnabled = !busy
        choose.isEnabled = !busy
        image.isEnabled = !busy
        submit.alpha = if (selectable) 1f else .55f
        save.alpha = if (busy) .55f else 1f
        textTab.isSelected = !reverse
        photoTab.isSelected = reverse
        paintButton(textTab, if (!reverse) Color.rgb(61, 60, 65) else surface)
        paintButton(photoTab, if (reverse) Color.rgb(61, 60, 65) else surface)
        paintButton(submit, if (selectable) accent else surface)
        notice.text = message?.let { MoonI18n.tr(activity, it) } ?: if (reverse) {
            activity.getString(R.string.moon_vision_reverse_notice)
        } else MoonI18n.tr(activity, "保存到方案库的「我的提示词」。不会上传、生成或切换当前方案。")
    }

    private fun pastePrompt() {
        val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val value = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text ?: run {
            refresh("剪贴板没有可粘贴的文字。"); return
        }
        val a = prompt.selectionStart.coerceIn(0, prompt.length())
        val b = prompt.selectionEnd.coerceIn(0, prompt.length())
        if (prompt.length() - kotlin.math.abs(a - b) + value.length > MoonPromptIntake.MAX_TEXT) {
            prompt.error = MoonI18n.tr(activity, "粘贴后超过 6000 字，未修改草稿"); return
        }
        prompt.text.replace(minOf(a, b), maxOf(a, b), value)
    }

    private fun generate() {
        val bitmap = reference ?: return
        if (busy || !reverse) return
        val profiles = openMoonApiProfiles(activity)
        val ticket = runCatching { profiles.visionTicket() }.getOrNull()
        val profile = runCatching { profiles.activeVision() }.getOrNull()
        if (ticket == null || profile == null || profile.id != ticket.id || profile.version != ticket.version) {
            refresh(activity.getString(R.string.moon_vision_select_openai))
            return
        }
        val replacesDraft = prompt.text.isNotBlank()
        val disclosure = activity.getString(R.string.moon_vision_reverse_disclosure, profile.draft.alias,
            activity.visionProviderDisplayName(ticket.provider), requireNotNull(ticket.provider.visionModel))
        AlertDialog.Builder(activity).setTitle(R.string.moon_vision_reverse_confirm)
            .setMessage(if (replacesDraft) disclosure + "\n\n" + activity.getString(R.string.moon_vision_reverse_replace_draft) else disclosure)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.moon_vision_reverse_send) { _, _ ->
                if (!disposed && reference === bitmap) runGeneration(bitmap, profiles, ticket)
            }.showMoonConfirmation(activity, forceModern = true)
    }

    private fun runGeneration(bitmap: Bitmap, profiles: MoonApiProfiles, ticket: MoonApiTicket) {
        busy = true
        prompt.isEnabled = false
        refresh("正在反推…")
        executor.execute {
            val outcome = runCatching {
                val access = profiles.claimVision(ticket)
                    ?: throw MoonReverseProblem(activity.getString(R.string.moon_vision_profile_changed))
                val call = MoonReversePrompt.newCall(access.secret.forUse(), MoonReversePrompt.jpeg(bitmap),
                    provider = ticket.provider, workspace = access.workspace)
                activeCall = call
                if (disposed) call.cancel()
                try {
                    if (disposed || profiles.visionTicket() != ticket) {
                        call.cancel()
                        throw MoonReverseProblem(activity.getString(R.string.moon_vision_profile_changed))
                    }
                    MoonReversePrompt.result(call, ticket.provider).also {
                        if (!profiles.recordVisionOutput(ticket)) {
                            throw MoonReverseProblem(activity.getString(R.string.moon_vision_profile_changed))
                        }
                    }
                } finally { activeCall = null }
            }
            activity.runOnUiThread {
                if (disposed || activity.isDestroyed) return@runOnUiThread
                busy = false
                prompt.isEnabled = true
                if (runCatching { profiles.visionTicket() }.getOrNull() != ticket) {
                    refresh(activity.getString(R.string.moon_vision_profile_changed))
                    return@runOnUiThread
                }
                outcome.onSuccess { prompt.setText(it); refresh("已生成可编辑的提示词，确认后保存到本机。") }
                    .onFailure { error ->
                        refresh(when (error) {
                            is IOException -> "网络未完成反推，请检查连接后重试。原草稿已保留。"
                            is MoonReverseProblem -> error.message.orEmpty()
                            else -> "无法反推，原草稿已保留。"
                        })
                    }
            }
        }
    }

    private fun savePrompt() {
        if (busy) return
        val value = runCatching { MoonPromptIntake.checkedText(prompt.text.toString()) }
            .getOrElse { prompt.error = it.message; return }
        val all = store.all()
        val title = name.text.toString().trim().ifBlank {
            MoonPromptIntake.titleFor(value, all.mapTo(hashSetOf()) { it.recipe.title })
        }
        val duplicates = all.filter { it.recipe.direction.trim() == value }
        val ownDuplicate = duplicates.filter { it.custom }.singleOrNull()
        when {
            ownDuplicate != null -> AlertDialog.Builder(activity).setTitle(MoonI18n.tr(activity, "这段提示词已保存"))
                .setMessage(MoonI18n.tr(activity, "可以继续编辑，也可以离开草稿，查看已有方案。"))
                .setNegativeButton(MoonI18n.tr(activity, "继续编辑"), null)
                .setPositiveButton(MoonI18n.tr(activity, "查看已有方案")) { _, _ ->
                    dialog.dismiss()
                    activity.window.decorView.post { onLocate(ownDuplicate) }
                }.showMoonConfirmation(activity)
            duplicates.isNotEmpty() -> prompt.error = MoonI18n.tr(activity, "这段提示词已存在")
            all.any { it.recipe.title.equals(title, ignoreCase = true) } -> name.error = MoonI18n.tr(activity, "此名称已存在")
            all.count { it.custom } >= GradePresetStore.MAX_CUSTOM -> refresh("已达自定义方案数量上限。")
            else -> {
                val saved = store.save(null, title, value, PresetCategory.STYLE, markImported = true)
                if (saved == null) refresh("无法写入本机方案，请重试。")
                else {
                    dialog.dismiss()
                    onSaved(saved)
                }
            }
        }
    }

    private fun isDirty() = restored?.dirty == true || name.text.isNotBlank() || prompt.text.isNotBlank()

    private fun leave() {
        if (!busy && !isDirty()) { dialog.dismiss(); return }
        AlertDialog.Builder(activity).setTitle(MoonI18n.tr(activity, if (busy) "取消反推并关闭？" else "放弃未保存的提示词？"))
            .setNegativeButton(MoonI18n.tr(activity, "继续编辑"), null)
            .setPositiveButton(MoonI18n.tr(activity, "放弃")) { _, _ -> dialog.dismiss() }
            .showMoonConfirmation(activity, destructive = true, forceModern = true)
    }

    private fun row() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun label(value: String, size: Float, color: Int = light, bold: Boolean = false) = TextView(activity).apply {
        text = MoonI18n.tr(activity, value)
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun section(title: String, right: View) = row().apply {
        addView(label(title, 15f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        addView(right, LinearLayout.LayoutParams(-2, dp(44)))
    }

    private fun button(title: String, action: () -> Unit) = label(title, 14f).apply {
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(11), 0, dp(11), 0)
        paintButton(this, surface)
        setOnClickListener { action() }
        isFocusable = true
    }

    private fun paintButton(view: View, color: Int) {
        view.background = RippleDrawable(ColorStateList.valueOf(0x2affffff), block(color, 11), null)
        (view as? TextView)?.setTextColor(if (color == accent) dark else light)
    }

    private fun edit(hintText: String, limit: Int, multiline: Boolean) = EditText(activity).apply {
        background = block(surface, 11)
        hint = hintText
        setHintTextColor(muted)
        setTextColor(light)
        textSize = 13f
        filters = arrayOf(InputFilter.LengthFilter(limit))
        setPadding(dp(12), dp(10), dp(12), dp(10))
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 8
        } else {
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
    }

    private fun top(margin: Int, height: Int = -2) = LinearLayout.LayoutParams(-1, if (height < 0) height else dp(height)).apply {
        topMargin = dp(margin)
    }

    private fun block(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + .5f).toInt()
}
