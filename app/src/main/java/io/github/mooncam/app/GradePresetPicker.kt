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

internal data class GradePickerState(var category: Int = 0, var query: String = "", var hasOpened: Boolean = false,
    var favoriteOnly: Boolean = false, var mineOnly: Boolean = false, var first: Int = 0,
    var offset: Int = 0, var focusId: String? = null, var subsection: String = "")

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
    val raised = retro?.plateStart ?: if (optical.day) 0xffeeeeee.toInt() else 0xff252525.toInt()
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
    val mine = MoonRecipeSubjects.personalTab
    val groups = MoonRecipeSubjects.browseTabs()
    var category = state.category.coerceIn(groups.indices)
    if (captureSheet && !state.hasOpened) category = groups.indexOf("收藏")
    var subjectSubcategories = groups.associateWith {
        runCatching { archive.browseTags(all, it, favorites) }.getOrDefault(emptyList())
    }
    fun subcategories(tab: String) = subjectSubcategories[tab].orEmpty()
    if (state.subsection !in subcategories(groups[category])) state.subsection = ""
    var draft: GradePreset? = null
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(6), dp(14), 0)
    }
    val close = if (captureSheet) TextView(this).apply {
        text = "×"
        textSize = 21f
        gravity = Gravity.CENTER
        minWidth = dp(48)
        contentDescription = recipeCopy("关闭 AI 方案")
        setTextColor(ink)
    } else null
    val expandCue = if (captureSheet) TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 11.5f
        minWidth = dp(100)
        isFocusable = true
        compoundDrawablePadding = dp(2)
        setTextColor(ink)
    } else null
    val heading = if (captureSheet) {
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = title
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ink)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(expandCue, LinearLayout.LayoutParams(-2, dp(48)))
            addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
            body.addView(this)
        }
    } else null
    // AI 直出上滑面板顶部：当前正在用的提示词方案名+内容预览，点开看全文；下方列表切换。
    var updateCurrentCard: () -> Unit = {}
    if (captureSheet) {
        val active = all.firstOrNull { it.id == activeId }
        val cardTitle = TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val cardPreview = TextView(this).apply {
            textSize = 11.5f
            setTextColor(quietInk)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val cardWords = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(cardTitle)
            addView(cardPreview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        }
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(raised)
            }
            addView(cardWords, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "›"
                textSize = 16.5f
                setTextColor(quietInk)
                setPadding(dp(8), 0, 0, 0)
            })
            isFocusable = true
            setOnClickListener {
                val shown = draft ?: active
                if (shown != null) {
                    AlertDialog.Builder(this@showPresetLibrary)
                        .setTitle(recipeTitle(shown, archive))
                        .setMessage(MoonRecipePresentation.promptDetail(this@showPresetLibrary, shown) +
                            "\n\n" + recipeCopy("切换方案：在下方列表选一个，点「使用方案」生效。编辑自定义提示词在设置 · 方案库。"))
                        .setPositiveButton(recipeCopy("返回"), null)
                        .showMoonConfirmation(this@showPresetLibrary)
                }
            }
        }
        updateCurrentCard = {
            val shown = draft ?: active
            when {
                shown == null || shown.recipe.direction.isBlank() -> {
                    cardTitle.text = recipeCopy("当前提示词 · 还没选方案")
                    cardPreview.text = recipeCopy("在下方列表选一个方案，点「使用方案」后，拍摄就按这个提示词冲洗。")
                    card.contentDescription = recipeCopy("当前没有提示词方案，在下方列表选择")
                }
                draft != null && draft?.id != active?.id -> {
                    cardTitle.text = recipeCopy("待使用") + " · " + recipeTitle(shown, archive)
                    cardPreview.text = (MoonRecipePresentation.summary(this, shown)
                        ?: shown.recipe.direction).replace(Regex("\\s+"), " ")
                    card.contentDescription = recipeCopy("待使用提示词") + "：" + recipeTitle(shown, archive) + recipeCopy("，点开看全文")
                }
                else -> {
                    cardTitle.text = recipeCopy("当前提示词") + " · " + recipeTitle(shown, archive)
                    cardPreview.text = (MoonRecipePresentation.summary(this, shown)
                        ?: shown.recipe.direction).replace(Regex("\\s+"), " ")
                    card.contentDescription = recipeCopy("当前提示词") + "：" + recipeTitle(shown, archive) + recipeCopy("，点开看全文")
                }
            }
        }
        updateCurrentCard()
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4); bottomMargin = dp(8)
        })
        // 扣点/服务状态只在选方案面板说清，拍摄页不挂长句。
        if (statusLine != null) {
            body.addView(TextView(this).apply {
                text = statusLine
                textSize = 11.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(quietInk)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(raised)
                }
                if (onStatusAction != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onStatusAction() }
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }
    val search = EditText(this).apply {
        hint = if (captureSheet) recipeCopy("搜索方案") else recipeCopy("搜索名称、英文、标签或提示词")
        contentDescription = recipeCopy("搜索方案")
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        setText(state.query)
        setTextColor(ink)
        setHintTextColor(quietInk)
        typeface = optical.type
        if (retro == null) background = optical.surface(optical.surface, 22)
        if (captureSheet) {
            textSize = 13f
            minHeight = dp(44)
            setPadding(dp(12), 0, dp(12), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(raised)
            }.takeIf { retro != null } ?: optical.surface(optical.surface, 22)
        }
    }
    // 二级分类：一级大类横向 tab（人像/场景/海报平面/双格/风格实验），
    // 二级为现有细分类 chips。category 仍是细分类在 groups 里的下标，
    // 状态持久化与滑动切换逻辑不变。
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
        setPadding(0, dp(4), 0, dp(4))
    }
    val list = ListView(this).apply {
        isNestedScrollingEnabled = true
        divider = null
        clipToPadding = false
    }
    val swipe = GradeCategorySwipe(this).apply { addView(list, FrameLayout.LayoutParams(-1, -1)) }
    fun chip(title: String, action: (TextView) -> Unit) = TextView(this).apply {
        text = title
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
    }
    val extraRow = if (onExtra != null) LinearLayout(this).apply {
        gravity = Gravity.END
        addView(chip(recipeCopy("＋ 新建")) { })
        if (onMore != null) addView(chip("···") { onMore() }.apply { contentDescription = recipeCopy("导入或导出方案包") })
        body.addView(this)
    } else null
    val searchRow = if (captureSheet) LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(this)
    } else null
    if (searchRow == null) body.addView(search)
    body.addView(topTabs)
    body.addView(tabs)
    val subChips = LinearLayout(this)
    val subTabs = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        contentDescription = recipeCopy("方案子分类")
        addView(subChips)
    }
    body.addView(subTabs)
    val collapsedScope = if (captureSheet) TextView(this).apply {
        textSize = 11.5f
        minHeight = dp(44)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(8), 0)
        setTextColor(ink)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        body.addView(this, LinearLayout.LayoutParams(-1, -2))
    } else null
    val noUpload = TextView(this).apply {
        text = recipeCopy("只选方案，不上传、不扣费")
        if (captureSheet) {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textSize = 11.5f
        setTextColor(ink)
    }
    val selectionLine = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(noUpload, LinearLayout.LayoutParams(0, -2, 1f))
    }
    val detailsButton = chip(recipeCopy("查看提示词")) {
        val chosen = draft ?: return@chip
        AlertDialog.Builder(this).setTitle(recipeTitle(chosen, archive))
            .setMessage(MoonRecipePresentation.promptDetail(this, chosen)).setPositiveButton(recipeCopy("返回"), null).showMoonConfirmation(this)
    }.apply { visibility = View.GONE; textSize = 11.5f }
    selectionLine.addView(detailsButton)
    val useButton = if (captureSheet) chip(recipeCopy("使用方案")) {}.apply {
        setTypeface(null, Typeface.BOLD)
        textSize = 13f
        isEnabled = false
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(raised)
        }
        alpha = .40f
    } else null
    if (useButton != null) selectionLine.addView(useButton, LinearLayout.LayoutParams(-2, dp(48)).apply {
        marginStart = dp(2)
    })
    if (!captureSheet) {
        body.addView(selectionLine)
        body.addView(count)
    }
    val empty = TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(quietInk)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        visibility = View.GONE
    }
    if (captureSheet) swipe.addView(empty, FrameLayout.LayoutParams(-1, -1))

    // 双格单格切换：选中双格条目时出现（双格/单格·下/单格·上），黑白分段。
    MoonDiptych.load(this)
    val diptychRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }
    val diptychNote = TextView(this).apply {
        textSize = 11.5f
        setTextColor(quietInk)
        visibility = View.GONE
        setPadding(dp(4), 0, dp(4), dp(6))
    }
    var updateDiptychRow: () -> Unit = {}
    run {
        val labels = listOf(
            MoonDiptych.Mode.BOTH to recipeCopy("双格"),
            MoonDiptych.Mode.LOWER to recipeCopy("单格 · 下"),
            MoonDiptych.Mode.UPPER to recipeCopy("单格 · 上")
        )
        val buttons = labels.map { (value, text) ->
            TextView(this).apply {
                this.text = text
                textSize = 12.5f
                gravity = Gravity.CENTER
                minHeight = dp(40)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    MoonDiptych.save(this@showPresetLibrary, value)
                    updateDiptychRow()
                }
            }
        }
        buttons.forEachIndexed { i, b ->
            diptychRow.addView(b, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                if (i > 0) marginStart = dp(6)
            })
        }
        updateDiptychRow = {
            val shown = draft ?: all.firstOrNull { it.id == activeId }
            val section = shown?.let { archive.find(it.id)?.section }
            val isEntry = shown != null && MoonDiptych.isDiptychEntry(section, shown.recipe.direction)
            val supported = shown != null && MoonDiptych.supports(shown.recipe.direction)
            // 只要在看「双格」分类或选中双格条目就露出来，别藏——
            // 还没点选条目时也要能先切模式。不支持切分的条目置灰+说明，不隐藏。
            val inDiptychCategory = groups.getOrNull(category) == "双格" ||
                MoonRecipeSubjects.topOf(groups.getOrNull(category).orEmpty()) == "双格"
            val visible = inDiptychCategory || isEntry
            val enabled = !(isEntry && !supported)
            diptychRow.visibility = if (visible) View.VISIBLE else View.GONE
            diptychRow.alpha = if (enabled) 1f else .38f
            diptychNote.visibility = if (visible && !enabled) View.VISIBLE else View.GONE
            if (visible && !enabled) diptychNote.text = recipeCopy("这条不是标准双格结构，不支持单格切换，按原文冲洗。")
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
    body.addView(diptychRow)
    body.addView(diptychNote)
    body.addView(swipe, LinearLayout.LayoutParams(-1, 0, 1f))
    if (captureSheet) body.addView(selectionLine)
    body.isFocusableInTouchMode = true
    body.requestFocus()
    var confirmAction: TextView? = useButton
    var rows = emptyList<GradePreset>()
    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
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
            row.bind(p, recipeTitle(p, archive), mark, archive.discoveryTags(p, groups[category]).map { recipeCopy(it) }.joinToString(" · ").ifBlank { label(p.recipe.category) }, p.id == draft?.id, bindActualPreview)
            return row
        }
    }
    list.adapter = adapter
    fun refresh() {
        val q = search.text.toString().trim()
        val tab = groups[category]
        rows = try {
            archive.browseRecipes(all, tab, state.subsection, "", favorites)
                .filter { preset ->
                    try { MoonRecipePresentation.search(this, archive, preset, tab, state.subsection, q) }
                    catch (t: Throwable) { false }
                }
        } catch (t: Throwable) {
            MoonErrorLog.record(this, "preset-picker", "browse: ${t.javaClass.simpleName}: ${t.message}")
            all.filter { p -> !p.custom || tab == mine }
        }
        if (draft != null && rows.none { it.id == draft?.id }) {
            draft = null
            updateCurrentCard()
            detailsButton.visibility = View.GONE
            noUpload.text = recipeCopy("只选方案，不上传、不扣费")
            confirmAction?.isEnabled = false
            useButton?.alpha = .40f
            updateDiptychRow()
        }
        if (captureSheet) {
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            empty.text = when {
                q.isBlank() && tab == "收藏" -> recipeCopy("还没有收藏 · 去分类里长按方案即可收藏")
                q.isBlank() && tab == mine -> recipeCopy("还没有保存的提示词")
                q.isNotBlank() -> recipeCopy("当前分类里没有匹配方案，切到「全部」再搜一次")
                else -> recipeCopy("没有匹配方案")
            }
        }
        count.text = if (rows.isEmpty())
            recipeCopy(if (q.isNotBlank()) "当前分类无匹配 · 切「全部」再搜" else "没有匹配方案")
            else getString(R.string.moon_recipe_count, rows.size)
        adapter.notifyDataSetChanged()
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
        search.hasFocus(), subcategories(groups[category]).isNotEmpty())
    fun updateSubVisibility() {
        val layout = if (captureSheet) viewport() else null
        val shown = layout?.showSubcategories ?: subcategories(groups[category]).isNotEmpty()
        val visibility = if (shown) View.VISIBLE else View.GONE
        if (subTabs.visibility != visibility) subTabs.visibility = visibility
        collapsedScope?.let { indicator ->
            val scope = layout?.collapsedScope(groups[category], state.subsection)
            val target = if (scope == null) View.GONE else View.VISIBLE
            if (indicator.visibility != target) indicator.visibility = target
            if (scope != null) {
                val clearable = state.subsection.isNotEmpty()
                val message = if (clearable) getString(R.string.moon_recipe_scope_filter, recipeCopy(scope)) else getString(R.string.moon_recipe_scope_search, recipeCopy(scope))
                if (indicator.text.toString() != message) indicator.text = message
                indicator.isClickable = clearable
                indicator.isFocusable = clearable
            }
        }
    }
    fun renderSub(resetScroll: Boolean) {
        val groups = subcategories(groups[category])
        updateSubVisibility()
        subChips.removeAllViews()
        if (resetScroll) subTabs.scrollTo(0,0)
        val options = if (captureSheet) groups else listOf("") + groups
        options.forEach { key ->
            subChips.addView(chip(recipeCopy(key.ifEmpty { "全部" })) {
                state.subsection = if (captureSheet && state.subsection == key) "" else key
                for (i in 0 until subChips.childCount) styleTab(subChips.getChildAt(i) as TextView, options[i] == state.subsection)
                refresh(); list.setSelection(0)
            }.apply { minHeight=dp(44);textSize=13f;styleTab(this,key == state.subsection) })
        }
        if (resetScroll && state.subsection.isNotEmpty()) {
            val selectedView = options.indexOf(state.subsection).takeIf { it >= 0 }?.let(subChips::getChildAt)
            subTabs.post { if (selectedView != null) subTabs.scrollTo(selectedView.left,0) }
        }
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
                minHeight = dp(44)
                gravity = Gravity.CENTER
                setPadding(dp(11), 0, dp(11), 0)
                setTextColor(ink)
                setOnClickListener {
                    val target = when {
                        top == MoonRecipeSubjects.topOf(groups[category]) -> category
                        children.isNotEmpty() -> groups.indexOf(children.first())
                        else -> groups.indexOf(top)
                    }
                    if (target >= 0) selectCategory(target)
                }
                styleTab(this, top == currentTop)
            })
        }
    }
    renderChildChips = {
        chips.removeAllViews()
        val children = MoonRecipeSubjects.childrenOf(MoonRecipeSubjects.topOf(groups[category]))
        // 特殊一级（我的/全部/收藏）无二级，整行隐藏；大类只有一个细分类
        // （双格）时也隐藏，避免重复 tab。
        tabs.visibility = if (children.size > 1) View.VISIBLE else View.GONE
        children.forEach { text ->
            val index = groups.indexOf(text)
            if (index < 0) return@forEach
            chips.addView(TextView(this).apply {
                this.text = recipeCopy(text)
                tag = index
                textSize = 13f
                minWidth = dp(44)
                minHeight = dp(44)
                gravity = Gravity.CENTER
                setPadding(dp(9), 0, dp(9), 0)
                setTextColor(ink)
                setOnClickListener { selectCategory(index) }
                styleTab(this, index == category)
            })
        }
    }
    swipe.onDrag = { dx ->
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            list.animate().cancel()
            list.translationX = (dx * .32f).coerceIn(-dp(58).toFloat(), dp(58).toFloat())
        }
    }
    swipe.onSwipe = { delta ->
        if (delta != 0 && category + delta in groups.indices) selectCategory(category + delta)
        else if (android.animation.ValueAnimator.areAnimatorsEnabled())
            list.animate().translationX(0f).alpha(1f).setDuration(155).start()
        else list.translationX = 0f
    }
    search.doAfterTextChanged { updateSubVisibility(); refresh() }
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
                    subjectSubcategories = groups.associateWith {
                        runCatching { archive.browseTags(all, it, favorites) }.getOrDefault(emptyList())
                    }
                    if (state.subsection !in subcategories(groups[category])) state.subsection = ""
                    renderTopChips()
                    renderChildChips()
                    renderSub(resetScroll = true)
                    refresh()
                    showMoonNotice(recipeCopy("提示词库已更新到 v${result.version}"))
                }
                is MoonPromptPack.FetchResult.UpToDate ->
                    showMoonNotice(recipeCopy("提示词库已是最新 v${result.version}"))
                MoonPromptPack.FetchResult.Failed ->
                    showMoonNotice(recipeCopy("网络失败，继续用本地提示词库"))
            }
        }
    }.apply { textSize = 11.5f; minWidth = dp(44) }
    when {
        searchRow != null -> searchRow.addView(refreshPackChip)
        extraRow != null -> extraRow.addView(refreshPackChip)
        else -> selectionLine.addView(refreshPackChip)
    }
    if (retro == null) {
        val drawable = optical.art().drawable.mutate()
        if (drawable is android.graphics.drawable.BitmapDrawable) drawable.gravity = Gravity.FILL
        drawable.alpha = if (captureSheet) 112 else 184
        body.background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(fill), drawable
        ))
        body.setPadding(dp(14), dp(6), dp(14), 0)
    }
    val builder = AlertDialog.Builder(this).setView(body)
    if (!captureSheet) builder.setTitle(title).setNegativeButton(recipeCopy("关闭"), null).setPositiveButton(recipeCopy("使用方案"), null)
    val dialog = builder.create()
    val visibleFrame = android.graphics.Rect()
    fun adaptCaptureViewport() {
        if (!captureSheet || body.height <= 0) return
        body.getWindowVisibleDisplayFrame(visibleFrame)
        val available = minOf(body.height, visibleFrame.height().takeIf { it > 0 } ?: body.height)
        usableHeight = (available / resources.displayMetrics.density).toInt()
        val layout = viewport()
        val compact = layout.compact
        if (shortViewport != compact) {
            shortViewport = compact
            expandCue?.visibility = if (compact) View.GONE else View.VISIBLE
            heading?.visibility = if (compact) View.GONE else View.VISIBLE
            val destination = if (compact) searchRow else heading
            if (destination != null && close != null && close.parent !== destination) {
                (close.parent as? ViewGroup)?.removeView(close)
                destination.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
        }
        val tabsVisibility = if (layout.showCategories) View.VISIBLE else View.GONE
        if (topTabs.visibility != tabsVisibility) topTabs.visibility = tabsVisibility
        val childVisibility = if (layout.showCategories &&
            MoonRecipeSubjects.childrenOf(MoonRecipeSubjects.topOf(groups[category])).size > 1)
            View.VISIBLE else View.GONE
        if (tabs.visibility != childVisibility) tabs.visibility = childVisibility
        val footerVisibility = if (layout.showConfirmation) View.VISIBLE else View.GONE
        if (selectionLine.visibility != footerVisibility) selectionLine.visibility = footerVisibility
        updateSubVisibility()
    }
    val viewportListener = android.view.ViewTreeObserver.OnGlobalLayoutListener { adaptCaptureViewport() }
    if (captureSheet) search.setOnFocusChangeListener { _, _ -> adaptCaptureViewport() }
    if (onExtra != null) (body.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.setOnClickListener {
        remember(); dialog.dismiss(); onExtra()
    }
    close?.setOnClickListener { dialog.dismiss() }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    list.setOnItemClickListener { _, _, index, _ ->
        val p = rows.getOrNull(index) ?: return@setOnItemClickListener
        draft = p
        updateCurrentCard()
        updateDiptychRow()
        noUpload.text = if (captureSheet) recipeCopy("已选 · 未上传") else getString(R.string.moon_recipe_chosen, recipeTitle(p, archive))
        detailsButton.visibility = View.VISIBLE
        (useButton ?: dialog.getButton(AlertDialog.BUTTON_POSITIVE))?.apply {
            isEnabled = true
            alpha = 1f
        }
        if (captureSheet && shortViewport && search.hasFocus()) {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken, 0)
            body.requestFocus()
        }
        adapter.notifyDataSetChanged()
    }
    list.setOnItemLongClickListener { _, _, index, _ ->
        val p = rows.getOrNull(index) ?: return@setOnItemLongClickListener false
        val draft = favorites.toMutableSet()
        val enable = if (!draft.remove(p.id)) draft.add(p.id) else false
        if (store.setFavorites(draft)) {
            favorites.clear()
            favorites.addAll(draft)
            refresh()
            showMoonNotice(if (enable) recipeCopy("已收藏") else recipeCopy("已取消收藏"))
        }
        true
    }
    dialog.setOnDismissListener {
        if (captureSheet) body.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(viewportListener)
        remember()
        onClosed?.invoke()
    }
    dialog.show()
    if (captureSheet) body.viewTreeObserver.addOnGlobalLayoutListener(viewportListener)
    var expanded = false
    fun resizeCaptureSheet(value: Boolean) {
        val window = dialog.window ?: return
        val availableDp = resources.configuration.screenHeightDp.takeIf { it > 0 } ?: 600
        // Short and landscape screens start roomier for readable controls.
        val fraction = if (value || availableDp < 420) .94f else if (availableDp < 500) .84f else .61f
        val row = list.firstVisiblePosition
        val offset = list.getChildAt(0)?.top ?: 0
        expanded = value
        expandCue?.apply {
            text = if (value) recipeCopy("下拉收回") else recipeCopy("上拉展开")
            contentDescription = if (value) recipeCopy("收起 AI 方案") else recipeCopy("展开 AI 方案")
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (value) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up, 0, 0, 0
            )
        }
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, dp((availableDp * fraction).toInt()))
        if (list.childCount > 0) list.setSelectionFromTop(row, offset)
    }
    dialog.window?.let { window ->
        if (captureSheet) {
            window.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
                val radius = dp(22).toFloat()
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
                setColor(fill)
            })
            window.setGravity(Gravity.BOTTOM)
            window.setDimAmount(.08f)
            resizeCaptureSheet(false)
            expandCue?.setOnClickListener { resizeCaptureSheet(!expanded) }
            expandCue?.installVerticalExpandCue(
                onExpand = { if (!expanded) resizeCaptureSheet(true) },
                onCollapse = { if (expanded) resizeCaptureSheet(false) else dialog.dismiss() }
            )
        } else {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(fill))
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ink)
    confirmAction = useButton ?: dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    confirmAction?.apply {
        if (retro != null) setTextColor(ink)
        isEnabled = false
        setOnClickListener {
            val p = draft?.takeIf { chosen -> rows.any { it.id == chosen.id } } ?: return@setOnClickListener
            remember()
            dialog.dismiss()
            onSelect(p)
        }
    }
    val savedFirst = state.first
    val savedOffset = state.offset
    if (state.mineOnly) { state.mineOnly = false; selectCategory(groups.indexOf(mine), animated = false) }
    else selectCategory(category, animated = false)
    updateDiptychRow()
    state.hasOpened = true
    val focus = state.focusId
    if (focus != null) {
        val pos = rows.indexOfFirst { it.id == focus }
        if (pos >= 0) list.setSelection(pos)
        state.focusId = null
    } else list.setSelectionFromTop(savedFirst.coerceIn(0, (rows.size - 1).coerceAtLeast(0)), savedOffset)
    return dialog
}

