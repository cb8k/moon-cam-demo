package io.github.mooncam.app

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.text.InputFilter
import androidx.core.widget.doOnTextChanged
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import kotlin.math.min

/** Static photo-aligned drawing. Never references captured frame data. */
internal object MoonDirectorFashion {
    data class Art(val res: Int, val category: String, val shape: Int)
    fun art(id: String) = when (id) {
        "street-third" -> Art(R.drawable.moon_pose_street, "他拍", 0)
        "moon_director_selfie_hand" -> Art(R.drawable.moon_pose_selfie, "自拍", 1)
        else -> null
    }

    private const val ratio = .75f
    fun fitted(frame: RectF): RectF {
        val h = min(frame.height(), frame.width() / ratio)
        val w = h * ratio
        return RectF(frame.centerX() - w / 2, frame.centerY() - h / 2,
            frame.centerX() + w / 2, frame.centerY() + h / 2)
    }

    fun paint(canvas: Canvas, bounds: RectF, art: Art, density: Float, stroke: Paint, path: Path) {
        if (bounds.isEmpty) return
        val b = fitted(bounds)
        val s = canvas.save()
        canvas.translate(b.left, b.top)
        fun m(x: Float,y: Float) = path.moveTo(b.width()*x,b.height()*y)
        fun l(x: Float,y: Float) = path.lineTo(b.width()*x,b.height()*y)
        fun q(x: Float,y: Float,x2: Float,y2: Float) =
            path.quadTo(b.width()*x,b.height()*y,b.width()*x2,b.height()*y2)
        fun draw(channels: Int, dashed: Boolean = false) {
            stroke.pathEffect = if (dashed) android.graphics.DashPathEffect(floatArrayOf(4*density, 4*density), 0f) else null
            stroke.color = Color.argb(218, 15, 21, 34)
            stroke.strokeWidth = 3.75f*density
            canvas.drawPath(path,stroke)
            stroke.color = Color.argb(channels, 255, 250, 247)
            stroke.strokeWidth = 1.85f*density
            canvas.drawPath(path,stroke)
            stroke.pathEffect = null
            path.rewind()
        }
        path.rewind()
        if (art.shape == 0) {
            // Independent landmarks manually aligned to the clean street-pose asset.
            m(.375f,.209f); q(.370f,.166f,.427f,.164f); q(.504f,.154f,.501f,.217f)
            q(.494f,.270f,.458f,.289f); q(.416f,.295f,.389f,.266f); q(.366f,.242f,.375f,.209f)
            m(.402f,.222f); l(.491f,.210f)
            m(.451f,.181f); q(.456f,.222f,.467f,.249f); l(.462f,.272f)
            draw(247)
            m(.362f,.310f); q(.318f,.355f,.310f,.447f)
            m(.476f,.323f); q(.559f,.284f,.640f,.246f); l(.564f,.174f); l(.458f,.145f)
            draw(221,true)
        } else {
            m(.332f,.300f); q(.309f,.202f,.405f,.182f); q(.530f,.155f,.620f,.205f)
            q(.682f,.251f,.639f,.367f); q(.610f,.444f,.550f,.485f)
            q(.464f,.522f,.389f,.432f); q(.349f,.398f,.332f,.300f)
            m(.409f,.313f); l(.585f,.305f)
            m(.482f,.225f); q(.497f,.312f,.508f,.403f); l(.511f,.450f)
            draw(247)
            m(.313f,.373f); l(.414f,.447f); l(.320f,.638f); l(.177f,.735f)
            m(.590f,.479f); q(.669f,.532f,.805f,.601f); l(.912f,.749f)
            draw(221,true)
        }
        canvas.restoreToCount(s)
    }
}

