package io.github.mooncam.app

import android.text.InputType
import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import kotlin.math.abs

private val WHITESPACE = Regex("\\s+")

internal data class GradePickerState(var category: Int = 0, var query: String = "", var hasOpened: Boolean = false,
    var favoriteOnly: Boolean = false, var mineOnly: Boolean = false, var first: Int = 0,
    var offset: Int = 0, var focusId: String? = null, var subsection: String = "",
    // 页签存 id 不存下标（QA UI-10）：包刷新分类增减后下标会错位。
    var tab: String = "全部")

internal fun AppCompatActivity.showPresetLibrary(
    store: GradePresetStore,
    title: String,
    activeId: String,
    onSelect: (GradePreset) -> Unit,
    extraLabel: String? = null,
    onExtra: (() -> Unit)? = null,
    bindActualPreview: ((ImageView, GradePreset) -> Boolean)? = null,
    state: GradePickerState = GradePickerState(),
    onMore: (() -> Unit)? = null,
    captureSheet: Boolean = false,
    onClosed: (() -> Unit)? = null,
    statusLine: String? = null,
    onStatusAction: (() -> Unit)? = null
): AlertDialog {
    fun dp(px: Int) = (px * resources.displayMetrics.density + 0.5f).toInt()
    val optical = MoonOpticalChrome(this)
    val retro = if (captureSheet) retroPaletteOrNull() else null
    val ink = retro?.ink ?: optical.ink
    val quietInk = retro?.muted ?: optical.quiet
    val fill = retro?.panel ?: optical.base
    val raised = retro?.plateStart ?: if (optical.day) 0xffdedede.toInt() else 0xff252525.toInt()
    // 与方案库一致的进入兜底：store 异常时用内置列表打开，不闪退。
    var all = runCatching { store.all() }.getOrElse {
        MoonErrorLog.record(this, "preset-picker", "store.all: ${it.message}")
        GradePresetStore.BUILT_INS
    }
    val favorites = runCatching { store.favoriteIds() }.getOrDefault(emptySet()).toMutableSet()
    fun label(category: PresetCategory) = recipeCopy(when (category) {
        PresetCategory.QUALITY -> "画质"
        PresetCategory.COLOR -> "调色"
        PresetCategory.STYLE, PresetCategory.ARTIST -> "风格"
        PresetCategory.LAYOUT -> "版式"
    })
    var archive = store.archive
    MoonRecipeSubjects.load(this)
    val mine = MoonRecipeSubjects.personalTab
    var groups = MoonRecipeSubjects.browseTabs()
    // 三面板默认页签统一「全部」（QA UI-06）：不再首开落空收藏页；
    // 只有明确 focus/mineOnly（保存后定位）才进「我的提示词」。
    if (state.focusId == null && !state.mineOnly) {
        state.tab = "全部"; state.query = ""; state.first = 0; state.offset = 0
    }
    var category = groups.indexOf(state.tab).takeIf { it >= 0 }
        ?: groups.indexOf("全部").coerceAtLeast(0)
    // 1.5.21 回归修复：两级封顶后标签子分类行恒隐藏，旧代码打开面板时
    // 仍对每个分类 tab 全量 browseTags（每 tab 扫 800 条+逐条算标签），
    // 是上滑/点击卡顿的主线程热点。改为不预计算，需要时再懒算。
    fun subcategories(tab: String): List<String> = emptyList()
    state.subsection = "" // 分类最多两级（Otto 2026-12-23）：不再有标签子分类层
    var draft: GradePreset? = null
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(6), dp(14), 0)
    }
    val close = TextView(this).apply {
        text = "×"
        textSize = 21f
        gravity = Gravity.CENTER
        minWidth = dp(48)
        contentDescription = recipeCopy("关闭 AI 方案")
        setTextColor(ink)
    }
    val expandCue = if (captureSheet) TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 11.5f
        minWidth = dp(100)
        isFocusable = true
        compoundDrawablePadding = dp(2)
        setTextColor(ink)
    } else null
    // 相册/封面/快捷选方案与相机上滑同一排版（Otto 2026-12-23）：
    // 标题+关闭在面板内，不再用系统弹窗标题+底部按钮。
    val heading = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = title
            textSize = 18f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (expandCue != null) addView(expandCue, LinearLayout.LayoutParams(-2, dp(48)))
        addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        body.addView(this)
    }

    // 双格开关常驻：面板/当前卡/详情共用同一状态，Otto 反馈找不到就不再藏。
    MoonDiptych.load(this)
    val diptychSwitches = mutableListOf<MoonDiptychSwitch>()
    var updateDiptychRow: () -> Unit = {}
    // 详情/确认弹窗恒深色底，开关文字用浅色，不随日间墨色变深字压深底。
    fun diptychSwitch(): MoonDiptychSwitch =
        MoonDiptychSwitch(this, 0xffe8e8ec.toInt(), 0xff141416.toInt(), 0xffb8b8c0.toInt()) { updateDiptychRow() }
            .also { diptychSwitches += it }
    // 方案详情：参考图大图 + 双格开关 + 提示词全文。
    fun showPresetDetail(shown: GradePreset, extra: String = "") {
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = recipeCopy("参考图")
        }
        cover.background = MoonCoverPlaceholder(this)
        var coverView: ImageView? = null
        val hasCover = bindActualPreview?.invoke(cover, shown) == true ||
            MoonRecipeCoverFallback.bind(this, cover, shown.id, archive.find(shown)?.localizedCoverUrl(this)?.takeIf { it.isNotBlank() } ?: shown.localizedCoverUrl(this)) { ok ->
                // 异步失败收起大图位，不留 320dp 空块（QA UI-11）。
                if (!ok) coverView?.visibility = View.GONE
            }
        val supported = MoonDiptych.supports(shown.recipe.direction)
        val isEntry = MoonDiptych.isDiptychEntry(archive.find(shown.id)?.section, shown.recipe.direction)
        val detailSwitch = diptychSwitch()
        detailSwitch.refresh(!(isEntry && !supported))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            if (hasCover) { coverView = cover; addView(cover, LinearLayout.LayoutParams(-1, dp(320))) }
            // 只有双格且支持单格切分时才出现模式切换（Otto 2026-12-23）。
            if (isEntry && supported) addView(detailSwitch, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (isEntry && !supported && MoonDiptych.mode == MoonDiptych.Mode.SINGLE)
                addView(TextView(context).apply {
                    text = recipeCopy("这条双格提示词不支持单格切分，将按双格原样冲洗")
                    textSize = 12f; setTextColor(0xffb8b8c0.toInt()); setPadding(0, dp(10), 0, 0)
                })
            addView(MoonPromptTranslate.detailView(this@showPresetLibrary, shown, extra))
        }
        AlertDialog.Builder(this)
            .setTitle(recipeTitle(shown, archive))
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setPositiveButton(recipeCopy("返回"), null)
            .showMoonConfirmation(this)
    }
    // 已选定的当前提示词不在面板重复呈现（Otto 2026-12-23）：
    // 选中态只在列表行上标「当前/待使用」，面板顶部不再挂当前卡。
    var updateCurrentCard: () -> Unit = {}
    var statusLineView: TextView? = null
    run {
        // 扣点/服务状态只在选方案面板说清，拍摄页不挂长句。
        // 正常点数行全展开时隐藏；不足/未配置这类可操作状态常驻可见。
        if (statusLine != null) {
            statusLineView = TextView(this).apply {
                text = statusLine
                textSize = 11.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(quietInk)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(raised)
                }
                if (onStatusAction != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onStatusAction() }
                }
            }
            body.addView(statusLineView, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
    }
    val search = EditText(this).apply {
        hint = recipeCopy("搜索方案")
        contentDescription = recipeCopy("搜索方案")
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        setText(state.query)
        setTextColor(ink)
        setHintTextColor(quietInk)
        typeface = optical.type
        if (retro == null) background = optical.surface(optical.surface, 22)
        run {
            textSize = 13f
            minHeight = dp(44)
            setPadding(dp(12), 0, dp(12), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(raised)
            }.takeIf { retro != null } ?: optical.surface(optical.surface, 22)
        }
    }
    // 分类最多两级（Otto 2026-12-23）：一级大类横向 tab，只有「双格」
    // 有二级（作者代码）；其他大类选中即合并全部细分类，细分类映射
    // 只用于归组与设置开关。category 仍是细分类在 groups 里的下标。
    val topChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val topTabs = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        contentDescription = recipeCopy("方案大类")
        addView(topChips)
    }
    val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val tabs = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        contentDescription = recipeCopy("方案分类")
        addView(chips)
    }
    val count = TextView(this).apply {
        textSize = 10.5f
        alpha = .75f
        setTextColor(quietInk)
        setPadding(0, 0, 0, 0)
    }
    // 搜索范围提示（QA UI-07）：只搜当前分类，关掉的分类/作者不在「全部」。
    val scopeHint = TextView(this).apply {
        text = recipeCopy("只搜当前分类；已关闭的分类和作者不会出现在「全部」里，可在设置里开启")
        textSize = 10.5f
        setTextColor(quietInk)
        visibility = View.GONE
    }
    val list = ListView(this).apply {
        isNestedScrollingEnabled = true
        divider = null
        clipToPadding = false
    }
    fun chip(title: String, action: (TextView) -> Unit) = TextView(this).apply {
        text = MoonI18n.category(context, title)
        textSize = 13f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        minWidth = dp(54)
        setPadding(dp(10), 0, dp(10), 0)
        setTextColor(ink)
        setOnClickListener { action(this) }
    }
    fun remember() {
        state.first = list.firstVisiblePosition
        state.offset = list.getChildAt(0)?.top ?: 0
        state.query = search.text.toString()
        state.category = category
        state.tab = groups.getOrNull(category) ?: "全部"
    }
    var dismissPicker: () -> Unit = {}
    val extraRow = if (onExtra != null) LinearLayout(this).apply {
        gravity = Gravity.END
        addView(chip(recipeCopy("＋ 新建")) { remember(); dismissPicker(); onExtra() })
        if (onMore != null) addView(chip("···") { onMore() }.apply { contentDescription = recipeCopy("导入或导出方案包") })
        body.addView(this)
    } else null
    val searchRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(this)
    }
    body.addView(topTabs)
    body.addView(tabs)
    // 计数此前建了从未挂载（QA UI-03/UI-06）：与搜索范围提示一起挂上。
    body.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(count, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        addView(scopeHint, LinearLayout.LayoutParams(0, -2, 1f))
    })
    val subChips = LinearLayout(this)
    val subTabs = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        contentDescription = recipeCopy("方案子分类")
        addView(subChips)
    }
    // 标签子分类行已去掉（两级封顶），subTabs 不再挂载。
    val collapsedScope = if (captureSheet) TextView(this).apply {
        textSize = 11.5f
        minHeight = dp(44)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(8), 0)
        setTextColor(ink)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    } else null
    val noUpload = TextView(this).apply {
        text = recipeCopy("只选方案，不上传、不扣费")
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        textSize = 11.5f
        setTextColor(ink)
    }
    val selectionLine = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(noUpload, LinearLayout.LayoutParams(0, -2, 1f))
    }
    val detailsButton = chip(recipeCopy("查看提示词")) {
        val chosen = draft ?: return@chip
        showPresetDetail(chosen)
    }.apply { visibility = View.GONE; textSize = 11.5f }
    selectionLine.addView(detailsButton)
    val useButton = chip(recipeCopy("使用方案")) {}.apply {
        setTypeface(null, Typeface.BOLD)
        textSize = 13f
        isEnabled = false
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(raised)
        }
        alpha = .40f
    }
    selectionLine.addView(useButton, LinearLayout.LayoutParams(-2, dp(48)).apply {
        marginStart = dp(2)
    })
    val empty = TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(quietInk)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        visibility = View.GONE
    }
    body.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))

    // 双格模式不常驻（Otto 2026-12-23）：面板列表区不挂切换行；
    // 只在点开双格条目详情 / 确认使用方案时出现，单格条目永不出现。
    updateDiptychRow = { diptychSwitches.forEach { it.refresh(true) } }
    body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    body.addView(selectionLine)
    body.isFocusableInTouchMode = true
    body.requestFocus()
    var confirmAction: TextView? = useButton
    var rows = emptyList<GradePreset>()
    // 按需加载更多（Otto 2026-12-23）：先渲染前 60 条，滚动接近底部
    // 自动追加 60 条；计数仍显示总数。切分类/搜索/刷新重置批数。
    var shownCount = 60
    fun ensureShown(index: Int) {
        if (index >= shownCount) shownCount = ((index / 60) + 1) * 60
    }
    // 星标与长按同一收藏入口（QA UI-06/UI-12）：行内可见，不靠猜长按。
    // refresh 在下方定义，先占位后赋值，避免本地函数前向引用。
    var toggleFavorite: (GradePreset) -> Unit = {}
    val adapter = object : BaseAdapter() {
        override fun getCount() = minOf(shownCount, rows.size)
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            // 与方案库一致：坏数据/封面异常只占位这一行，不整页闪退。
            return try { bindRow(position, convertView) } catch (t: Throwable) {
                MoonErrorLog.record(this@showPresetLibrary, "preset-picker",
                    "row: ${t.javaClass.simpleName}: ${t.message}")
                android.widget.TextView(this@showPresetLibrary).apply {
                    text = recipeCopy("这条方案暂时无法显示"); minimumHeight = dp(72)
                    gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
                }
            }
        }

        private fun bindRow(position: Int, convertView: View?): View {
            val row = convertView as? GradePresetRow ?: GradePresetRow(this@showPresetLibrary, captureSheet, retro)
            val p = getItem(position)
            val mark = listOfNotNull(
                when (p.id) { draft?.id -> recipeCopy("✓ 待使用"); activeId -> recipeCopy("当前"); else -> null },
                recipeCopy("★ 已收藏").takeIf { p.id in favorites }
            ).joinToString(" · ")
            row.bind(p, recipeTitle(p, archive), mark, archive.discoveryTags(p, groups[category]).map { recipeCopy(it) }.joinToString(" · ").ifBlank { label(p.recipe.category) }, p.id == draft?.id, bindActualPreview, archive.find(p.id)?.localizedCoverUrl(this@showPresetLibrary)?.takeIf { it.isNotBlank() } ?: p.localizedCoverUrl(this@showPresetLibrary),
                favored = p.id in favorites,
                onStar = { toggleFavorite(p) })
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
    // 卡顿专项（1.5.26）：同 tab/同搜索词/同收藏集的 refresh 直接复用
    // 上次结果（切回分类、长按收藏后刷新、搜索防抖命中都不再全量过滤）；
    // 耗时打 MoonPerf 日志，真机可 adb logcat 核主线程开销。
    val rowsCacheMap = object : LinkedHashMap<String, List<GradePreset>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<GradePreset>>) = size > 12
    }
    fun refresh(resetBatch: Boolean = true) {
        if (resetBatch) shownCount = 60
        val startedAt = android.os.SystemClock.uptimeMillis()
        val q = search.text.toString().trim()
        val tab = groups[category]
        val cacheKey = "$tab|$q|${favorites.hashCode()}|${System.identityHashCode(all)}|" +
            "${System.identityHashCode(archive)}|${MoonRecipeSubjects.enabledGroups.hashCode()}"
        val cachedRows = rowsCacheMap[cacheKey]
        // 两级封顶：非双格大类没有二级，选中即合并该大类全部细分类；
        // 双格二级按作者选（tab 为「双格」或作者代码），特殊一级原样。
        val top = MoonRecipeSubjects.topOf(tab)
        val merged = if (top !in listOf(mine, "全部", "收藏", "双格"))
            MoonRecipeSubjects.childrenOf(top) else emptyList()
        rows = cachedRows ?: try {
            (if (merged.size > 1) merged.flatMap {
                archive.browseRecipes(all, it, "", "", favorites)
            }.distinctBy { it.id }.sortedBy { archive.discoveryOrder(it) }
            else archive.browseRecipes(all, merged.firstOrNull() ?: tab, "", "", favorites))
                .filter { preset ->
                    try { MoonRecipePresentation.search(this, archive, preset, tab, state.subsection, q) }
                    catch (t: Throwable) { false }
                }
        } catch (t: Throwable) {
            MoonErrorLog.record(this, "preset-picker", "browse: ${t.javaClass.simpleName}: ${t.message}")
            all.filter { p -> !p.custom || tab == mine }
        }.also { if (cachedRows == null) rowsCacheMap[cacheKey] = it }
        android.util.Log.i("MoonPerf", "picker refresh tab=$tab q=${q.length} rows=${rows.size} " +
            "cached=${cachedRows != null} ${android.os.SystemClock.uptimeMillis() - startedAt}ms")
        if (draft != null && rows.none { it.id == draft?.id }) {
            draft = null
            updateCurrentCard()
            detailsButton.visibility = View.GONE
            noUpload.text = recipeCopy("只选方案，不上传、不扣费")
            confirmAction?.isEnabled = false
            useButton?.alpha = .40f
            updateDiptychRow()
        }
        run {
            // 空状态居中占满列表区，列表收起，不留上半截文案+下半截空白。
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            scopeHint.visibility = if (q.isNotBlank()) View.VISIBLE else View.GONE
            val orphanFavorites = favorites.count { id -> all.none { it.id == id } }
            empty.text = when {
                q.isBlank() && tab == "收藏" && orphanFavorites > 0 ->
                    recipeCopy("收藏的方案暂时不在库里（作者包未下载或方案已下架），开启作者或刷新提示词库后会回来")
                q.isBlank() && tab == "收藏" ->
                    recipeCopy("还没有收藏 · 点方案右侧星标或长按即可收藏")
                q.isBlank() && tab == mine ->
                    recipeCopy("还没有保存的提示词 · 点「＋ 新建」添加")
                q.isNotBlank() -> recipeCopy("当前分类里没有匹配方案，切到「全部」再搜一次")
                else -> recipeCopy("这个分类还没有方案")
            }
        }
        count.text = if (rows.isEmpty())
            recipeCopy(if (q.isNotBlank()) "当前分类无匹配 · 切「全部」再搜" else "没有匹配方案")
            else getString(R.string.moon_recipe_count, rows.size)
        adapter.notifyDataSetChanged()
    }
    toggleFavorite = { p ->
        val draft = favorites.toMutableSet()
        val enable = if (!draft.remove(p.id)) draft.add(p.id) else false
        if (store.setFavorites(draft)) {
            favorites.clear()
            favorites.addAll(draft)
            refresh(resetBatch = false)
            showMoonNotice(if (enable) recipeCopy("已收藏") else recipeCopy("已取消收藏"))
        }
    }
    fun styleTab(view: TextView, selected: Boolean) {
        view.isSelected = selected
        view.typeface = if (selected) optical.heading else optical.type
        view.alpha = if (selected) 1f else .8f
        view.setTextColor(if (selected && retro == null) optical.selectedInk else ink)
        view.background = if (retro == null) {
            if (selected) optical.surface(optical.selection, 22, null) else null
        } else if (!selected) null else object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
            }
            override fun draw(c: android.graphics.Canvas) {
                val middle = bounds.exactCenterX()
                val y = bounds.bottom.toFloat() - dp(3)
                c.drawRoundRect(middle-dp(9),y,middle+dp(9),y+dp(2),dp(1).toFloat(),dp(1).toFloat(),paint)
            }
            override fun setAlpha(a:Int) { paint.alpha=a }
            override fun setColorFilter(f:android.graphics.ColorFilter?) { paint.colorFilter=f }
            @Deprecated("Drawable opacity") override fun getOpacity()=android.graphics.PixelFormat.TRANSLUCENT
        }
    }
    var shortViewport = false
    var usableHeight = Int.MAX_VALUE
    fun viewport() = GradePickerViewport.decide(resources.configuration.screenHeightDp, usableHeight,
        search.hasFocus(), false)
    fun updateSubVisibility() {
        // 两级封顶：标签子分类行与折叠范围提示恒隐藏、不占高。
        subTabs.visibility = View.GONE
        collapsedScope?.visibility = View.GONE
    }
    fun renderSub(resetScroll: Boolean) {
        state.subsection = ""
        updateSubVisibility()
        subChips.removeAllViews()
    }
    collapsedScope?.setOnClickListener {
        if (state.subsection.isNotEmpty()) {
            state.subsection = ""
            renderSub(resetScroll = true)
            refresh()
            list.setSelection(0)
        }
    }
    var renderTopChips: () -> Unit = {}
    var renderChildChips: () -> Unit = {}
    fun selectCategory(index: Int, animated: Boolean = true) {
        val next = index.coerceIn(groups.indices)
        if (next == category && topChips.childCount > 0) return
        val direction = (next - category).coerceIn(-1, 1)
        if (next != category) state.subsection = ""
        category = next
        state.category = next
        state.tab = groups.getOrNull(next) ?: "全部"
        renderTopChips()
        renderChildChips()
        renderSub(resetScroll = true)
        val currentChip = (0 until chips.childCount).map { chips.getChildAt(it) }
            .firstOrNull { it.tag == next }
        if (currentChip != null) tabs.post {
            tabs.smoothScrollTo(currentChip.left - tabs.width / 2 + currentChip.width / 2, 0)
        }
        refresh()
        updateDiptychRow()
        list.setSelection(0)
        list.animate().cancel()
        if (animated && direction != 0 && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            list.translationX = direction * dp(28).toFloat()
            list.alpha = .72f
            list.animate().translationX(0f).alpha(1f).setDuration(170).start()
        } else { list.translationX = 0f; list.alpha = 1f }
    }
    renderTopChips = {
        topChips.removeAllViews()
        val currentTop = MoonRecipeSubjects.topOf(groups[category])
        MoonRecipeSubjects.topTabs().forEach { top ->
            val children = MoonRecipeSubjects.childrenOf(top)
            // 大类下当前包无细分类时不显示，避免死 tab。
            if (top !in listOf(mine, "全部", "收藏") && children.isEmpty()) return@forEach
            topChips.addView(TextView(this).apply {
                text = recipeCopy(top)
                textSize = 14f
                minWidth = dp(44)
                minHeight = dp(36)
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
                setTextColor(ink)
                setOnClickListener {
                    val target = if (children.isNotEmpty()) groups.indexOf(children.first())
                        else groups.indexOf(top)
                    if (target >= 0) selectCategory(target)
                }
                styleTab(this, top == currentTop)
            })
        }
    }
    renderChildChips = {
        chips.removeAllViews()
        // 两级封顶（Otto 2026-12-23）：只有「双格」有二级（作者代码），
        // 其他大类选中即合并显示，二级行整行隐藏不占高。
        val top = MoonRecipeSubjects.topOf(groups[category])
        val children = if (top == "双格") MoonRecipeSubjects.childrenOf(top) else emptyList()
        tabs.visibility = if (children.size > 1) View.VISIBLE else View.GONE
        children.forEach { text ->
            val index = groups.indexOf(text)
            if (index < 0) return@forEach
            chips.addView(TextView(this).apply {
                this.text = recipeCopy(if (text == "双格") "全部" else text)
                tag = index
                textSize = 13f
                minWidth = dp(44)
                minHeight = dp(34)
                gravity = Gravity.CENTER
                setPadding(dp(9), 0, dp(9), 0)
                setTextColor(ink)
                setOnClickListener { selectCategory(index) }
                styleTab(this, index == category)
            })
        }
    }
    // 卡顿专项（1.5.26）：搜索逐字全量过滤改 180ms 防抖，连续输入只跑最后一轮。
    var searchDebounce: Runnable? = null
    search.doAfterTextChanged {
        updateSubVisibility()
        searchDebounce?.let { search.removeCallbacks(it) }
        val task = Runnable { refresh() }
        searchDebounce = task
        search.postDelayed(task, 180L)
    }
    // 小刷新入口：拉云端提示词包，成功后原地刷新列表（上滑面板挂搜索行，其余挂操作行）。
    val refreshPackChip = chip(recipeCopy("刷新提示词库")) { view ->
        view.isEnabled = false
        view.text = recipeCopy("刷新中…")
        MoonDirectorGuidePack.fetch(this)
        MoonPromptPack.fetch(this) { result ->
            view.isEnabled = true
            view.text = recipeCopy("刷新提示词库")
            when (result) {
                is MoonPromptPack.FetchResult.Updated -> {
                    all = runCatching { store.all() }.getOrDefault(all)
                    archive = store.archive
                    state.subsection = ""
                    // 页签表随包重建（QA UI-10）：新分类出现、删掉的消失，
                    // 当前页签没了回退「全部」，不留死页签。
                    groups = MoonRecipeSubjects.browseTabs()
                    val kept = groups.indexOf(state.tab)
                    category = if (kept >= 0) kept else groups.indexOf("全部").coerceAtLeast(0)
                    state.tab = groups[category]
                    rowsCacheMap.clear()
                    renderTopChips()
                    renderChildChips()
                    renderSub(resetScroll = true)
                    refresh()
                    showMoonNotice(getString(R.string.moon_recipe_updated, result.version))
                }
                is MoonPromptPack.FetchResult.UpToDate ->
                    showMoonNotice(getString(R.string.moon_recipe_latest, result.version))
                MoonPromptPack.FetchResult.Failed ->
                    showMoonNotice(recipeCopy("网络失败，继续用本地提示词库"))
            }
        }
    }.apply { textSize = 11.5f; minWidth = dp(44) }
    searchRow.addView(refreshPackChip)
    if (retro == null) {
        val drawable = optical.art().drawable.mutate()
        if (drawable is android.graphics.drawable.BitmapDrawable) drawable.gravity = Gravity.FILL
        drawable.alpha = 112
        body.background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(fill), drawable
        ))
        body.setPadding(dp(14), dp(6), dp(14), 0)
    }
    val builder = AlertDialog.Builder(this).setView(body)
    val dialog = builder.create()
    dismissPicker = { dialog.dismiss() }
    val visibleFrame = android.graphics.Rect()
    fun adaptCaptureViewport() {
        if (body.height <= 0) return
        body.getWindowVisibleDisplayFrame(visibleFrame)
        val available = minOf(body.height, visibleFrame.height().takeIf { it > 0 } ?: body.height)
        usableHeight = (available / resources.displayMetrics.density).toInt()
        val layout = viewport()
        val compact = layout.compact
        if (shortViewport != compact) {
            shortViewport = compact
            expandCue?.visibility = if (compact) View.GONE else View.VISIBLE
            heading.visibility = if (compact) View.GONE else View.VISIBLE
            val destination = if (compact) searchRow else heading
            if (close.parent !== destination) {
                (close.parent as? ViewGroup)?.removeView(close)
                destination.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
        }
        val tabsVisibility = if (layout.showCategories) View.VISIBLE else View.GONE
        if (topTabs.visibility != tabsVisibility) topTabs.visibility = tabsVisibility
        val childVisibility = if (layout.showCategories &&
            MoonRecipeSubjects.topOf(groups[category]) == "双格" &&
            MoonRecipeSubjects.childrenOf("双格").size > 1)
            View.VISIBLE else View.GONE
        if (tabs.visibility != childVisibility) tabs.visibility = childVisibility
        val footerVisibility = if (layout.showConfirmation) View.VISIBLE else View.GONE
        if (selectionLine.visibility != footerVisibility) selectionLine.visibility = footerVisibility
        updateSubVisibility()
    }
    val viewportListener = android.view.ViewTreeObserver.OnGlobalLayoutListener { adaptCaptureViewport() }
    search.setOnFocusChangeListener { _, _ -> adaptCaptureViewport() }
    // 「＋ 新建」chip 自己绑点击（UI-04 已修）；标题不再误绑新建。
    close.setOnClickListener { dialog.dismiss() }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    list.setOnItemClickListener { _, _, index, _ ->
        val p = rows.getOrNull(index) ?: return@setOnItemClickListener
        draft = p
        updateCurrentCard()
        updateDiptychRow()
        noUpload.text = recipeCopy("已选 · 未上传")
        detailsButton.visibility = View.VISIBLE
        useButton.apply {
            isEnabled = true
            alpha = 1f
        }
        if (shortViewport && search.hasFocus()) {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken, 0)
            body.requestFocus()
        }
        adapter.notifyDataSetChanged()
    }
    list.setOnItemLongClickListener { _, _, index, _ ->
        val p = rows.getOrNull(index) ?: return@setOnItemLongClickListener false
        toggleFavorite(p)
        true
    }
    dialog.setOnDismissListener {
        body.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(viewportListener)
        remember()
        onClosed?.invoke()
    }
    dialog.show()
    body.viewTreeObserver.addOnGlobalLayoutListener(viewportListener)
    var expanded = false
    var sheetAnimator: android.animation.ValueAnimator? = null
    fun sheetHeightDp(value: Boolean): Int {
        val availableDp = resources.configuration.screenHeightDp.takeIf { it > 0 } ?: 600
        val fraction = if (value || availableDp < 420) .94f else if (availableDp < 500) .84f else .61f
        return (availableDp * fraction).toInt()
    }
    fun setSheetHeightPx(px: Int) {
        val window = dialog.window ?: return
        val attrs = window.attributes
        attrs.width = ViewGroup.LayoutParams.MATCH_PARENT
        attrs.height = px
        window.attributes = attrs
    }
    fun resizeCaptureSheet(value: Boolean, animate: Boolean = true) {
        val window = dialog.window ?: return
        val row = list.firstVisiblePosition
        val offset = list.getChildAt(0)?.top ?: 0
        expanded = value
        // 官方冲洗点数行不常驻（Otto 2026-12-23）：半展开显示，
        // 上拉展开选方案时隐藏让空间给搜索+分类+列表，收回再出现。
        statusLineView?.visibility =
            if (value && onStatusAction == null) View.GONE else View.VISIBLE
        expandCue?.apply {
            text = if (value) recipeCopy("下拉收回") else recipeCopy("上拉展开")
            contentDescription = if (value) recipeCopy("收起 AI 方案") else recipeCopy("展开 AI 方案")
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (value) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up, 0, 0, 0
            )
        }
        // 上拉联动（Otto 2026-12-23）：整块面板高度动画，搜索框+分类+
        // 列表一起上移展开，列表可视区随之最大化，不钉死上半部分。
        val target = dp(sheetHeightDp(value))
        sheetAnimator?.cancel()
        val from = window.attributes.height.takeIf { it > 0 } ?: target
        if (animate && from != target && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            sheetAnimator = android.animation.ValueAnimator.ofInt(from, target).apply {
                duration = 260
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { setSheetHeightPx(it.animatedValue as Int) }
                start()
            }
        } else setSheetHeightPx(target)
        if (list.childCount > 0) list.setSelectionFromTop(row, offset)
    }
    dialog.window?.let { window ->
        window.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            val radius = dp(22).toFloat()
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setColor(fill)
        })
        window.setGravity(Gravity.BOTTOM)
        window.setDimAmount(if (captureSheet) .08f else .32f)
        resizeCaptureSheet(true, animate = false) // 打开直接全展开，无半展开中间态
        expandCue?.setOnClickListener { dialog.dismiss() }
        expandCue?.installVerticalExpandCue(
            onExpand = { if (!expanded) resizeCaptureSheet(true) },
            onCollapse = { dialog.dismiss() }
        )
    }
    confirmAction = useButton
    confirmAction.apply {
        if (retro != null) setTextColor(ink)
        isEnabled = false
        setOnClickListener {
            val p = draft?.takeIf { chosen -> rows.any { it.id == chosen.id } } ?: return@setOnClickListener
            val section = archive.find(p.id)?.section
            val needsModeChoice = MoonDiptych.isDiptychEntry(section, p.recipe.direction) &&
                MoonDiptych.supports(p.recipe.direction)
            if (!needsModeChoice) {
                remember(); dialog.dismiss(); onSelect(p); return@setOnClickListener
            }
            // 确认使用双格方案的这一刻才出现双格/单格选择，默认记住上次。
            val switch = diptychSwitch().also { it.refresh(true) }
            val content = LinearLayout(this@showPresetLibrary).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(switch, LinearLayout.LayoutParams(-1, -2))
            }
            AlertDialog.Builder(this@showPresetLibrary)
                .setTitle(recipeTitle(p, archive))
                .setView(content)
                .setNegativeButton(recipeCopy("取消"), null)
                .setPositiveButton(recipeCopy("使用方案")) { _, _ ->
                    remember(); dialog.dismiss(); onSelect(p)
                }
                .showMoonConfirmation(this@showPresetLibrary)
        }
    }
    val savedFirst = state.first
    val savedOffset = state.offset
    if (state.mineOnly) { state.mineOnly = false; state.tab = mine; selectCategory(groups.indexOf(mine), animated = false) }
    else selectCategory(category, animated = false)
    updateDiptychRow()
    state.hasOpened = true
    val focus = state.focusId
    if (focus != null) {
        val pos = rows.indexOfFirst { it.id == focus }
        if (pos >= 0) { ensureShown(pos); adapter.notifyDataSetChanged(); list.setSelection(pos) }
        state.focusId = null
    } else {
        val target = savedFirst.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
        ensureShown(target); adapter.notifyDataSetChanged()
        list.setSelectionFromTop(target, savedOffset)
    }
    return dialog
}

