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
    MoonRecipeSubjects.load(this)
    val mine = MoonRecipeSubjects.personalTab
    val groups = MoonRecipeSubjects.browseTabs()
    var category = state.category.coerceIn(groups.indices)
    if (captureSheet && !state.hasOpened) category = groups.indexOf("收藏")
    var subjectSubcategories = groups.associateWith {
        runCatching { archive.browseTags(all, it, favorites) }.getOrDefault(emptyList())
    }
    fun subcategories(tab: String) = subjectSubcategories[tab].orEmpty()
    state.subsection = "" // 分类最多两级（Otto 2026-12-23）：不再有标签子分类层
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

    // 双格开关常驻：面板/当前卡/详情共用同一状态，Otto 反馈找不到就不再藏。
    MoonDiptych.load(this)
    val diptychSwitches = mutableListOf<MoonDiptychSwitch>()
    var updateDiptychRow: () -> Unit = {}
    fun diptychSwitch(): MoonDiptychSwitch =
        MoonDiptychSwitch(this, ink, fill, quietInk) { updateDiptychRow() }
            .also { diptychSwitches += it }
    // 方案详情：参考图大图 + 双格开关 + 提示词全文。
    fun showPresetDetail(shown: GradePreset, extra: String = "") {
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = recipeCopy("参考图")
        }
        val hasCover = bindActualPreview?.invoke(cover, shown) == true ||
            MoonRecipeCoverFallback.bind(this, cover, shown.id, archive.find(shown)?.coverUrl)
        val supported = MoonDiptych.supports(shown.recipe.direction)
        val isEntry = MoonDiptych.isDiptychEntry(archive.find(shown.id)?.section, shown.recipe.direction)
        val detailSwitch = diptychSwitch()
        detailSwitch.refresh(!(isEntry && !supported))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            if (hasCover) addView(cover, LinearLayout.LayoutParams(-1, dp(320)))
            addView(detailSwitch, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (isEntry && !supported) addView(TextView(context).apply {
                text = recipeCopy("这条是整幅构图，没有单格版，按原文冲洗。")
                textSize = 11.5f; setTextColor(quietInk)
                setPadding(0, dp(4), 0, 0)
            })
            addView(TextView(context).apply {
                text = MoonRecipePresentation.promptDetail(this@showPresetLibrary, shown) +
                    if (extra.isNotBlank()) "\n\n" + extra else ""
                textSize = 13f; setTextColor(ink)
                setPadding(0, dp(10), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(recipeTitle(shown, archive))
            .setView(android.widget.ScrollView(this).apply { addView(content) })
            .setPositiveButton(recipeCopy("返回"), null)
            .showMoonConfirmation(this)
    }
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
        val cardCover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = recipeCopy("当前方案参考图")
        }
        val cardTop = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(cardCover, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(10) })
            addView(cardWords, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "›"
                textSize = 16.5f
                setTextColor(quietInk)
                setPadding(dp(8), 0, 0, 0)
            })
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(raised)
            }
            addView(cardTop, LinearLayout.LayoutParams(-1, -2))
            // AI直出当前方案处（上滑呈现）直接带单格开关，不用再去列表里找。
            addView(diptychSwitch(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            isFocusable = true
            setOnClickListener {
                val shown = draft ?: active
                if (shown != null) showPresetDetail(shown,
                    recipeCopy("切换方案：在下方列表选一个，点「使用方案」生效。编辑自定义提示词在设置 · 方案库。"))
            }
        }
        updateCurrentCard = {
            val shown = draft ?: active
            val hasCover = shown != null &&
                (bindActualPreview?.invoke(cardCover, shown) == true ||
                    MoonRecipeCoverFallback.bind(this, cardCover, shown.id, archive.find(shown)?.coverUrl))
            cardCover.visibility = if (hasCover) View.VISIBLE else View.GONE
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
        setPadding(0, 0, 0, 0)
    }
    val list = ListView(this).apply {
        isNestedScrollingEnabled = true
        divider = null
        clipToPadding = false
    }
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
        showPresetDetail(chosen)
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
    if (!captureSheet) body.addView(selectionLine)
    val empty = TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(quietInk)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        visibility = View.GONE
    }
    if (captureSheet) body.addView(empty)

    // 双格单格切换常驻列表上方（所有分类都可见，Otto 两次反馈找不到）；
    // 不支持切分的双格条目置灰+说明，其余时候可预先切模式。
    val diptychNote = TextView(this).apply {
        textSize = 11.5f
        setTextColor(quietInk)
        visibility = View.GONE
        setPadding(dp(4), 0, dp(4), dp(2))
    }
    updateDiptychRow = {
        val shown = draft ?: all.firstOrNull { it.id == activeId }
        val section = shown?.let { archive.find(it.id)?.section }
        val isEntry = shown != null && MoonDiptych.isDiptychEntry(section, shown.recipe.direction)
        val supported = shown != null && MoonDiptych.supports(shown.recipe.direction)
        val enabled = !(isEntry && !supported)
        diptychSwitches.forEach { it.refresh(enabled) }
        diptychNote.visibility = if (!enabled) View.VISIBLE else View.GONE
        if (!enabled) diptychNote.text = recipeCopy("这条是整幅构图，没有单格版，按原文冲洗。")
    }
    // 模式开关不是分类层级：与计数同行紧凑呈现，不单独占一整行。
    body.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(diptychSwitch(), LinearLayout.LayoutParams(0, -2, 1f))
        if (!captureSheet) addView(count, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(8)
        })
    }, LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(dp(4), dp(2), dp(4), dp(2))
    })
    body.addView(diptychNote)
    body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    if (captureSheet) body.addView(selectionLine)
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
            row.bind(p, recipeTitle(p, archive), mark, archive.discoveryTags(p, groups[category]).map { recipeCopy(it) }.joinToString(" · ").ifBlank { label(p.recipe.category) }, p.id == draft?.id, bindActualPreview, archive.find(p)?.coverUrl)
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
    fun refresh(resetBatch: Boolean = true) {
        if (resetBatch) shownCount = 60
        val q = search.text.toString().trim()
        val tab = groups[category]
        // 两级封顶：非双格大类没有二级，选中即合并该大类全部细分类；
        // 双格二级按作者选（tab 为「双格」或作者代码），特殊一级原样。
        val top = MoonRecipeSubjects.topOf(tab)
        val merged = if (top !in listOf(mine, "全部", "收藏", "双格"))
            MoonRecipeSubjects.childrenOf(top) else emptyList()
        rows = try {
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
                    state.subsection = ""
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
            MoonRecipeSubjects.topOf(groups[category]) == "双格" &&
            MoonRecipeSubjects.childrenOf("双格").size > 1)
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
            refresh(resetBatch = false)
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
        if (pos >= 0) { ensureShown(pos); adapter.notifyDataSetChanged(); list.setSelection(pos) }
        state.focusId = null
    } else {
        val target = savedFirst.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
        ensureShown(target); adapter.notifyDataSetChanged()
        list.setSelectionFromTop(target, savedOffset)
    }
    return dialog
}