/** The horizontal recommendation strip stays compact. Only the library opens this waterfall. */
internal class MoonDirectorWaterfall(
    private val context: Context,
    night: Boolean,
    private val models: List<MoonDirectorPanel.Template>,
    private val onSelect: (String)->Unit
) {
    private val palette = DirectorPalette(context, night)
    private fun dp(n: Int) = palette.dp(n)
    private val dialog = Dialog(context)
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(14))
    }
    private val atlas by lazy { MoonDirectorPanel.atlasBitmap(context) }
    private val referenceTab = "@aligned"
    private val photoTab = "@photo"
    private var selectedTab = "自拍"
    private var query = ""
    private var searchOpen = false
    private var tabScrollX = 0
    private val prefs = context.getSharedPreferences("moon_director_library_v1", Context.MODE_PRIVATE)
    private var favorites = MoonDirectorLibraryIndex.decode(prefs.getString("favorites", null),180)
    private val recent = MoonDirectorLibraryIndex.decode(prefs.getString("recent", null),12)
    companion object {
        fun noteUsed(context: Context, id: String) {
            if (!MoonDirectorLibraryIndex.eligible(id)) return
            val p = context.getSharedPreferences("moon_director_library_v1", Context.MODE_PRIVATE)
            val latest = MoonDirectorLibraryIndex.decode(p.getString("recent", null),12)
            p.edit().putString("recent",MoonDirectorLibraryIndex.recent(latest,id).joinToString(",")).apply()
        }
    }
    private fun favoriteButton(item: MoonDirectorPanel.Template, after: ()->Unit = {}) =
        palette.pill("☆",false).apply {
            fun refresh() {
                val active = item.id in favorites
                text = if (active) "★" else "☆"
                contentDescription = MoonI18n.tr(context, if (active) "取消收藏 ${item.title}" else "收藏 ${item.title}")
                isSelected = active
            }
            refresh()
            setOnClickListener {
                favorites = MoonDirectorLibraryIndex.toggle(favorites,item.id)
                prefs.edit().putString("favorites", favorites.joinToString(",")).apply()
                refresh(); after()
            }
        }
    private fun button(text: String, f: ()->Unit) = palette.pill(text, false).apply {
        minHeight = dp(48); setPadding(dp(12), 0, dp(12), 0); setOnClickListener { f() }
    }
    fun open() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val surface = palette.material(root)
        root.layoutParams = FrameLayout.LayoutParams(-1,-1)
        dialog.setContentView(surface)
        dialog.setOnKeyListener { _, key, evt ->
            if (key == android.view.KeyEvent.KEYCODE_BACK && evt.action == android.view.KeyEvent.ACTION_UP && detailOpen) {
                gallery(); true
            } else false
        }
        gallery()
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, (context.resources.displayMetrics.heightPixels * .88f).toInt())
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
        }
    }

    private var detailOpen = false
    private fun header(title: String, action: View? = null, back: ()->Unit) {
        val bar = LinearLayout(context).apply { gravity=Gravity.CENTER_VERTICAL }
        bar.addView(button("‹",back).apply { contentDescription=MoonI18n.tr(context, "返回") }, LinearLayout.LayoutParams(dp(48),dp(48)))
        bar.addView(palette.label(title,22).apply {
            gravity=Gravity.CENTER_VERTICAL
            setTypeface(null, android.graphics.Typeface.BOLD)
        },LinearLayout.LayoutParams(0,dp(48),1f))
        if (action != null) bar.addView(action,LinearLayout.LayoutParams(-2,dp(48)))
        root.addView(bar)
    }
    private fun catalogCategory(item: MoonDirectorPanel.Template): String =
        MoonDirectorFashion.art(item.id)?.category ?: when (item.category) {
            "人像" -> "他拍"
            "情侣" -> "合影"
            "集体" -> "集体照"
            else -> item.category
        }

    private fun placementDiagram(item: MoonDirectorPanel.Template): View =
        MoonDirectorGuideCard(context, item.customGuide ?: MoonDirectorTemplate.find(item.id))

    private fun canOpenDetail(item: MoonDirectorPanel.Template): Boolean {
        val id = item.id
        return item.customGuide != null || MoonDirectorReferenceStore.isReferenceId(id) ||
            MoonLicensedDirectorPhotos.find(id) != null ||
            MoonDirectorFashion.art(id) != null ||
            MoonDirectorGuideGeometry.hasGeometry(MoonDirectorTemplate.find(id))
    }

    private fun matchesSearch(item: MoonDirectorPanel.Template, words: List<String>): Boolean {
        if (words.isEmpty()) return true
        val template = item.customGuide ?: MoonDirectorTemplate.find(item.id)
        return MoonDirectorLibraryIndex.matchesWords(words, item.title, item.subtitle, catalogCategory(item),
            template?.rule.orEmpty(), template?.keywords?.joinToString(" ").orEmpty())
    }

    private fun openDetail(item: MoonDirectorPanel.Template) {
        // The previous grid may still be visible for one typing interval.
        if (!matchesSearch(item, MoonDirectorLibraryIndex.queryWords(query))) return
        val real = MoonLicensedDirectorPhotos.find(item.id)
        val art = MoonDirectorFashion.art(item.id)
        when {
            MoonDirectorReferenceStore.isReferenceId(item.id) || item.customGuide?.usesPackPhoto == true -> detailLocal(item)
            real != null -> detailLicensed(item,real)
            art != null -> detail(item,art)
            MoonDirectorGuideGeometry.hasGeometry(item.customGuide ?: MoonDirectorTemplate.find(item.id)) -> detailSchematic(item)
            else -> choose(item)
        }
    }

    private fun choose(item: MoonDirectorPanel.Template) { dialog.dismiss(); onSelect(item.id) }
    private fun gallery() {
        detailOpen=false
        root.removeAllViews()
        header("构图模板",button(if(searchOpen) "关闭搜索" else "搜索") {
            searchOpen = !searchOpen
            if(!searchOpen) query = ""
            gallery()
        }) { dialog.dismiss() }
        val search = if (searchOpen) EditText(context).apply {
            hint = MoonI18n.tr(context, "搜索构图")
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            filters = arrayOf(InputFilter.LengthFilter(120))
            setSingleLine()
            setTextColor(palette.ink); setHintTextColor(palette.quiet)
            setPadding(dp(12),0,dp(12),0)
            background = palette.shape(palette.tile,12)
            setText(query)
        }.also { root.addView(it,LinearLayout.LayoutParams(-1,dp(48))) } else null
        val tabs=LinearLayout(context)
        val tabLabels = listOf("自拍","他拍",MoonDirectorPortraitFilter.MEN,MoonDirectorPortraitFilter.WOMEN,"合影","集体照",referenceTab,photoTab,"全部","自定义","收藏","最近") +
            MoonDirectorTemplate.nonPersonCategories.filter { category -> models.any { it.category == category } }
        val tabStrip = HorizontalScrollView(context)
        tabLabels.forEach { label ->
            val display = when (label) {
                referenceTab -> context.getString(R.string.moon_director_reference_tab)
                photoTab -> context.getString(R.string.moon_director_reference_photo)
                "自定义" -> context.getString(R.string.moon_local_ref_custom_tab)
                "自拍" -> context.getString(R.string.moon_director_lane_selfie)
                "他拍" -> context.getString(R.string.moon_director_lane_portrait)
                MoonDirectorPortraitFilter.MEN -> context.getString(R.string.moon_director_lane_men)
                MoonDirectorPortraitFilter.WOMEN -> context.getString(R.string.moon_director_lane_women)
                "合影" -> context.getString(R.string.moon_director_lane_duo)
                "集体照" -> context.getString(R.string.moon_director_lane_group)
                else -> label
            }
            tabs.addView(palette.pill(display, selectedTab==label).apply {
                setPadding(dp(12),0,dp(12),0)
                setOnClickListener {
                    tabScrollX=tabStrip.scrollX
                    selectedTab=label
                    gallery()
                }
            }, LinearLayout.LayoutParams(-2,dp(45)))
        }
        tabStrip.isHorizontalScrollBarEnabled=false
        tabStrip.addView(tabs)
        root.addView(tabStrip)
        tabStrip.post { tabStrip.scrollTo(tabScrollX,0) }
        if (selectedTab == "自定义") models.firstOrNull { it.id == MoonDirectorLibraryIndex.IMPORT }?.let { item ->
            root.addView(button(context.getString(R.string.moon_local_ref_import)) { choose(item) }, LinearLayout.LayoutParams(-1, dp(48)))
        }
        if (selectedTab == "自定义") models.firstOrNull { it.id == MoonDirectorLibraryIndex.PACK_PREVIEW }?.let { item ->
            root.addView(button(context.getString(R.string.moon_pack_preview_title)) { choose(item) }, LinearLayout.LayoutParams(-1, dp(48)))
        }
        val scroll=ScrollView(context).apply { isFillViewport=false }
        val stack=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        scroll.addView(stack)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        renderResults(stack)
        if (search != null) {
            // A keypress used to recreate the entire photo grid and queue image reads.
            // Retain the text immediately, but only rebuild after the current burst of typing.
            val applySearch = Runnable { if (stack.isAttachedToWindow) renderResults(stack) }
            stack.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) { view.removeCallbacks(applySearch) }
            })
            search.doOnTextChanged { value, _, _, _ ->
                val next = value?.toString().orEmpty()
                if (query != next) {
                    query = next
                    stack.removeCallbacks(applySearch)
                    if (next.isEmpty()) renderResults(stack) else stack.postDelayed(applySearch, 140L)
                }
            }
        }
    }
    private fun renderResults(stack: LinearLayout) {
        stack.removeAllViews()
        val words = MoonDirectorLibraryIndex.queryWords(query)
        val filtered=models.filter { item ->
            val category=catalogCategory(item)
            val inTab=when(selectedTab) {
                "收藏" -> item.id in favorites
                "最近" -> item.id in recent
                "全部" -> true
                referenceTab -> item.hasAlignedReference()
                photoTab -> item.source() == MoonDirectorPanel.Source.PHOTO
                MoonDirectorPortraitFilter.MEN, MoonDirectorPortraitFilter.WOMEN ->
                    MoonDirectorPortraitFilter.matches(selectedTab, item.id,
                        MoonDirectorTemplate.portraitLane(item.id, item.category), item.hasAlignedReference())
                else -> category==selectedTab
            }
            inTab && item.id != MoonDirectorLibraryIndex.CLEAR && item.id != MoonDirectorLibraryIndex.PACK_PREVIEW &&
                ((query.isBlank() && selectedTab != "自定义") || item.id != MoonDirectorLibraryIndex.IMPORT) &&
                matchesSearch(item, words)
        }.let { items ->
            if (selectedTab == "最近") items.sortedBy { recent.indexOf(it.id) }
            else items.sortedWith(compareBy<MoonDirectorPanel.Template>(
                { MoonDirectorTemplate.portraitLane(it.id, it.category) }, { it.source().ordinal }
            ))
        }
        val good=filtered.filter { canOpenDetail(it) }
        val rest=filtered.filterNot { canOpenDetail(it) }
        if (filtered.isEmpty()) stack.addView(palette.label(when {
            query.isNotBlank() -> "没有匹配的构图"
            selectedTab=="收藏" -> "还没有收藏"
            selectedTab=="最近" -> "还没有用过构图"
            selectedTab=="自定义" -> context.getString(R.string.moon_local_ref_empty)
            else -> "这组参考图还在校对，暂未上架。"
        },15).apply {
            setPadding(dp(12),dp(32),dp(12),dp(20))
        })
        val columns=LinearLayout(context).apply { setBaselineAligned(false) }
        val sides=List(2) { LinearLayout(context).apply { orientation=LinearLayout.VERTICAL } }
        sides.forEachIndexed { i,v -> columns.addView(v,LinearLayout.LayoutParams(0,-2,1f).apply {
            if(i==1) marginStart=dp(10)
        }) }
        val columnWidth=(context.resources.configuration.screenWidthDp - 42).coerceAtLeast(150)/2
        good.forEachIndexed { i,item ->
            val art=MoonDirectorFashion.art(item.id)
            val real=MoonLicensedDirectorPhotos.find(item.id)
            val localPhoto = MoonDirectorReferenceStore.isReferenceId(item.id) || item.customGuide?.usesPackPhoto == true
            val format = context.getString(item.source().label)
            sides[i%2].addView(LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL; background=palette.shape(palette.tile,16)
                clipToOutline=true; isFocusable=true
                contentDescription="${item.title}，${catalogCategory(item)}，$format"
                setOnClickListener { openDetail(item) }
                val photo = when {
                    localPhoto -> MoonLocalDirectorPhoto(context, item.id, 256, item.customGuide)
                    real != null -> MoonLicensedDirectorPhotos.SquarePhoto(context,real).apply { showLines(true) }
                    art != null -> Photo(context,art,true)
                    else -> placementDiagram(item)
                }
                addView(photo,LinearLayout.LayoutParams(-1,dp(if (art != null || real?.aspect == .75f) columnWidth*4/3 else columnWidth)))
                addView(palette.label(item.title,15).apply {
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPadding(dp(10),dp(4),dp(8),0); gravity=Gravity.CENTER_VERTICAL
                },LinearLayout.LayoutParams(-1,dp(30)))
                addView(palette.label(format,11).apply {
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPadding(dp(10),0,dp(8),dp(5)); gravity=Gravity.CENTER_VERTICAL
                    setTextColor(palette.quiet); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
                },LinearLayout.LayoutParams(-1,dp(23)))
            })
        }
        if(good.isNotEmpty()) stack.addView(columns)
        if(rest.isNotEmpty()) {
            if(selectedTab=="全部") stack.addView(palette.label("其他构图与本机参考",14).apply {
                setPadding(dp(8),dp(18),0,dp(7))
            })
            rest.sortedBy { if(it.id=="moon_director_import") 0 else if(it.category=="自定义") 1 else 2 }
                .forEach { item ->
                    val entry=button(item.title) { choose(item) }.apply {
                        contentDescription=listOf(item.title,item.subtitle).filter(String::isNotBlank).joinToString("，")
                    }
                    val row=LinearLayout(context).apply {
                        addView(entry,LinearLayout.LayoutParams(0,dp(49),1f))
                        if(MoonDirectorLibraryIndex.eligible(item.id))
                            addView(favoriteButton(item) { if(selectedTab=="收藏") renderResults(stack) },
                                LinearLayout.LayoutParams(dp(48),dp(49)))
                    }
                    stack.addView(row)
                }
        }

    }
    private fun detailLocal(item: MoonDirectorPanel.Template) {
        detailOpen = true
        root.removeAllViews()
        header(item.title, favoriteButton(item)) { gallery() }
        val photo = MoonLocalDirectorPhoto(context, item.id, 720, item.customGuide).apply {
            contentDescription = context.getString(R.string.moon_local_ref_description)
        }
        root.addView(photo, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(palette.label(context.getString(R.string.moon_local_ref_static), 13).apply {
            setPadding(dp(10), dp(4), dp(10), dp(7))
        })
        val actions = LinearLayout(context)
        var lines = true
        val toggle = button(context.getString(R.string.moon_local_ref_original)) {}
        toggle.setOnClickListener {
            lines = !lines
            photo.showLines(lines)
            toggle.text = if (lines) context.getString(R.string.moon_local_ref_original) else context.getString(R.string.moon_local_ref_show_lines)
        }
        actions.addView(toggle, LinearLayout.LayoutParams(0, dp(52), 1f))
        val use = palette.pill(context.getString(R.string.moon_local_ref_use), true).apply { setOnClickListener { choose(item) } }
        photo.onReady = { ready ->
            use.isEnabled = ready
            toggle.isEnabled = ready
            use.alpha = if (ready) 1f else .45f
            toggle.alpha = use.alpha
        }
        actions.addView(use, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(8) })
        root.addView(actions)
    }

    private fun detailLicensed(item: MoonDirectorPanel.Template, credit: MoonLicensedDirectorPhotos.Credit) {
        detailOpen=true
        root.removeAllViews()
        header(item.title,favoriteButton(item)){ gallery() }
        val photo=MoonLicensedDirectorPhotos.SquarePhoto(context,credit).apply { showLines(true) }
        root.addView(photo,LinearLayout.LayoutParams(-1,0,1f))
        if (MoonDirectorPortraitPilot.contains(item.id)) {
            root.addView(palette.label(context.getString(R.string.moon_director_pilot_aspect_note), 12).apply {
                setTextColor(palette.quiet); setPadding(dp(10),dp(4),dp(10),dp(4))
            })
        }
        var on=true
        root.addView(button(context.getString(R.string.moon_director_photo_hide)) {
            on=!on;photo.showLines(on)
            (root.findViewWithTag<TextView>("licensedGuideToggle"))?.text=if(on) context.getString(R.string.moon_director_photo_hide) else context.getString(R.string.moon_local_ref_show_lines)
        }.apply { tag="licensedGuideToggle" }, LinearLayout.LayoutParams(-1,dp(48)))
        if (credit.generated) {
            root.addView(palette.label(context.getString(R.string.moon_director_reference_ai_disclosure), 12).apply {
                setTextColor(palette.quiet); setPadding(dp(10),dp(4),dp(10),dp(5))
            })
        } else {
            root.addView(palette.label(context.getString(R.string.moon_director_photo_credit_line, credit.author,
                credit.licenseLabel(context), context.getString(credit.changesRes)),12).apply {
                setTextColor(palette.ink);setPadding(dp(12),dp(4),dp(12),dp(4))
            }, LinearLayout.LayoutParams(-1,-2))
            val links=LinearLayout(context).apply { gravity=Gravity.START }
            fun external(title: String,url: String) = button(title) {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url))) }
                    .onFailure { android.widget.Toast.makeText(context,context.getString(R.string.moon_director_photo_link_failed),android.widget.Toast.LENGTH_SHORT).show() }
            }
            links.addView(external(context.getString(R.string.moon_director_photo_source),credit.source),LinearLayout.LayoutParams(0,dp(48),1f))
            links.addView(external(context.getString(R.string.moon_director_photo_license),credit.licenseUrl),LinearLayout.LayoutParams(0,dp(48),1f))
            root.addView(links,LinearLayout.LayoutParams(-1,dp(48)))
        }
        root.addView(palette.pill(context.getString(R.string.moon_local_ref_use),true).apply { setOnClickListener { choose(item) } },LinearLayout.LayoutParams(-1,dp(52)))
    }

    private fun detailSchematic(item: MoonDirectorPanel.Template) {
        val slot=MoonDirectorPanel.reviewedAtlasSlot(item.id)
        val diagram=MoonDirectorGroupGuides.isDiagram(item.id)
        if (!MoonDirectorGuideGeometry.hasGeometry(item.customGuide ?: MoonDirectorTemplate.find(item.id))) return
        detailOpen=true
        root.removeAllViews()
        header(item.title,favoriteButton(item)){ gallery() }
        val width = dp((context.resources.configuration.screenWidthDp - 32).coerceIn(150, 400))
        val wide=FrameLayout(context)
        val caption=palette.label("",13).apply { setPadding(dp(10),dp(5),dp(10),dp(4)) }
        var style = false
        fun render() {
            wide.removeAllViews()
            val preview=if (style) MoonDirectorPanel.PhotoTile(context,atlas,slot) else placementDiagram(item)
            wide.addView(preview, FrameLayout.LayoutParams(width,width,Gravity.CENTER))
            caption.text = when {
                style -> "风格示意图 · 不是取景线对照"
                diagram -> "站位示意 · 不识别多人"
                else -> "取景线示意 · 不含参考照片"
            }
        }
        render()
        root.addView(wide,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(caption)
        if (slot >= 0 && atlas != null) {
            val mode=button(MoonI18n.tr(context, "查看风格图")) {}
            mode.setOnClickListener {
                style=!style
                mode.text=MoonI18n.tr(context, if (style) "返回取景线" else "查看风格图")
                render()
            }
            root.addView(mode,LinearLayout.LayoutParams(-1,dp(48)))
        }
        root.addView(palette.label(item.subtitle,14).apply { setPadding(dp(10),dp(4),dp(10),dp(10)) })
        if (MoonUpstreamPoseGuides.contains(item.id)) {
            root.addView(button(MoonI18n.tr(context, "坐标来源：DokaCam · MIT")) {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(MoonUpstreamPoseGuides.source))) }
            }, LinearLayout.LayoutParams(-1,dp(48)))
        }
        root.addView(palette.pill(context.getString(R.string.moon_local_ref_use),true).apply { setOnClickListener { choose(item) } },
            LinearLayout.LayoutParams(-1,dp(52)))
    }
    private fun detail(item: MoonDirectorPanel.Template, art: MoonDirectorFashion.Art) {
        detailOpen=true
        root.removeAllViews()
        header(item.title,favoriteButton(item)){ gallery() }
        val preview=Photo(context,art,true)
        root.addView(preview,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(palette.label(context.getString(R.string.moon_director_reference_ai_disclosure), 12).apply {
            setTextColor(palette.quiet); setPadding(dp(10),dp(4),dp(10),dp(5))
        }, LinearLayout.LayoutParams(-1,-2))
        root.addView(palette.label(item.subtitle, 14).apply { setPadding(dp(10),dp(4),dp(10),dp(7)) })
        val actions=LinearLayout(context)
        val toggle=palette.pill(context.getString(R.string.moon_local_ref_original),false).apply {
            setOnClickListener {
                preview.withLines=!preview.withLines
                text=if(preview.withLines) context.getString(R.string.moon_local_ref_original) else context.getString(R.string.moon_local_ref_show_lines)
                preview.invalidate()
            }
        }
        actions.addView(toggle,LinearLayout.LayoutParams(0,dp(52),1f))
        actions.addView(palette.pill(context.getString(R.string.moon_local_ref_use),true).apply { setOnClickListener { choose(item) } },
            LinearLayout.LayoutParams(0,dp(52),1f).apply {marginStart=dp(8)})
        root.addView(actions)
    }

    internal class Photo(context: Context,val art: MoonDirectorFashion.Art,var withLines: Boolean) : FrameLayout(context) {
        private val stroke=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND
        }
        private val path=Path()
        init {
            setWillNotDraw(false)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(ImageView(context).apply { setImageResource(art.res); scaleType=ImageView.ScaleType.FIT_CENTER },
                LayoutParams(-1,-1))
        }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if(withLines) MoonDirectorFashion.paint(canvas,RectF(0f,0f,width.toFloat(),height.toFloat()),
                art,resources.displayMetrics.density,stroke,path)
        }
    }
}


/** Honest geometry-only thumbnail, for templates with no calibrated photograph. */
internal class MoonDirectorGuideCard(context: Context, template: MoonDirectorTemplate?) : FrameLayout(context) {
    constructor(context: Context, id: String) : this(context, MoonDirectorTemplate.find(id))
    init {
        setBackgroundColor(0xff262626.toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Otto 2026-12-30 no code-drawn imagery: real photo underlay,
        // guide lines stay as the framing reference on top.
        addView(ImageView(context).apply {
            setImageResource(R.drawable.moon_pose_street)
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.45f
        }, LayoutParams(-1,-1))
        addView(MoonDirectorOverlay(context).apply {
            update(template,null,false,false)
        }, LayoutParams(-1,-1))
        // Small cards still make clear they're diagrams, not black image placeholders.
        addView(TextView(context).apply {
            text = MoonI18n.tr(context, "取景线")
            textSize = 9f
            setTextColor(0xffd6d6d6.toInt())
            setPadding(5,1,5,2)
            gravity=Gravity.CENTER
            setBackgroundColor(0xb0232934.toInt())
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(-2,-2,Gravity.TOP or Gravity.START))
    }
}