private val noteCache = mutableMapOf<String, String>()

private class GradePresetRow(context: Context, private val compact: Boolean, private val retro: MoonRetroPalette?) : LinearLayout(context) {
    private fun dp(px: Int) = (px * resources.displayMetrics.density + 0.5f).toInt()
    private val artwork = androidx.appcompat.widget.AppCompatImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val title = TextView(context).apply {
        textSize = 14.5f
        setTypeface(null, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(retro?.ink ?: context.getColor(R.color.chrome_fg))
    }
    private val details = TextView(context).apply {
        textSize = 10.5f
        setTextColor(retro?.muted ?: context.getColor(R.color.muted_white))
    }
    private val note = TextView(context).apply {
        textSize = 11.5f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(retro?.muted ?: context.getColor(R.color.muted_white))
    }
    private val marker = TextView(context).apply {
        textSize = 11.5f
        setTextColor(retro?.ink ?: context.getColor(R.color.chrome_fg))
    }
    // 可见星标（QA UI-12）：与方案库一致，不再只有长按。
    private val star = TextView(context).apply {
        textSize = 19f
        gravity = Gravity.CENTER
        minWidth = dp(48); minHeight = dp(48)
        isClickable = true; isFocusable = true
        setTextColor(retro?.ink ?: context.getColor(R.color.chrome_fg))
    }
    private val tile: FrameLayout

    init {
        // 左图右文（Otto 2026-12-23）：左侧参考图缩略，右侧标题/标签/
        // 摘要两行，一屏呈现 5-6 条；详情仍可看大图。
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(6), dp(4), dp(6))
        tile = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPadding(dp(1), dp(1), dp(1), dp(1))
            background = retro?.let { MoonRetroMaterial.plate(dp(8).toFloat(), palette = it) } ?: context.moonPickerOutline()
            addView(artwork, FrameLayout.LayoutParams(-1, -1))
        }
        addView(tile, LayoutParams(dp(80), dp(80)))
        val meta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(2), 0)
            addView(title)
            addView(details, LayoutParams(-1, -2).apply { topMargin = dp(2) })
            addView(note, LayoutParams(-1, -2).apply { topMargin = dp(3) })
            addView(marker, LayoutParams(-1, -2).apply { topMargin = dp(3) })
        }
        addView(meta, LayoutParams(0, -2, 1f))
        addView(star, LayoutParams(dp(48), dp(48)))
    }

    fun bind(preset: GradePreset, localizedTitle: String, mark: String, category: String, chosen: Boolean,
             bindHistory: ((ImageView, GradePreset) -> Boolean)?, coverUrl: String? = null,
             favored: Boolean = false, onStar: (() -> Unit)? = null) {
        isActivated = chosen
        androidx.core.view.ViewCompat.setStateDescription(this, if (chosen) context.recipeCopy("待使用") else null)
        artwork.background = MoonCoverPlaceholder(context)
        val baseDetails = category + (if (preset.custom) context.recipeCopy(" · 自定义") else "")
        fun suffix(state: String) {
            // 行可能已被复用，只更新仍绑着这条方案的行。
            if ((artwork.tag as? String)?.startsWith(preset.id + "|") == true) details.text = baseDetails + context.recipeCopy(state)
        }
        val bound = bindHistory?.invoke(artwork, preset) == true
        val pending = !bound && MoonRecipeCoverFallback.bind(context, artwork, preset.id, coverUrl) { ok ->
            suffix(if (ok) " · 效果示意" else " · 无参考图")
        }
        tile.visibility = View.VISIBLE // 无图也保留图位（占位图），行高不跳变
        tile.background = retro?.let { MoonRetroMaterial.plate(dp(6).toFloat(), chosen, it) } ?: context.moonPickerOutline(chosen)
        background = if (chosen) context.moonPickerOutline(true) else null
        title.text = localizedTitle
        // 加载中不冒充「效果示意」，失败改「无参考图」（QA UI-11）。
        details.text = baseDetails + context.recipeCopy(when {
            bound -> " · 效果示意"
            pending -> " · 参考图加载中"
            else -> " · 无参考图"
        })
        note.text = MoonRecipePresentation.summary(context, preset) ?: ""
        note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
        marker.text = mark
        marker.visibility = if (mark.isEmpty()) View.GONE else View.VISIBLE
        star.text = if (favored) "★" else "☆"
        star.alpha = if (favored) 1f else .55f
        star.contentDescription = context.recipeCopy(if (favored) "取消收藏：" else "收藏：") + localizedTitle
        star.setOnClickListener { onStar?.invoke() }
    }
}