private class GradePresetRow(context: Context, private val compact: Boolean, private val retro: MoonRetroPalette?) : LinearLayout(context) {
    private fun dp(px: Int) = (px * resources.displayMetrics.density + 0.5f).toInt()
    private val artwork = androidx.appcompat.widget.AppCompatImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val title = TextView(context).apply {
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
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
        // 上下滑大图卡片：参考图整幅呈现，标题/标签在图下（Otto 2026-12-22）。
        orientation = VERTICAL
        setPadding(dp(4), dp(6), dp(4), dp(10))
        tile = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = retro?.let { MoonRetroMaterial.plate(dp(8).toFloat(), palette = it) } ?: context.moonPickerOutline()
            addView(artwork, FrameLayout.LayoutParams(-1, -1))
        }
        addView(tile, LayoutParams(-1, dp(if (compact) 200 else 260)))
        val meta = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(8), dp(2), 0)
            addView(title)
            addView(details, LayoutParams(-1, -2).apply { topMargin = dp(3) })
            addView(note, LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(marker, LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        addView(meta, LayoutParams(-1, -2))
    }

    fun bind(preset: GradePreset, localizedTitle: String, mark: String, category: String, chosen: Boolean,
             bindHistory: ((ImageView, GradePreset) -> Boolean)?, coverUrl: String? = null) {
        isActivated = chosen
        androidx.core.view.ViewCompat.setStateDescription(this, if (chosen) context.recipeCopy("待使用") else null)

        val bound = bindHistory?.invoke(artwork, preset) == true
        val actual = bound || MoonRecipeCoverFallback.bind(context, artwork, preset.id, coverUrl)
        tile.visibility = if (actual) View.VISIBLE else View.GONE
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


/**
 * 参考图兜底 + 封面懒加载（Otto 2026-12-23：库扩到几百条，新封面不再
 * 全打包进 APK）。顺序：内存 LRU -> assets/recipe_art/<id>.webp（已有
 * 资产优先，离线可用）-> filesDir/recipe_covers/<id>.webp 磁盘缓存 ->
 * pack 的 cover_url 异步下载落盘。只允许 https://moon.oblivia.cc/ 前缀，
 * 防坏包任意 URL；下载中占位（返回 true 让行保留图位）、失败静默无图
 * 且 5 分钟内不重试（防滚动反复触发）；行复用靠 view.tag=presetId 校验，
 * 迟到的下载不会错图到已复用的行上。
 */
internal object MoonRecipeCoverFallback {
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.allocationByteCount
    }
    @Volatile private var files: Set<String>? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val executor = java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
        Thread(r, "moon-cover").apply { isDaemon = true }
    }
    private val client by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    private val lock = Any()
    private val pending = mutableMapOf<String, MutableList<java.lang.ref.WeakReference<ImageView>>>()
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
        view.setImageDrawable(bitmap?.let {
            android.graphics.drawable.BitmapDrawable(view.resources, it)
        })
    }

    fun bind(context: Context, view: ImageView, presetId: String, coverUrl: String? = null): Boolean {
        view.tag = presetId
        cache.get(presetId)?.let { show(view, it); return true }
        val names = files ?: runCatching {
            context.assets.list("recipe_art").orEmpty().toHashSet()
        }.getOrDefault(emptySet<String>()).also { files = it }
        val filename = "$presetId.webp"
        if (filename in names) {
            val bitmap = decodeSampled {
                runCatching { context.assets.open("recipe_art/$filename") }.getOrNull()
            }?.also { cache.put(presetId, it) }
            show(view, bitmap)
            if (bitmap != null) return true
        }
        // 磁盘缓存（之前懒加载下载的封面），离线可用。
        val safeId = presetId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }
        val diskFile = safeId?.let {
            java.io.File(java.io.File(context.applicationContext.filesDir, "recipe_covers"), "$it.webp")
        }
        if (diskFile != null && diskFile.isFile && diskFile.length() > 0) {
            val bitmap = decodeSampled {
                runCatching { java.io.FileInputStream(diskFile) }.getOrNull()
            }?.also { cache.put(presetId, it) }
            if (bitmap != null) { show(view, bitmap); return true }
            runCatching { diskFile.delete() }
        }
        val url = validCoverUrl(coverUrl)
        if (url == null || diskFile == null) { show(view, null); return false }
        synchronized(lock) {
            val failed = failedAt[presetId]
            if (failed != null && System.currentTimeMillis() - failed < 5 * 60 * 1000L) {
                show(view, null); return false
            }
            val waiters = pending[presetId]
            if (waiters != null) {
                waiters += java.lang.ref.WeakReference(view)
                show(view, null)
                return true
            }
            pending[presetId] = mutableListOf(java.lang.ref.WeakReference(view))
        }
        show(view, null)
        val app = context.applicationContext
        executor.execute {
            val bitmap = try {
                download(app, url, diskFile)?.also { cache.put(presetId, it) }
            } catch (t: Throwable) { null }
            val waiters = synchronized(lock) {
                if (bitmap == null) failedAt[presetId] = System.currentTimeMillis()
                pending.remove(presetId).orEmpty()
            }
            if (bitmap != null) mainHandler.post {
                waiters.forEach { ref ->
                    val target = ref.get()
                    if (target != null && target.tag == presetId) show(target, bitmap)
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
                contentDescription = context.recipeCopy("双格模式：$text")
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