private class GradePresetRow(context: Context, private val compact: Boolean, private val retro: MoonRetroPalette?) : LinearLayout(context) {
    private fun dp(px: Int) = (px * resources.displayMetrics.density + 0.5f).toInt()
    private val artwork = androidx.appcompat.widget.AppCompatImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val title = TextView(context).apply {
        textSize = 14f
        maxLines = 2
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
    private val tile: FrameLayout

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(if (compact) 52 else 76)
        setPadding(dp(4), dp(5), dp(7), dp(5))
        tile = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = retro?.let { MoonRetroMaterial.plate(dp(6).toFloat(), palette = it) } ?: context.moonPickerOutline()
            addView(artwork, FrameLayout.LayoutParams(-1, -1))
        }
        val meta = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(details, LayoutParams(-1, -2).apply { topMargin = dp(3) })
            if (!compact) addView(note, LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(marker, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        val tileSize = dp(if (compact) 42 else 64)
        addView(tile, LayoutParams(tileSize, tileSize))
        addView(meta, LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    }

    fun bind(preset: GradePreset, localizedTitle: String, mark: String, category: String, chosen: Boolean,
             bindHistory: ((ImageView, GradePreset) -> Boolean)?) {
        isActivated = chosen
        androidx.core.view.ViewCompat.setStateDescription(this, if (chosen) context.recipeCopy("待使用") else null)

        val actual = bindHistory?.invoke(artwork, preset) == true
        tile.visibility = if (actual || compact) View.VISIBLE else View.GONE
        tile.background = retro?.let { MoonRetroMaterial.plate(dp(6).toFloat(), chosen, it) } ?: context.moonPickerOutline(chosen)
        title.text = localizedTitle
        details.text = category + (if (preset.custom) context.recipeCopy(" · 自定义") else "") +
            (if (actual) context.recipeCopy(" · 效果示意") else if (preset.id.startsWith("ml-")) { if (compact) context.recipeCopy(" · 无参考图") else context.recipeCopy(" · 待制图") } else "")
        note.text = MoonRecipePresentation.summary(context, preset) ?: if (preset.custom || MoonRecipePresentation.isChinese(context))
            preset.recipe.direction.substringAfterLast("\n\n").replace(Regex("\\s+"), " ")
        else ""
        marker.text = mark
        marker.visibility = if (mark.isEmpty()) View.GONE else View.VISIBLE
    }
}

private class GradeCategorySwipe(context: Context) : FrameLayout(context) {
    var onSwipe: ((Int) -> Unit)? = null
    var onDrag: ((Float) -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var x = 0f
    private var y = 0f
    private var captured = false
    private var handlingEmptyList = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = event.x; y = event.y; captured = false; handlingEmptyList = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - x)
                if (dx > slop && dx > abs(event.y - y) * 1.35f) {
                    captured = true
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            handlingEmptyList = true
            return true
        }
        if (!captured && !handlingEmptyList) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (captured) onDrag?.invoke(event.x - x)
            MotionEvent.ACTION_UP -> {
                val delta = event.x - x
                if (abs(delta) >= 35f * resources.displayMetrics.density && abs(delta) > abs(event.y - y) * 1.35f) {
                    onSwipe?.invoke(if (delta < 0) 1 else -1)
                } else onSwipe?.invoke(0)
                captured = false
                handlingEmptyList = false
            }
            MotionEvent.ACTION_CANCEL -> { onSwipe?.invoke(0); captured = false; handlingEmptyList = false }
        }
        return true
    }
}