/**
 * 参考图兜底 + 封面懒加载（Otto 2026-12-23：库扩到几百条，新封面不再
 * 全打包进 APK）。顺序：内存 LRU -> assets/recipe_art/<id>.webp（已有
 * 资产优先，离线可用）-> filesDir/recipe_covers/<id>.webp 磁盘缓存 ->
 * pack 的 cover_url 异步下载落盘。只允许 https://moon.oblivia.cc/ 前缀，
 * 防坏包任意 URL；下载中占位（返回 true 让行保留图位）、失败静默无图
 * 且 5 分钟内不重试（防滚动反复触发）；行复用靠 view.tag=presetId 校验，
 * 迟到的下载不会错图到已复用的行上。
 */
/**
 * 无封面/封面加载中/加载失败的占位（Otto 2026-12-30：不要出现任何
 * 代码图）：真实夜街样图压暗作底，加载中/失败都不露灰面字块，
 * 任何时候都不是一整块空白。
 */
internal class MoonCoverPlaceholder(context: Context) : android.graphics.drawable.Drawable() {
    private val bitmap: android.graphics.Bitmap? = runCatching {
        android.graphics.BitmapFactory.decodeResource(
            context.resources, R.drawable.moon_film_sample_night)
    }.getOrNull()
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(
            android.graphics.ColorMatrix().apply { setScale(0.55f, 0.55f, 0.6f, 1f) })
    }
    private val fill = android.graphics.Paint().apply { color = 0xff1c1c20.toInt() }
    override fun draw(canvas: android.graphics.Canvas) {
        val r = minOf(bounds.width(), bounds.height()) * 0.08f
        val rect = android.graphics.RectF(bounds)
        canvas.save()
        canvas.clipPath(android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) })
        canvas.drawRect(rect, fill)
        bitmap?.let { bmp ->
            // center-crop the real sample into the tile
            val scale = maxOf(bounds.width().toFloat() / bmp.width, bounds.height().toFloat() / bmp.height)
            val w = bmp.width * scale; val h = bmp.height * scale
            val left = bounds.exactCenterX() - w / 2f; val top = bounds.exactCenterY() - h / 2f
            canvas.drawBitmap(bmp, null, android.graphics.RectF(left, top, left + w, top + h), paint)
        }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }
    @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

