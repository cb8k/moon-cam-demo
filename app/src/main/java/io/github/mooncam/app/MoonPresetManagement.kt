package io.github.mooncam.app

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import java.util.Locale

internal data class MoonPresetManagementState(
    var tab: String = "全部", var query: String = "", var first: Int = 0,
    var offset: Int = 0, var focusId: String? = null, var tag: String = ""
)

internal fun AppCompatActivity.showMoonPresetManagement(
    store: GradePresetStore,
    state: MoonPresetManagementState,
    bindPreview: ((ImageView, GradePreset) -> Boolean)?,
    onNew: () -> Unit,
    onManagement: (() -> Unit)?,
    onEdit: (GradePreset) -> Unit,
    onMakeDefault: (GradePreset, () -> Unit) -> Unit
): Dialog {
    fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    // 方案库所有异步回调（tab 点击、列表布局 getView、详情、搜索防抖）都不在
    // 入口 open() 的同步 runCatching 兜底内，坏数据/封面 OOM 会直接闪退。
    // 这里统一兜 Throwable（含 OutOfMemoryError 这类 Error，runCatching 抓不到）：
    // 记录错误日志后跳过这一项/这一步，整页不崩。
    fun guard(area: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) {
            MoonErrorLog.record(this, "preset-library", "$area: ${t.javaClass.simpleName}: ${t.message}")
        }
    }
    val optical = MoonOpticalChrome(this)
    val ink = optical.ink
    val muted = optical.quiet
    val dark = !optical.day
    val accent = if (dark) 0xffe6e6e6.toInt() else 0xff444444.toInt()
    val pageColor = optical.base
    val raised = optical.surface
    val line = optical.edge
    MoonRecipeSubjects.load(this)
    val mine = MoonRecipeSubjects.personalTab
    val groups = MoonRecipeSubjects.browseTabs()
    if (state.tab == "导入") state.tab = mine // Restore legacy in-memory navigation.
    // 三面板默认页签统一「全部」+空搜索（QA UI-06/UI-07）：上次的
    // tab/query 不跨次残留；只有保存后定位（focusId）才进我的提示词。
    if (state.focusId == null) {
        state.tab = "全部"; state.query = ""; state.first = 0; state.offset = 0
    }
    if (state.tab !in groups) state.tab = "全部"
    state.tag = "" // 分类最多两级（Otto 2026-12-23）：不再有标签层
    var onWindowReturn: (() -> Unit)? = null
    val dialog = object : ComponentDialog(this, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar) {
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            super.onWindowFocusChanged(hasFocus)
            if (hasFocus) onWindowReturn?.invoke()
        }
    }
    fun fill(color: Int, corner: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(corner).toFloat()
    }
    fun ripple(color: Int, corner: Int) = RippleDrawable(
        ColorStateList.valueOf(line), fill(color, corner), fill(ink, corner)
    )
    fun label(text: String, size: Float = 14f, emphasis: Boolean = false, color: Int = ink) =
        TextView(this).apply {
            this.text = MoonI18n.tr(this, text); textSize = size; setTextColor(color)
            typeface = if (emphasis) optical.heading else optical.type
        }
    fun action(text: String, elevated: Boolean = false, click: () -> Unit) =
        label(text, 14f, elevated).apply {
            minHeight = dp(48); minWidth = dp(48); gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0); isFocusable = true
            background = ripple(if (elevated) raised else android.graphics.Color.TRANSPARENT, 12)
            setOnClickListener { click() }
        }
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(pageColor)
    }
    val content = FrameLayout(this)
    val opticalArt = optical.art()
    content.addView(opticalArt, FrameLayout.LayoutParams(-1, -1))
    optical.reveal(opticalArt, quietPage = true, animate = false)
    root.addView(content, LinearLayout.LayoutParams(-1, -1))
    // 沉浸式顶部（同设置页，Otto 2026-12-22）：背景图铺满物理顶边，
    // insets 只加在内容页上，不在标题上方留一条纯色带。
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !== opticalArt) child.setPadding(
                dp(16) + safe.left, safe.top, dp(16) + safe.right,
                maxOf(safe.bottom, ime.bottom))
        }
        insets
    }
    val listPage = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        isFocusableInTouchMode = true
    }
    content.addView(listPage, FrameLayout.LayoutParams(-1, -1))
    val search = EditText(this).apply {
        hint = recipeCopy("搜索方案或提示词")
        setText(state.query)
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        textSize = 13f; setTextColor(ink); setHintTextColor(muted)
        minimumHeight = dp(48)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        setPadding(dp(14), 0, dp(14), 0)
        background = optical.surface(raised, 24)
        typeface = optical.type
    }
    val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val tabsScroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs)
    }
    val tags = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val tagScroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tags)
    }
    val summary = label("", 12f, color = muted).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val list = ListView(this).apply { divider = null; clipToPadding = false; setPadding(0, 0, 0, dp(8)) }
    val empty = label("", 14f, color = muted).apply { gravity = Gravity.CENTER }
    val results = FrameLayout(this).apply {
        addView(list, FrameLayout.LayoutParams(-1, -1))
        addView(empty, FrameLayout.LayoutParams(-1, -1))
    }
    fun remember() {
        state.query = search.text.toString()
        state.first = list.firstVisiblePosition
        state.offset = list.getChildAt(0)?.top ?: 0
    }
    fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }
    search.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
            hideKeyboard(); true
        } else false
    }
    var detail: LinearLayout? = null
    var refreshStarsOnReturn: () -> Unit = {}
    fun goBack() {
        detail?.let {
            content.removeView(it)
            detail = null
            listPage.visibility = View.VISIBLE
            refreshStarsOnReturn()
            return
        }
        dialog.dismiss()
    }
    fun header(title: String, right: View? = null) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(55)
        addView(ImageButton(context).apply {
            background = ripple(Color.TRANSPARENT, 12)
            contentDescription = recipeCopy("返回")
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setImageDrawable(MoonLineIcon("back", ink))
            setOnClickListener { goBack() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(label(title, 20f, true).apply { ViewCompat.setAccessibilityHeading(this, true) },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (right != null) addView(right)
    }
    listPage.addView(header(recipeCopy("方案库"), action(recipeCopy("＋ 新建"), true) {
        remember(); dialog.dismiss(); onNew()
    }))
    listPage.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    val scopeHint = label(recipeCopy("只搜当前分类；已关闭的分类和作者不会出现在「全部」里，可在设置里开启"), 10.5f, color = muted)
        .apply { visibility = View.GONE }
    listPage.addView(scopeHint)
    listPage.addView(tabsScroll)
    listPage.addView(tagScroll)
    listPage.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, dp(1)))
    // 刷新提示词库：监听在列表刷新函数就绪后挂（见下方 refreshPackButton.setOnClickListener）。
    val refreshPackButton = action(recipeCopy("刷新提示词库")) {}
    listPage.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(40)
        addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        addView(refreshPackButton)
        if (onManagement != null) addView(action(recipeCopy("管理")) { hideKeyboard(); onManagement() })
    })
    listPage.addView(results, LinearLayout.LayoutParams(-1, 0, 1f))
    var all = try { store.all() } catch (t: Throwable) {
        MoonErrorLog.record(this, "preset-library", "store.all: ${t.javaClass.simpleName}: ${t.message}")
        GradePresetStore.BUILT_INS
    }
    val favoriteIds = try { store.favoriteIds() } catch (t: Throwable) { emptySet() }.toMutableSet()
    var archive = try { store.archive } catch (t: Throwable) { MoonVisualArchive.empty }
    var metadata = all.associate { preset ->
        preset.id to try { archive.find(preset) } catch (t: Throwable) { null }
    }
    fun group(p: GradePreset): String = metadata[p.id]?.volume ?: when (p.recipe.category) {
        PresetCategory.LAYOUT -> if (p.recipe.title.contains("海报") || p.recipe.title.contains("招贴")) "海报" else "平面"
        PresetCategory.ARTIST -> "艺术"
        PresetCategory.STYLE -> "风格"
        PresetCategory.QUALITY -> "画质"
        PresetCategory.COLOR -> "调色"
    }
    // selected() 内部再走 all()：上面 all() 的兜底不能只兜一半，这里同样兜住，
    // 否则 store 异常时方案库进入即闪退（1.2.8 兜底的漏网点）。
    // 无默认时 activeId 为空，不拿第一条冒充「当前默认」（QA UI-05）。
    var activeId = try { store.selectedOrNull()?.id ?: "" } catch (t: Throwable) { "" }
    fun categoryLabel(p: GradePreset): String = when {
        p.custom -> mine
        else -> MoonRecipeSubjects.groupsFor(p.id)
            .firstOrNull { !MoonRecipeSubjects.isAuthorCode(it) }
            ?.let { MoonRecipeSubjects.topOf(it) }
            ?: metadata[p.id]?.section?.takeIf { it == "双格" }
            ?: group(p)
    }
    var rows = emptyList<GradePreset>()
    // 按需加载更多（同 picker）：先 60 条，滚动接近底部追加 60 条；
    // 计数显示总数，切 tab/标签/搜索（reset=true）重置批数。
    var shownCount = 60
    fun ensureShown(index: Int) {
        if (index >= shownCount) shownCount = ((index / 60) + 1) * 60
    }
    lateinit var adapter: BaseAdapter
    fun refresh(reset: Boolean = false): Unit = guard("refresh") {
        if (reset) shownCount = 60
        val q = search.text.toString().trim()
        // 两级封顶：非双格大类合并全部细分类；双格按作者（state.tab
        // 为「双格」或作者代码）；特殊一级原样。
        val top = MoonRecipeSubjects.topOf(state.tab)
        val merged = if (top !in listOf(mine, "全部", "收藏", "双格"))
            MoonRecipeSubjects.childrenOf(top) else emptyList()
        rows = try {
            (if (merged.size > 1) merged.flatMap {
                archive.browseRecipes(all, it, "", "", favoriteIds)
            }.distinctBy { it.id }.sortedBy { archive.discoveryOrder(it) }
            else archive.browseRecipes(all, merged.firstOrNull() ?: state.tab, "", "", favoriteIds))
                .filter { preset ->
                    // 逐项隔离：一条坏数据只跳过它自己，不拖垮整个 tab。
                    try { MoonRecipePresentation.search(this, archive, preset, state.tab, "", q) }
                    catch (t: Throwable) {
                        MoonErrorLog.record(this, "preset-library", "search-item: ${t.javaClass.simpleName}")
                        false
                    }
                }
        } catch (t: Throwable) {
            MoonErrorLog.record(this, "preset-library", "browse: ${t.javaClass.simpleName}: ${t.message}")
            all.filter { p -> !p.custom || state.tab == mine }
        }
        summary.text = getString(R.string.moon_recipe_group_count,
            recipeCopy(if (top == "双格" && state.tab != "双格") state.tab else top), rows.size)
        scopeHint.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
        val orphanFavorites = favoriteIds.count { id -> all.none { it.id == id } }
        empty.text = when {
            q.isNotEmpty() -> recipeCopy("当前分类里没有匹配方案，切到「全部」再搜一次")
            top == "收藏" && orphanFavorites > 0 ->
                recipeCopy("收藏的方案暂时不在库里（作者包未下载或方案已下架），开启作者或刷新提示词库后会回来")
            top == "收藏" -> recipeCopy("还没有收藏 · 点方案右侧星标或长按即可收藏")
            top == mine -> recipeCopy("还没有保存的提示词 · 点「＋ 新建」添加")
            else -> recipeCopy("这个分类还没有方案")
        }
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
        if (reset) list.setSelection(0)
    }
    fun toggleFavorite(p: GradePreset): Boolean {
        val next = favoriteIds.toMutableSet()
        if (!next.remove(p.id)) next.add(p.id)
        if (!store.setFavorites(next)) {
            showMoonNotice(recipeCopy("无法保存收藏，请重试"))
            return false
        }
        favoriteIds.clear(); favoriteIds.addAll(next)
        // 非收藏页签也刷新行内「★ 已收藏」标签（QA UI-12）。
        if (state.tab == "收藏") refresh() else adapter.notifyDataSetChanged()
        return p.id in favoriteIds
    }
    fun setStar(button: ImageButton, p: GradePreset) {
        val favored = p.id in favoriteIds
        button.setImageResource(if (favored) R.drawable.moon_viewer_star_on else R.drawable.moon_viewer_star_off)
        button.imageTintList = ColorStateList.valueOf(if (favored) accent else muted)
        button.contentDescription = (if (favored) recipeCopy("取消收藏：") else recipeCopy("收藏：")) + recipeTitle(p, archive)
        ViewCompat.setStateDescription(button, if (favored) recipeCopy("已收藏") else recipeCopy("未收藏"))
    }
    fun showDetail(p: GradePreset) {
        remember()
        hideKeyboard()
        listPage.visibility = View.GONE
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
        }
        detail = page
        content.addView(page, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.requestApplyInsets(root)
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            page.alpha = .84f
            page.translationX = dp(5).toFloat()
            page.animate().alpha(1f).translationX(0f).setDuration(170L).start()
        }
        val star = ImageButton(this).apply {
            background = ripple(android.graphics.Color.TRANSPARENT, 12)
            minimumWidth = dp(48); minimumHeight = dp(48)
            scaleType = ImageView.ScaleType.CENTER
            setStar(this, p)
            setOnClickListener { guard("favorite") { toggleFavorite(p); setStar(this, p) } }
        }
        page.addView(header(recipeCopy("方案详情"), star))
        val detailBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val art = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = fill(raised, 12)
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            art.background = MoonCoverPlaceholder(this@showMoonPresetManagement)
            val coverOk = try {
                bindPreview?.invoke(art, p) == true ||
                    MoonRecipeCoverFallback.bind(this@showMoonPresetManagement, art, p.id,
                        metadata[p.id]?.localizedCoverUrl(this@showMoonPresetManagement)?.takeIf { it.isNotBlank() } ?: p.localizedCoverUrl(this@showMoonPresetManagement)) { ok ->
                        if (!ok) art.visibility = View.GONE
                    }
            } catch (t: Throwable) {
                MoonErrorLog.record(this@showMoonPresetManagement, "preset-library", "detail-cover: ${t.javaClass.simpleName}")
                false
            }
            if (coverOk) {
                addView(art, LinearLayout.LayoutParams(-1, dp(180)))
            }
            addView(label(recipeTitle(p, archive), 25f, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            // 双格详情才出现双格/单格选择（Otto 2026-12-23），与选方案面板一致。
            MoonDiptych.load(this@showMoonPresetManagement)
            val isDiptychEntry = MoonDiptych.isDiptychEntry(metadata[p.id]?.section, p.recipe.direction)
            if (isDiptychEntry && MoonDiptych.supports(p.recipe.direction)) {
                addView(MoonDiptychSwitch(this@showMoonPresetManagement, ink, pageColor, muted) {}
                    .apply { refresh(true) },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            } else if (isDiptychEntry && MoonDiptych.mode == MoonDiptych.Mode.SINGLE) {
                addView(label(recipeCopy("这条双格提示词不支持单格切分，将按双格原样冲洗"),
                    12f, color = muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            // 详情只说生成方式，不重复所在页签的场景名（QA UI-13）。
            addView(label(MoonRecipePresentation.categoryLabel(
                this@showMoonPresetManagement, p.recipe.category), 13f, color = muted))
            MoonRecipePresentation.summary(this@showMoonPresetManagement, p)?.let { summary ->
                addView(label(summary, 15f).apply { setLineSpacing(dp(4).toFloat(), 1f) },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }
            addView(label(recipeCopy("提示词"), 16f, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
            if (!p.custom && !MoonRecipePresentation.isChinese(this@showMoonPresetManagement))
                addView(label(getString(R.string.moon_recipe_prompt_warning), 12f, color = muted))
            addView(label(p.recipe.direction, 15f).apply {
                setTextIsSelectable(true)
                setLineSpacing(dp(5).toFloat(), 1f)
                setPadding(0, dp(8), 0, dp(12))
            })
        }
        page.addView(ScrollView(this).apply { addView(detailBody) }, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val edited = action(if (p.custom) recipeCopy("编辑／删除") else recipeCopy("复制为自定义")) {
                dialog.dismiss(); onEdit(p)
            }
            addView(edited, LinearLayout.LayoutParams(0, -2, 1f))
            val makeDefault = action(if (activeId == p.id) recipeCopy("当前默认") else recipeCopy("设为默认"), true) {
                onMakeDefault(p) {
                    activeId = runCatching { store.selectedOrNull()?.id ?: p.id }.getOrDefault(p.id)
                    refresh()
                    if (detail === page) goBack()
                }
            }.apply { isEnabled = activeId != p.id; alpha = if (isEnabled) 1f else .55f }
            addView(makeDefault, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    // CENTER_CROP would cut the top from portrait reference art. Use one uniform
    // scale, horizontal centering, and top alignment for both bundled and user covers.
    class TopAlignedPreview(context: Context) : androidx.appcompat.widget.AppCompatImageView(context) {
        private val crop = Matrix()
        init { scaleType = ScaleType.MATRIX }
        override fun onDraw(canvas: Canvas) {
            val art = drawable
            if (art != null && art.intrinsicWidth > 0 && art.intrinsicHeight > 0 && width > 0 && height > 0) {
                val scale = maxOf(width.toFloat() / art.intrinsicWidth, height.toFloat() / art.intrinsicHeight)
                crop.setScale(scale, scale)
                crop.postTranslate((width - art.intrinsicWidth * scale) / 2f, 0f)
                if (imageMatrix != crop) imageMatrix = crop
            }
            super.onDraw(canvas)
        }
    }
    adapter = object : BaseAdapter() {
        override fun getCount() = minOf(shownCount, rows.size)
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = rows[position].id.hashCode().toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            // 列表布局是异步回调，入口兜底管不到；任何一条坏数据/封面异常
            // 只让这一行显示占位，绝不整页闪退。
            return try {
                bindRow(position, convertView)
            } catch (t: Throwable) {
                MoonErrorLog.record(this@showMoonPresetManagement, "preset-library",
                    "row: ${t.javaClass.simpleName}: ${t.message}")
                LinearLayout(this@showMoonPresetManagement).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(86)
                    setPadding(dp(16), dp(5), dp(16), dp(5))
                    addView(label(recipeCopy("这条方案暂时无法显示"), 14f, color = muted))
                }
            }
        }

        private fun bindRow(position: Int, convertView: View?): View {
            // 占位行结构不同，被回收后不能当正常行复用，否则会连环占位。
            val reusable = (convertView as? LinearLayout)?.takeIf {
                it.childCount == 3 && it.getChildAt(0) is FrameLayout && it.getChildAt(2) is ImageButton
            }
            val row = reusable ?: LinearLayout(this@showMoonPresetManagement).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(92)
                setPadding(dp(2), dp(6), 0, dp(6))
                background = ripple(android.graphics.Color.TRANSPARENT, 12)
                val art = FrameLayout(context).apply {
                    background = fill(raised, 10)
                    clipToOutline = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(label(recipeCopy("月"), 20f, color = muted).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
                    addView(TopAlignedPreview(context), FrameLayout.LayoutParams(-1, -1))
                }
                // 与选方案面板同一左图右文：80dp 图 + 标题单行/标签/摘要两行。
                addView(art, LinearLayout.LayoutParams(dp(80), dp(80)))
                val meta = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label("", 14.5f, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    addView(label("", 10.5f, color = muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    addView(label("", 11.5f, color = muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    addView(label(recipeCopy("当前默认"), 11f))
                }
                addView(meta, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(11) })
                addView(ImageButton(context).apply {
                    background = ripple(android.graphics.Color.TRANSPARENT, 12)
                    minimumHeight = dp(48)
                    scaleType = ImageView.ScaleType.CENTER
                    isFocusable = true
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
            val p = getItem(position)
            val art = (row.getChildAt(0) as FrameLayout).getChildAt(1) as ImageView
            art.setImageDrawable(null)
            art.background = MoonCoverPlaceholder(this@showMoonPresetManagement)
            val meta = row.getChildAt(1) as LinearLayout
            val baseDetails = archive.discoveryTags(p, state.tab).map { recipeCopy(it) }.joinToString(" · ")
                .ifBlank { recipeCopy(categoryLabel(p)) } +
                (if (p.id in favoriteIds) recipeCopy(" · ★ 已收藏") else "")
            fun suffix(state: String) {
                if ((art.tag as? String)?.startsWith(p.id + "|") == true) (meta.getChildAt(1) as TextView).text =
                    baseDetails + recipeCopy(state)
            }
            // 封面解码可能抛 OutOfMemoryError（Error，runCatching 抓不到），必须 catch Throwable。
            var coverState = " · 无参考图"
            try {
                coverState = when {
                    bindPreview?.invoke(art, p) == true -> " · 效果示意"
                    MoonRecipeCoverFallback.bind(this@showMoonPresetManagement, art, p.id,
                        metadata[p.id]?.localizedCoverUrl(this@showMoonPresetManagement)?.takeIf { it.isNotBlank() } ?: p.localizedCoverUrl(this@showMoonPresetManagement)) { ok ->
                        suffix(if (ok) " · 效果示意" else " · 无参考图")
                    } -> " · 参考图加载中"
                    else -> " · 无参考图"
                }
            } catch (t: Throwable) {
                MoonErrorLog.record(this@showMoonPresetManagement, "preset-library",
                    "cover: ${t.javaClass.simpleName}")
                art.setImageDrawable(null)
            }
            (meta.getChildAt(0) as TextView).text = recipeTitle(p, archive)
            (meta.getChildAt(1) as TextView).text = baseDetails + recipeCopy(coverState)
            (meta.getChildAt(2) as TextView).text =
                MoonRecipePresentation.summary(this@showMoonPresetManagement, p) ?: ""
            meta.getChildAt(2).visibility =
                if ((meta.getChildAt(2) as TextView).text.isEmpty()) View.GONE else View.VISIBLE
            meta.getChildAt(3).visibility = if (p.id == activeId) View.VISIBLE else View.GONE
            row.setOnClickListener { guard("detail") { showDetail(p) } }
            row.isFocusable = true
            ViewCompat.setScreenReaderFocusable(row, true)
            (row.getChildAt(2) as ImageButton).apply {
                setStar(this, p)
                setOnClickListener { guard("favorite") { toggleFavorite(p); setStar(this, p) } }
            }
            return row
        }
    }
    list.adapter = adapter
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
        override fun onScroll(view: AbsListView?, firstVisible: Int, visibleCount: Int, totalCount: Int) {
            if (shownCount < rows.size && firstVisible + visibleCount >= totalCount - 10) {
                shownCount += 60
                adapter.notifyDataSetChanged()
            }
        }
    })
    list.itemsCanFocus = true
    refreshStarsOnReturn = {
        ensureShown(state.first)
        adapter.notifyDataSetChanged()
        list.setSelectionFromTop(state.first.coerceIn(0, rows.lastIndex.coerceAtLeast(0)), state.offset)
    }
    val tabButtons = linkedMapOf<String, TextView>()
    fun updateTabs(scroll: Boolean = false) {
        tabButtons.forEach { (name, button) ->
            val active = name == MoonRecipeSubjects.topOf(state.tab)
            button.isSelected = active
            button.setTextColor(if (active) optical.selectedInk else muted)
            button.background = ripple(if (active) optical.selection else Color.TRANSPARENT, 24)
            button.typeface = if (active) optical.heading else optical.type
            ViewCompat.setStateDescription(button, if (active) recipeCopy("已选") else recipeCopy("未选"))
        }
        if (scroll) tabsScroll.post {
            val button = tabButtons[MoonRecipeSubjects.topOf(state.tab)] ?: return@post
            if (button.right > tabsScroll.width + tabsScroll.scrollX || button.left < tabsScroll.scrollX) {
                tabsScroll.smoothScrollTo(maxOf(0, button.left - dp(6)), 0)
            }
        }
    }
    fun renderTags(): Unit = guard("tags") {
        // 两级封顶：第二行只有双格时出现（作者代码），其余整行隐藏。
        state.tag = ""
        tags.removeAllViews()
        val top = MoonRecipeSubjects.topOf(state.tab)
        val authors = if (top == "双格") MoonRecipeSubjects.childrenOf(top) else emptyList()
        tagScroll.visibility = if (authors.size > 1) View.VISIBLE else View.GONE
        if (authors.size <= 1) return@guard
        authors.forEach { author ->
            val button = action(recipeCopy(if (author == "双格") "全部" else author)) {
                guard("author") {
                    if (state.tab != author) {
                        state.tab = author
                        renderTags()
                        updateTabs(true)
                        refresh(reset = true)
                    }
                }
            }.apply {
                isSelected = state.tab == author
                if (isSelected) setTypeface(typeface, android.graphics.Typeface.BOLD)
                minHeight = dp(36)
            }
            tags.addView(button, LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(3) })
        }
    }
    // 一级 tab：特殊一级 + 大类；无可用细分类的大类不显示，避免死 tab。
    // 包刷新后整表重建（QA UI-10），当前页签失效回退「全部」。
    fun renderTopTabs() {
        val valid = MoonRecipeSubjects.browseTabs()
        if (state.tab !in valid) state.tab = "全部"
        tabButtons.clear()
        tabs.removeAllViews()
        MoonRecipeSubjects.topTabs().filter { top ->
            top in listOf(mine, "全部", "收藏") ||
                MoonRecipeSubjects.childrenOf(top).isNotEmpty()
        }.forEach { name ->
            val button = action(recipeCopy(name)) {
                guard("tab") {
                    val target = MoonRecipeSubjects.childrenOf(name).firstOrNull() ?: name
                    if (state.tab != target) {
                        state.tab = target
                        state.tag = ""
                        renderTags()
                        updateTabs(true)
                        refresh(reset = true)
                    }
                }
            }.apply { minHeight = dp(40) }
            tabButtons[name] = button
            tabs.addView(button, LinearLayout.LayoutParams(-2, dp(40)).apply {
                topMargin = dp(2); bottomMargin = dp(2); marginEnd = dp(3)
            })
        }
        updateTabs()
    }
    renderTopTabs()
    renderTags()
    val updateList = Runnable { refresh(reset = true) }
    search.doAfterTextChanged {
        state.query = it.toString()
        search.removeCallbacks(updateList)
        search.postDelayed(updateList, 180L) // 三面板统一 180ms 防抖
    }
    fun reloadFromStore(): Unit = guard("reload") {
        val now = try { store.all() } catch (t: Throwable) {
            MoonErrorLog.record(this, "preset-library", "reload: ${t.javaClass.simpleName}: ${t.message}"); all
        }
        remember()
        all = now
        archive = try { store.archive } catch (t: Throwable) { archive }
        metadata = all.associate { preset ->
            preset.id to try { archive.find(preset) } catch (t: Throwable) { null }
        }
        activeId = try { store.selectedOrNull()?.id ?: "" } catch (t: Throwable) { "" }
        renderTopTabs()
        renderTags()
        refresh()
        ensureShown(state.first)
        adapter.notifyDataSetChanged()
        list.setSelectionFromTop(state.first.coerceIn(0, rows.lastIndex.coerceAtLeast(0)), state.offset)
    }
    refreshPackButton.setOnClickListener {
        hideKeyboard()
        refreshPackButton.isEnabled = false
        refreshPackButton.text = recipeCopy("刷新中…")
        MoonDirectorGuidePack.fetch(this)
        MoonPromptPack.fetch(this) { result ->
            refreshPackButton.isEnabled = true
            refreshPackButton.text = recipeCopy("刷新提示词库")
            when (result) {
                is MoonPromptPack.FetchResult.Updated -> {
                    reloadFromStore()
                    showMoonNotice(getString(R.string.moon_recipe_updated, result.version))
                }
                is MoonPromptPack.FetchResult.UpToDate ->
                    showMoonNotice(getString(R.string.moon_recipe_latest, result.version))
                MoonPromptPack.FetchResult.Failed ->
                    showMoonNotice(recipeCopy("网络失败，继续用本地提示词库"))
            }
        }
    }
    onWindowReturn = {
        // Import or export may temporarily cover this dialog. Refresh only if an import
        // actually changed the store so returning to it never rebuilds existing thumbnails.
        // 云端包在后台更新完成时 all() 内容也会变，同样走这条刷新。
        val now = try { store.all() } catch (t: Throwable) { null }
        if (now != null && now != all) reloadFromStore()
    }
    dialog.setContentView(root)
    dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { goBack() }
    })
    dialog.setOnDismissListener {
        onWindowReturn = null
        search.removeCallbacks(updateList)
        if (detail == null) remember()
    }
    dialog.show()
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundDrawable(ColorDrawable(pageColor))
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        WindowCompat.setDecorFitsSystemWindows(this, false)
        WindowCompat.getInsetsController(this, root).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    refresh()
    updateTabs(true)
    val focused = state.focusId?.let { id -> rows.indexOfFirst { it.id == id } } ?: -1
    if (focused >= 0) { ensureShown(focused); adapter.notifyDataSetChanged(); list.setSelection(focused) }
    else {
        ensureShown(state.first); adapter.notifyDataSetChanged()
        list.setSelectionFromTop(state.first.coerceIn(0, rows.lastIndex.coerceAtLeast(0)), state.offset)
    }
    state.focusId = null
    listPage.requestFocus()
    ViewCompat.requestApplyInsets(root)
    return dialog
}
