package io.github.mooncam.app

import android.net.Uri
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class GradePresetDialogs(
    private val activity: AppCompatActivity,
    private val store: GradePresetStore
) {
    var isAutoActive: () -> Boolean = { false }
    var packActions: (() -> Unit)? = null
    var bindActualPreview: ((ImageView, GradePreset) -> Boolean)? = null

    internal var pickReverseReference: (() -> Unit)? = null
    private var reverseDialog: MoonReversePromptDialog? = null

    internal fun acceptReverseReference(uri: Uri?) {
        reverseDialog?.selectedReference(uri)
    }

    private val libraryState = GradePickerState()
    private val managementState = MoonPresetManagementState()
    private var captureDraft: (() -> MoonPromptIntake.Draft)? = null

    internal val editorOpen: Boolean get() = captureDraft != null || reverseDialog != null
    internal fun snapshotDraft(): MoonPromptIntake.Draft? = reverseDialog?.snapshot() ?: captureDraft?.invoke()

    internal fun quickInput(
        selectedId: String,
        importedText: String? = null,
        restored: MoonPromptIntake.Draft? = null,
        onUse: (GradePreset) -> Unit
    ) {
        if (editorOpen) {
            toast(activity.recipeCopy("已有提示词草稿，请先保存或返回"))
            return
        }
        val existing = restored?.presetId?.let { id -> store.all().firstOrNull { it.id == id && it.custom } }
        val pick = pickReverseReference
        if (pick != null && existing == null) {
            val intake = MoonReversePromptDialog(activity, store, importedText, restored, pick,
                onLocate = { preset -> locatePersonal(preset, onUse) },
                onSaved = { preset -> offerSavedReview(preset, onUse) },
                onDismiss = { reverseDialog = null })
            reverseDialog = intake
            intake.show()
        } else {
            edit(existing, selectedId, false, onUse, importedText = importedText, restored = restored, quick = true)
        }
    }

    private fun locatePersonal(preset: GradePreset, onUse: (GradePreset) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed || editorOpen) return
        if (store.all().none { it.custom && it.id == preset.id }) {
            activity.showMoonNotice(activity.recipeCopy("这条提示词已不可用"))
            return
        }
        managementState.tab = MoonRecipeSubjects.personalTab
        managementState.tag = ""
        managementState.query = ""
        managementState.first = 0
        managementState.offset = 0
        managementState.focusId = preset.id
        open(store.selectedOrNull()?.id ?: "", temporary = false, onUse)
    }

    private fun offerSavedReview(preset: GradePreset, onUse: (GradePreset) -> Unit) {
        activity.showMoonNotice(activity.recipeCopy("已保存到「我的提示词」"), actionLabel = activity.recipeCopy("查看")) {
            locatePersonal(preset, onUse)
        }
    }

    fun open(selectedId: String, temporary: Boolean, onUse: (GradePreset) -> Unit) {
        // 方案库渲染兜底：数据/封面异常只提示，不闪退；错误进本机错误日志可反馈。
        runCatching { openGuarded(selectedId, temporary, onUse) }.onFailure { error ->
            MoonErrorLog.record(activity, "preset-library",
                "${error.javaClass.simpleName}: ${error.message}")
            activity.showMoonNotice(activity.recipeCopy("方案库没打开，方案数据没动。稍后再试，或在关于页发错误报告。"))
        }
    }

    private fun openGuarded(selectedId: String, temporary: Boolean, onUse: (GradePreset) -> Unit) {
        if (temporary) {
            activity.showPresetLibrary(store, activity.recipeCopy("本张照片的冲洗方案"), selectedId,
                onSelect = { detail(it, selectedId, true, onUse) },
                onExtra = { edit(null, selectedId, true, onUse) },
                bindActualPreview = bindActualPreview,
                state = libraryState
            )
            return
        }
        activity.showMoonPresetManagement(
            store = store,
            state = managementState,
            bindPreview = bindActualPreview,
            onNew = { edit(null, selectedId, false, onUse) },
            onManagement = packActions,
            onEdit = { preset ->
                if (preset.custom) edit(preset, selectedId, false, onUse)
                else edit(null, selectedId, false, onUse, preset.recipe)
            },
            onMakeDefault = { preset, done ->
                if (preset.recipe.creative && preset.id != store.selectedOrNull()?.id && isAutoActive()) {
                    AlertDialog.Builder(activity).setTitle(activity.recipeCopy("将创意方案用于自动冲洗？"))
                        .setMessage(activity.getString(R.string.moon_auto_creative_msg, preset.recipe.title))
                        .setNegativeButton(activity.recipeCopy("取消"), null).setPositiveButton(activity.recipeCopy("设为默认")) { _, _ ->
                            if (activate(preset, false, onUse)) done()
                        }.showMoonConfirmation(activity, forceModern = true)
                } else if (activate(preset, false, onUse)) done()
            }
        )
    }

    private fun detail(preset: GradePreset, selectedId: String, temporary: Boolean, onUse: (GradePreset) -> Unit) {
        // 与选方案面板详情一致：参考图大图 + 双格条目才出现双格/单格选择。
        val cover = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = activity.recipeCopy("参考图")
        }
        cover.background = MoonCoverPlaceholder(activity)
        var coverView: ImageView? = null
        val hasCover = bindActualPreview?.invoke(cover, preset) == true ||
            MoonRecipeCoverFallback.bind(activity, cover, preset.id, store.archive.find(preset)?.localizedCoverUrl(activity)?.takeIf { it.isNotBlank() } ?: preset.localizedCoverUrl(activity)) { ok ->
                if (!ok) coverView?.visibility = View.GONE
            }
        MoonDiptych.load(activity)
        val isDiptych = MoonDiptych.isDiptychEntry(store.archive.find(preset.id)?.section, preset.recipe.direction)
        val showMode = isDiptych && MoonDiptych.supports(preset.recipe.direction)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            if (hasCover) { coverView = cover; addView(cover, LinearLayout.LayoutParams(-1, dp(320))) }
            if (showMode) addView(
                // 弹窗恒深色底，开关/正文用浅色（QA UI-03 日间深字压深底）。
                MoonDiptychSwitch(activity, 0xffe8e8ec.toInt(), 0xff141416.toInt(), 0xffb8b8c0.toInt()) {}
                    .apply { refresh(true) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (isDiptych && !showMode && MoonDiptych.mode == MoonDiptych.Mode.SINGLE)
                addView(TextView(activity).apply {
                    text = activity.recipeCopy("这条双格提示词不支持单格切分，将按双格原样冲洗")
                    textSize = 12f; setTextColor(0xffb8b8c0.toInt()); setPadding(0, dp(10), 0, 0)
                })
            // 不再重复分类行（QA UI-13）：标题已在弹窗标题，正文直接提示词。
            addView(MoonPromptTranslate.detailView(activity, preset))
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.recipeTitle(preset, store.archive))
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton(if (temporary) activity.recipeCopy("仅本张使用") else activity.recipeCopy("设为默认")) { _, _ ->
                if (!temporary && preset.recipe.creative && preset.id != selectedId && isAutoActive()) {
                    AlertDialog.Builder(activity).setTitle(activity.recipeCopy("将创意方案用于自动冲洗？"))
                        .setMessage(activity.getString(R.string.moon_auto_creative_msg, preset.recipe.title))
                        .setNegativeButton(activity.recipeCopy("取消"), null).setPositiveButton(activity.recipeCopy("设为默认")) { _, _ ->
                            activate(preset, false, onUse)
                        }.showMoonConfirmation(activity, forceModern = true)
                } else activate(preset, temporary, onUse)
            }
            .setNegativeButton(activity.recipeCopy("返回")) { _, _ -> open(selectedId, temporary, onUse) }
        if (preset.custom) {
            builder.setNeutralButton(activity.recipeCopy("编辑或删除")) { _, _ -> edit(preset, selectedId, temporary, onUse) }
        } else {
            builder.setNeutralButton(activity.recipeCopy("复制为自定义")) { _, _ -> edit(null, selectedId, temporary, onUse, preset.recipe) }
        }
        builder.setOnCancelListener { open(selectedId, temporary, onUse) }.showMoonConfirmation(activity, forceModern = true)
    }

    private fun edit(
        existing: GradePreset?, selectedId: String, temporary: Boolean, onUse: (GradePreset) -> Unit,
        template: GradeRecipe? = null,
        importedText: String? = null,
        restored: MoonPromptIntake.Draft? = null,
        quick: Boolean = false
    ) {
        val scroll = ScrollView(activity).apply { isFillViewport = false }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(8))
        }
        scroll.addView(column)
        val original = existing?.recipe ?: template
        val originalTitle = existing?.recipe?.title ?: template?.let { it.title.take(28) + activity.recipeCopy("（副本）") }.orEmpty()
        val originalText = original?.direction.orEmpty()
        val importEntry = existing?.imported == true || quick && existing == null
        val originalCategory = (original?.category ?: if (importEntry) PresetCategory.STYLE else PresetCategory.COLOR).ordinal
        fun returnToLibrary() { if (!quick) open(selectedId, temporary, onUse) }
        val title = EditText(activity).apply {
            hint = activity.recipeCopy("名称（可选）")
            setTextColor(0xffe8e8ec.toInt()); setHintTextColor(0xffb8b8c0.toInt())
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(32))
            setText(restored?.title ?: originalTitle)
        }
        val paste = TextView(activity).apply {
            text = activity.recipeCopy("从剪贴板粘贴")
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            minHeight = dp(48)
            setTextColor(0xffe8e8ec.toInt())
        }
        val direction = EditText(activity).apply {
            hint = activity.recipeCopy("提示词，例如：保留蓝紫舞台光，压低 LED 高光，肤色不要偏红。")
            setTextColor(0xffe8e8ec.toInt()); setHintTextColor(0xffb8b8c0.toInt())
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            maxLines = 7
            filters = arrayOf(InputFilter.LengthFilter(12000))
            setText(restored?.text ?: importedText ?: originalText)
        }
        // 生成方式 Spinner（QA UI-09）：明说它不是场景分类、真实作用
        // 是决定生成模板，保存后只进「我的提示词」不进场景页签。
        val categoryHeading = TextView(activity).apply {
            text = activity.recipeCopy("生成方式（不是场景分类）")
            textSize = 12f
            setTextColor(0xffb8b8c0.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        val category = Spinner(activity).apply {
            minimumHeight = dp(48)
            contentDescription = activity.recipeCopy("生成方式（不是场景分类）")
            adapter = ArrayAdapter(activity, R.layout.moon_spinner_item,
                PresetCategory.entries.map { MoonRecipePresentation.categoryLabel(activity, it) }).apply {
                setDropDownViewResource(R.layout.moon_spinner_dropdown_item)
            }
            setSelection((restored?.category ?: originalCategory).coerceIn(PresetCategory.entries.indices))
        }
        val categoryHint = TextView(activity).apply {
            textSize = 12f
            setTextColor(0xffb8b8c0.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        fun refreshCategoryHint() {
            val chosen = PresetCategory.entries[category.selectedItemPosition.coerceIn(PresetCategory.entries.indices)]
            categoryHint.text = MoonRecipePresentation.categoryHint(activity, chosen)
        }
        category.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) =
                refreshCategoryHint()
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = refreshCategoryHint()
        }
        refreshCategoryHint()
        val info = TextView(activity).apply {
            text = activity.recipeCopy("保存后进「我的提示词」，不会进场景页签。这里决定生成模板：画质/调色只做保守修正，创意类可以重构画面。") +
                "\n" + activity.recipeCopy("保存到「我的提示词」，本机保存，不会上传。保存后可直接设为默认。")
            textSize = 12f
            setTextColor(0xffb8b8c0.toInt())
            setPadding(0, dp(6), 0, dp(6))
        }
        column.addView(title)
        paste.setOnClickListener {
            val clipboard = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0).text
                if (text != null) {
                    val a = direction.selectionStart.coerceIn(0, direction.length())
                    val b = direction.selectionEnd.coerceIn(0, direction.length())
                    val from = minOf(a, b)
                    val to = maxOf(a, b)
                    if (direction.length() - (to - from) + text.length > MoonPromptIntake.MAX_TEXT) {
                        direction.error = activity.recipeCopy("粘贴后超过 12000 字，未修改草稿")
                    } else direction.text.replace(from, to, text)
                }
            }
        }
        column.addView(paste)
        column.addView(direction)
        column.addView(categoryHeading)
        column.addView(category)
        column.addView(categoryHint)
        column.addView(info)
        val builder = AlertDialog.Builder(activity)
            .setTitle(if (existing != null) activity.recipeCopy("编辑提示词") else if (importEntry) activity.recipeCopy("导入提示词") else activity.recipeCopy("保存提示词"))
            .setView(scroll)
            .setPositiveButton(activity.recipeCopy("保存到本机"), null)
            .setNegativeButton(activity.recipeCopy("返回"), null)
        if (existing != null) {
            builder.setNeutralButton(activity.recipeCopy("删除")) { _, _ -> confirmDelete(existing, selectedId, temporary, onUse) }
        }
        var allowDuplicate = false
        val dialog = builder.create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        fun readDraft(): MoonPromptIntake.Draft {
            val name = title.text.toString()
            val prompt = direction.text.toString()
            val group = category.selectedItemPosition
            val dirty = restored?.dirty == true || name.trim() != originalTitle ||
                prompt.trim() != originalText || group != originalCategory
            return MoonPromptIntake.Draft(name, prompt, group, dirty, existing?.id)
        }
        fun leaveEditor() {
            if (!readDraft().dirty) {
                dialog.dismiss()
                returnToLibrary()
            } else AlertDialog.Builder(activity).setTitle(activity.recipeCopy("放弃未保存的提示词？"))
                .setNegativeButton(activity.recipeCopy("继续编辑"), null).setPositiveButton(activity.recipeCopy("放弃")) { _, _ ->
                    dialog.dismiss(); returnToLibrary()
                }.showMoonConfirmation(activity, destructive = true, forceModern = true)
        }
        dialog.setCancelable(false)
        val snapshot = ::readDraft
        captureDraft = snapshot
        dialog.setOnDismissListener { if (captureDraft === snapshot) captureDraft = null }
        // 与确认弹窗统一深色面（QA UI-03），不再是整块白弹窗。
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(0xff141416.toInt())
            setStroke(dp(1), 0x33ffffff)
        })
        dialog.show()
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(0xffffffff.toInt())
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xffffffff.toInt())
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xffe8e8ec.toInt())
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xffe8e8ec.toInt())
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { leaveEditor() }
        dialog.onBackPressedDispatcher.addCallback(object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leaveEditor()
        })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val prompt = runCatching { MoonPromptIntake.checkedText(direction.text.toString()) }
                .getOrElse { direction.error = it.message; return@setOnClickListener }
            val all = store.all()
            val name = title.text.toString().trim().ifBlank {
                MoonPromptIntake.titleFor(prompt, all.filterNot { it.id == existing?.id }.mapTo(hashSetOf()) { it.recipe.title })
            }
            val duplicate = all.filter { it.recipe.direction.trim() == prompt }
            val ownDuplicate = duplicate.filter { it.custom }.singleOrNull()
            when {
                existing == null && ownDuplicate != null && !allowDuplicate -> {
                    // One duplicate flow for every entry point: view the saved
                    // one, or keep this draft as a separate entry.
                    AlertDialog.Builder(activity).setTitle(activity.recipeCopy("这段提示词已保存"))
                        .setMessage(activity.getString(R.string.moon_recipe_duplicate_msg, ownDuplicate.recipe.title))
                        .setNegativeButton(activity.recipeCopy("查看已有")) { _, _ ->
                            dialog.dismiss()
                            activity.window.decorView.post { locatePersonal(ownDuplicate, onUse) }
                        }
                        .setPositiveButton(activity.recipeCopy("另存为新条")) { _, _ ->
                            allowDuplicate = true
                            if (title.text.toString().trim() == ownDuplicate.recipe.title) {
                                title.setText(ownDuplicate.recipe.title + activity.recipeCopy("（副本）"))
                            }
                            direction.error = activity.recipeCopy("再点保存即可另存为新条")
                        }.showMoonConfirmation(activity)
                }
                all.any { it.id != existing?.id && it.recipe.title.equals(name, ignoreCase = true) } ->
                    title.error = activity.recipeCopy("此名称已存在，换个名称或清空自动命名")
                existing == null && all.count { it.custom } >= GradePresetStore.MAX_CUSTOM ->
                    toast(activity.getString(R.string.moon_custom_limit, GradePresetStore.MAX_CUSTOM))
                else -> {
                    val chosen = PresetCategory.entries[category.selectedItemPosition]
                    val save = {
                        val saved = store.save(existing?.id, name, prompt, chosen, markImported = importEntry)
                        if (saved != null) {
                            dialog.dismiss()
                            if (!temporary && existing != null && existing.id == store.selectedOrNull()?.id) onUse(saved)
                            if (temporary) {
                                libraryState.focusId = saved.id
                                if (existing == null) {
                                    libraryState.category = 0
                                    libraryState.query = ""
                                    libraryState.favoriteOnly = false
                                    libraryState.mineOnly = true
                                }
                            } else if (!quick) {
                                // 新建和编辑都定位到刚保存的条目（QA UI-12）。
                                managementState.focusId = saved.id
                                managementState.tab = MoonRecipeSubjects.personalTab
                                managementState.tag = ""
                                managementState.query = ""
                                managementState.first = 0
                                managementState.offset = 0
                            }
                            if (quick || importEntry) {
                                AlertDialog.Builder(activity).setTitle(activity.getString(R.string.moon_recipe_saved_title, saved.recipe.title))
                                    .setMessage(activity.recipeCopy("现在就用它，还是先存着？"))
                                    .setNegativeButton(activity.recipeCopy("先存着")) { _, _ -> offerSavedReview(saved, onUse) }
                                    .setPositiveButton(activity.recipeCopy("设为默认")) { _, _ ->
                                        if (activate(saved, false, onUse)) {
                                            activity.showMoonNotice(activity.recipeCopy("已设为默认方案"))
                                        }
                                    }.showMoonConfirmation(activity)
                            } else open(selectedId, temporary, onUse)
                        } else toast(activity.recipeCopy("无法写入本机方案，请重试"))
                    }
                    if (existing != null && existing.id == store.selectedOrNull()?.id && isAutoActive()) {
                        AlertDialog.Builder(activity).setTitle(activity.recipeCopy("更新正在自动使用的方案？"))
                            .setMessage(activity.recipeCopy("保存会更新后续自动冲洗，不影响已排队的照片。"))
                            .setPositiveButton(activity.recipeCopy("更新")) { _, _ -> save() }.setNegativeButton(activity.recipeCopy("取消"), null)
                        .showMoonConfirmation(activity, forceModern = true)
                    } else save()
                }
            }
        }
    }

    private fun activate(preset: GradePreset, temporary: Boolean, onUse: (GradePreset) -> Unit): Boolean {
        if (!temporary && !store.select(preset.id)) {
            toast(activity.recipeCopy("无法设置默认方案，请重试"))
            return false
        }
        onUse(preset)
        return true
    }

    private fun confirmDelete(preset: GradePreset, selectedId: String, temporary: Boolean, onUse: (GradePreset) -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.moon_delete_recipe_title, preset.recipe.title))
            .setMessage(activity.recipeCopy("只删除本机方案，不删除照片，也不改变已经排队的调色。"))
            .setNegativeButton(activity.recipeCopy("取消")) { _, _ -> edit(preset, selectedId, temporary, onUse) }
            .setPositiveButton(activity.recipeCopy("删除")) { _, _ ->
                if (!store.delete(preset.id)) toast(activity.recipeCopy("无法删除方案"))
                val selected = if (selectedId == preset.id) store.selectedOrNull()?.id ?: "" else selectedId
                if (selectedId == preset.id) onUse(store.selected())
                open(selected, temporary, onUse)
            }
            .showMoonConfirmation(activity, destructive = true, forceModern = true)
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