internal object MoonRecipeCoverFallback {
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    @Volatile private var files: Set<String>? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    // LIFO queue (1.5.43 scroll fix): fast scrolling enqueues dozens of
    // covers; FIFO left the visible rows waiting behind off-screen ones
    // on a slow link (S20 measured placeholders >30s). Newest bind =
    // currently visible, so it jumps the queue; off-screen entries that
    // never run simply rebind (disk-cache hit) when scrolled back to.
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        6, 6, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        object : java.util.concurrent.LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable): Boolean = offerFirst(e)
        },
        { r -> Thread(r, "moon-cover").apply { isDaemon = true } }
    )
    private val refreshing = mutableSetOf<String>()
    private val client by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    private val lock = Any()
    private val pending = mutableMapOf<String,
        MutableList<Pair<java.lang.ref.WeakReference<ImageView>, ((Boolean) -> Unit)?>>>()
    private val failedAt = mutableMapOf<String, Long>()

    private fun validCoverUrl(url: String?): String? = url?.trim()?.takeIf {
        it.length in 1..512 && it.startsWith("https://moon.oblivia.cc/") &&
            it.none { ch -> ch.isISOControl() || ch == ' ' }
    }

    private fun decodeSampled(open: () -> java.io.InputStream?): android.graphics.Bitmap? =
        runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 720) sample *= 2
            open()?.use {
                android.graphics.BitmapFactory.decodeStream(it, null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.getOrNull()

    private fun show(view: ImageView, bitmap: android.graphics.Bitmap?) {
        // 无图时留占位图而不是透明空块；有图时占位在图下不露面。
        if (view.background == null) view.background = MoonCoverPlaceholder(view.context)
        view.setImageDrawable(bitmap?.let {
            android.graphics.drawable.BitmapDrawable(view.resources, it)
        })
    }

    /**
     * 返回 true=已有图或正在加载（占位已挂）；false=确定无图。
     * onResult 在主线程回报最终成败，调用方据此收起详情大图位、
     * 把「效果示意」改成「无参考图」，失败不再留空块误标（QA UI-11）。
     */
    fun bind(context: Context, view: ImageView, presetId: String, coverUrl: String? = null,
             onResult: ((Boolean) -> Unit)? = null): Boolean {
        // Multilingual covers (2026-12-30): cache/disk/pending keys carry the
        // UI language so switching language never shows the previous
        // language's cover. Cover refresh (1.5.43): keys and disk filenames
        // also carry the cover URL hash in every language (zh previously
        // used recipe_covers_v21/<id>.webp with no hash, so a stale design
        // cover shadowed the cloud cover forever), and bundled recipe_art
        // is only a fallback when there is no URL or the download fails —
        // it no longer shadows the current cloud cover.
        val lang = MoonI18n.lang(context)
        val url = validCoverUrl(coverUrl)
        val urlHash = (url ?: "").hashCode().toUInt().toString(16)
        val key = "$presetId|$lang|$urlHash"
        view.tag = key
        if (view.background == null) view.background = MoonCoverPlaceholder(context)
        cache.get(key)?.let { show(view, it); onResult?.invoke(true); return true }
        val names = files ?: runCatching {
            context.assets.list("recipe_art").orEmpty().toHashSet()
        }.getOrDefault(emptySet<String>()).also { files = it }
        val filename = "$presetId.webp"
        val safeId = presetId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }
        val diskFile = safeId?.let {
            java.io.File(
                java.io.File(context.applicationContext.filesDir, "recipe_covers_v26/$lang"),
                "$it-$urlHash.webp")
        }
        val bundledSource: (() -> java.io.InputStream?)? =
            if (lang == "zh" && filename in names) {
                val assets = context.applicationContext.assets
                ({ runCatching { assets.open("recipe_art/$filename") }.getOrNull() })
            } else null
        val localSource: (() -> java.io.InputStream?)? = when {
            diskFile != null && diskFile.isFile && diskFile.length() > 0 ->
                ({ runCatching { java.io.FileInputStream(diskFile) }.getOrNull() })
            // Bundled real sample shows instantly (offline/slow link);
            // the current cloud cover is still fetched in the background
            // below and lands in the URL-hash disk cache, which wins on
            // the next bind — bundled never permanently shadows cloud.
            else -> bundledSource
        }
        if (localSource != null && localSource === bundledSource && url != null && diskFile != null) {
            val shouldRefresh = synchronized(lock) {
                val failed = failedAt[key]
                val recentFail = failed != null &&
                    System.currentTimeMillis() - failed < 5 * 60 * 1000L
                if (recentFail || key in refreshing) false else { refreshing += key; true }
            }
            if (shouldRefresh) {
                val app = context.applicationContext
                executor.execute {
                    val bitmap = try { download(app, url, diskFile) }
                        catch (t: Throwable) { null }
                    synchronized(lock) {
                        refreshing -= key
                        if (bitmap == null) failedAt[key] = System.currentTimeMillis()
                    }
                    if (bitmap != null) cache.put(key, bitmap)
                }
            }
        }
        if (localSource != null) {
            synchronized(lock) {
                val waiters = pending[key]
                if (waiters != null) {
                    waiters += java.lang.ref.WeakReference(view) to onResult
                    show(view, null)
                    return true
                }
                pending[key] = mutableListOf(java.lang.ref.WeakReference(view) to onResult)
            }
            show(view, null)
            executor.execute {
                val bitmap = decodeSampled(localSource)?.also { cache.put(key, it) }
                if (bitmap == null && diskFile != null && localSource !== bundledSource) {
                    runCatching { diskFile.delete() }
                }
                val waiters = synchronized(lock) { pending.remove(key).orEmpty() }
                mainHandler.post {
                    waiters.forEach { (ref, callback) ->
                        val target = ref.get()
                        if (target != null && target.tag == key) {
                            show(target, bitmap)
                            callback?.invoke(bitmap != null)
                        }
                    }
                }
            }
            return true
        }
        if (url == null || diskFile == null) { show(view, null); onResult?.invoke(false); return false }
        synchronized(lock) {
            val failed = failedAt[key]
            if (failed != null && System.currentTimeMillis() - failed < 5 * 60 * 1000L) {
                show(view, null); onResult?.invoke(false); return false
            }
            val waiters = pending[key]
            if (waiters != null) {
                waiters += java.lang.ref.WeakReference(view) to onResult
                show(view, null)
                return true
            }
            pending[key] = mutableListOf(java.lang.ref.WeakReference(view) to onResult)
        }
        show(view, null)
        val app = context.applicationContext
        executor.execute {
            val bitmap = try {
                download(app, url, diskFile)?.also { cache.put(key, it) }
            } catch (t: Throwable) { null }
                // Bundled real sample as offline/failure fallback only.
                ?: bundledSource?.let { decodeSampled(it)?.also { b -> cache.put(key, b) } }
            val waiters = synchronized(lock) {
                if (bitmap == null) failedAt[key] = System.currentTimeMillis()
                pending.remove(key).orEmpty()
            }
            mainHandler.post {
                waiters.forEach { (ref, callback) ->
                    val target = ref.get()
                    if (target != null && target.tag == key) {
                        show(target, bitmap)
                        callback?.invoke(bitmap != null)
                    }
                }
            }
        }
        return true
    }

    /** 下载封面（上限 2MB）原子落盘后采样解码；任一步失败返回 null。 */
    private fun download(app: Context, url: String, diskFile: java.io.File): android.graphics.Bitmap? {
        val request = okhttp3.Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > 2 * 1024 * 1024) return null
            val dir = diskFile.parentFile ?: return null
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val temp = java.io.File(dir, diskFile.name + ".tmp")
            var total = 0L
            body.byteStream().use { input ->
                java.io.FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > 2 * 1024 * 1024) {
                            temp.delete()
                            return null
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (total == 0L || !temp.renameTo(diskFile)) {
                temp.delete()
                return null
            }
        }
        val bitmap = decodeSampled {
            runCatching { java.io.FileInputStream(diskFile) }.getOrNull()
        }
        if (bitmap == null) runCatching { diskFile.delete() }
        return bitmap
    }
}

/** 双格/单格 两档开关，可复用在面板、当前卡、详情弹窗。 */
internal class MoonDiptychSwitch(
    context: Context,
    private val ink: Int,
    private val fill: Int,
    private val quietInk: Int,
    private val onChanged: () -> Unit,
) : LinearLayout(context) {
    private fun dp(px: Int) = (px * resources.displayMetrics.density + 0.5f).toInt()
    private val labels = listOf(
        MoonDiptych.Mode.BOTH to "双格",
        MoonDiptych.Mode.SINGLE to "单格",
    )
    private val buttons: List<TextView>

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = context.recipeCopy("双格模式")
            textSize = 11.5f
            setTextColor(quietInk)
            setPadding(0, 0, dp(6), 0)
        })
        buttons = labels.map { (value, text) ->
            TextView(context).apply {
                this.text = context.recipeCopy(text)
                textSize = 12.5f
                gravity = Gravity.CENTER
                minHeight = dp(32)
                isClickable = true
                isFocusable = true
                contentDescription = context.getString(R.string.moon_diptych_mode_desc,
                    context.recipeCopy(text))
                setOnClickListener {
                    MoonDiptych.save(context, value)
                    onChanged()
                }
            }
        }
        buttons.forEachIndexed { i, b ->
            addView(b, LayoutParams(0, dp(32), 1f).apply { if (i > 0) marginStart = dp(4) })
        }
    }

    fun refresh(enabled: Boolean) {
        alpha = if (enabled) 1f else .38f
        buttons.forEachIndexed { i, b ->
            b.isEnabled = enabled
            b.isClickable = enabled
            val selected = labels[i].first == MoonDiptych.mode
            b.setTextColor(if (selected) fill else ink)
            b.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                if (selected) setColor(ink) else {
                    setColor(0x00000000)
                    setStroke(dp(1), quietInk)
                }
            }
        }
    }
}
