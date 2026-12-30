package io.github.mooncam.app

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** One surface for Director, not a new camera mode. The host owns camera/drawer state. */
internal class MoonDirectorPanel(
    context: Context,
    private val isNight: Boolean,
    private val templates: List<Template>,
    private val selectedId: String?,
    private val onSelect: (String) -> Unit,
    private val onClose: () -> Unit,
    private val onFilters: () -> Unit,
    private val onDisable: () -> Unit
) : LinearLayout(context) {
    enum class Guide { OUTLINE, SKELETON, COMPOSITION }
    data class Template(val id: String, val title: String, val subtitle: String,
                        val category: String, val previewRes: Int = 0,
                        val recommended: Boolean = true, val guide: Guide = Guide.COMPOSITION,
                        val customGuide: MoonDirectorTemplate? = null) {
        fun source(): Source = when {
            MoonDirectorReferenceStore.isReferenceId(id) || customGuide?.usesPackPhoto == true -> Source.LOCAL
            MoonLicensedDirectorPhotos.find(id)?.generated == true -> Source.AI
            MoonLicensedDirectorPhotos.find(id) != null -> Source.PHOTO
            MoonDirectorFashion.art(id) != null -> Source.AI
            else -> Source.GEOMETRY
        }
        fun hasAlignedReference() = source() != Source.GEOMETRY
    }
    enum class Source(val label: Int) {
        PHOTO(R.string.moon_director_reference_photo), AI(R.string.moon_director_reference_ai),
        LOCAL(R.string.moon_director_reference_local), GEOMETRY(R.string.moon_director_reference_diagram)
    }

    private val palette = DirectorPalette(context, isNight)
    private var currentId: String? = selectedId
    private val detailThumb = FrameLayout(context).apply {
        background = palette.shape(palette.tile, 10)
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val detailTitle = palette.label("", 15).apply {
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val detailBody = palette.label("", 12).apply {
        setTextColor(palette.quiet)
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
    }
    private val cards = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val cardGap = palette.dp(8)
    private val captionHeight = palette.dp((24 * resources.configuration.fontScale).roundToInt().coerceIn(24, 38))
    private val scroll = object : HorizontalScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val viewport = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            if (viewport > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                // A short 3-up preview strip. The remaining recommendations stay horizontally scrollable.
                val width = ((viewport - 2 * cardGap) / 3).coerceIn(1, palette.dp(152))
                for (i in 0 until cards.childCount) {
                    val params = cards.getChildAt(i).layoutParams
                    if (params.width == LayoutParams.WRAP_CONTENT) continue
                    params.width = width
                    params.height = (width / 1.55f).roundToInt().coerceAtLeast(1) + captionHeight
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    private val tabs = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = palette.shape(if (isNight) 0xc51e242d.toInt() else 0xb6c4cbd5.toInt(), 22, palette.line)
        clipToOutline = true
        val border = palette.dp(1)
        setPadding(border, border, border, border)
    }

    init {
        orientation = VERTICAL
        val inset = palette.dp(14)
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(inset, 0, inset, palette.dp(11))
        }
        // Only the bounded tray gets the existing Settings optical artwork. Camera preview is a sibling.
        addView(palette.material(content), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(FrameLayout(context).apply {
            val collapse = FrameLayout(context).apply {
                contentDescription = MoonI18n.tr(context, "收起构图推荐")
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                isClickable = true
                isFocusable = true
                background = palette.hit(Color.TRANSPARENT)
                setOnClickListener { onClose() }
                installVerticalExpandCue(onExpand = {}, onCollapse = onClose)
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = ColorStateList.valueOf(palette.ink)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(palette.dp(18), palette.dp(18), Gravity.CENTER))
            }
            addView(collapse, FrameLayout.LayoutParams(palette.dp(56), LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(palette.label("自由拍摄", 12).apply {
                gravity = Gravity.CENTER
                setTextColor(palette.quiet)
                minWidth = palette.dp(66)
                maxLines = 1
                contentDescription = MoonI18n.tr(context, "自由拍摄，清除构图参考")
                isFocusable = true
                background = palette.hit(Color.TRANSPARENT)
                setOnClickListener {
                    currentId = "moon_director_clear"
                    updateDetail()
                    render()
                    onSelect("moon_director_clear")
                }
            }, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.END))
        }, LayoutParams(LayoutParams.MATCH_PARENT, palette.dp(48)))
        content.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(palette.label("构图导演", 17).apply {
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val toggle = androidx.appcompat.widget.SwitchCompat(context).apply {
                text = context.getString(R.string.moon_director_on)
                setTextColor(palette.ink)
                isChecked = true
                contentDescription = context.getString(R.string.moon_director_disable_hint)
                minimumHeight = palette.dp(48)
                setOnCheckedChangeListener { _, checked -> if (!checked) onDisable() }
            }
            addView(toggle, LayoutParams(LayoutParams.WRAP_CONTENT, palette.dp(48)))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = palette.dp(8)
        })
        // 怎么拍只在这里说：取景页不留描述文字。点卡片切换，详情随之更新，面板不关。
        content.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = palette.shape(palette.tile, 14, palette.line)
            val pad = palette.dp(10)
            setPadding(pad, pad, pad, pad)
            addView(detailThumb, LayoutParams(palette.dp(52), palette.dp(64)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(detailTitle)
                addView(detailBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = palette.dp(3)
                })
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = palette.dp(10) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = palette.dp(10)
        })
        content.addView(tabs, LayoutParams(LayoutParams.MATCH_PARENT, palette.dp(44)).apply {
            bottomMargin = palette.dp(10)
        })
        content.addView(scroll.apply {
            addView(cards, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updateDetail()
        render()
    }

    private fun trSubtitle(s: String): String {
        val parts = s.split(" · 冲洗：", limit = 2)
        return if (parts.size == 2)
            MoonI18n.tr(context, parts[0]) + MoonI18n.tr(context, " · 冲洗：") + MoonI18n.tr(context, parts[1])
        else MoonI18n.tr(context, s)
    }

    private fun updateDetail() {
        val item = templates.firstOrNull { it.id == currentId }
        detailThumb.removeAllViews()
        if (item == null || item.id == "moon_director_clear") {
            detailTitle.text = MoonI18n.tr(context, "自由拍摄")
            detailBody.text = MoonI18n.tr(context, "清除构图参考线，按自己的取景拍。")
            detailThumb.addView(palette.label("自由", 12).apply {
                gravity = Gravity.CENTER
                setTextColor(palette.quiet)
            }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            return
        }
        detailTitle.text = MoonI18n.tr(context, item.title)
        val recipe = (item.customGuide?.category ?: MoonDirectorTemplate.find(item.id)?.category)
            ?.let { MoonI18n.tr(context, "\n冲洗建议：") + MoonI18n.tr(context, MoonDirectorTemplate.recipeHint(it)) } ?: ""
        detailBody.text = trSubtitle(item.subtitle) + recipe
        val real = MoonLicensedDirectorPhotos.find(item.id)
        val fashion = MoonDirectorFashion.art(item.id)
        val visual: View = when {
            MoonDirectorReferenceStore.isReferenceId(item.id) || item.customGuide?.usesPackPhoto == true ->
                MoonLocalDirectorPhoto(context, item.id, 160, item.customGuide)
            real != null -> MoonLicensedDirectorPhotos.SquarePhoto(context, real).apply { showLines(true) }
            fashion != null -> MoonDirectorWaterfall.Photo(context, fashion, true)
            item.customGuide != null -> MoonDirectorGuideCard(context, item.customGuide)
            MoonDirectorGuideGeometry.hasGeometry(MoonDirectorTemplate.find(item.id)) ->
                MoonDirectorGuideCard(context, item.id)
            else -> palette.label(context.getString(R.string.moon_director_visual_none), 12).apply {
                gravity = Gravity.CENTER
                setTextColor(palette.quiet)
            }
        }
        detailThumb.addView(visual, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun render() {
        tabs.removeAllViews()
        listOf("推荐构图", "全部模板", "本地滤镜").forEachIndexed { i, label ->
            tabs.addView(palette.label(label, 13).apply {
                gravity = Gravity.CENTER
                setTextColor(if (i == 0) Color.WHITE else palette.ink)
                if (i == 0) typeface = Typeface.DEFAULT_BOLD
                isSelected = i == 0
                isFocusable = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                background = palette.hit(if (i == 0) palette.selection else Color.TRANSPARENT)
                setOnClickListener {
                    if (i == 2) onFilters()
                    else if (i == 1) MoonDirectorWaterfall(context, isNight, templates) { id ->
                        if (id != "moon_director_import" && id != MoonDirectorLibraryIndex.PACK_PREVIEW) {
                            currentId = id
                            updateDetail()
                            render()
                        }
                        onSelect(id)
                        onClose()
                    }.open()
                }
            }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        cards.removeAllViews()
        val available = templates.filter { it.id != "moon_director_clear" && it.id != "moon_director_import" }
        val latestLocal = available.firstOrNull { MoonDirectorReferenceStore.isReferenceId(it.id) }?.id
        val byId = available.associateBy { it.id }
        val aligned = available.filter { it.hasAlignedReference() }.map { it.id }
        val people = available.filter { MoonDirectorTemplate.portraitLane(it.id, it.category) < 4 }.map { it.id }
        val results = MoonDirectorLibraryIndex.quickPickIds(available.map { it.id }, currentId, latestLocal,
            available.filter { it.recommended }.map { it.id }, aligned, people).mapNotNull(byId::get)
        if (results.isEmpty()) {
            cards.addView(palette.label("暂无可用模板", 14).apply {
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(palette.quiet)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, palette.dp(64)))
            return
        }
        results.forEachIndexed { index, item ->
            val selected = currentId == item.id
            val tile = LinearLayout(context).apply {
                orientation = VERTICAL
                isFocusable = true
                isSelected = selected
                contentDescription = listOfNotNull(MoonI18n.tr(context, item.title),
                    item.category.takeIf(String::isNotBlank)?.let { MoonI18n.category(context, it) },
                    item.subtitle.takeIf(String::isNotBlank)?.let { trSubtitle(it) },
                    context.getString(item.source().label),
                    MoonI18n.tr(context, "已选择").takeIf { selected }).joinToString("，")
                foreground = palette.hit(Color.TRANSPARENT)
                setOnClickListener {
                    currentId = item.id
                    updateDetail()
                    render()
                    onSelect(item.id)
                }
            }
            val image = FrameLayout(context).apply {
                background = palette.shape(palette.tile, 10)
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val real = MoonLicensedDirectorPhotos.find(item.id)
            val fashion = MoonDirectorFashion.art(item.id)
            val visual = when {
                MoonDirectorReferenceStore.isReferenceId(item.id) || item.customGuide?.usesPackPhoto == true ->
                    MoonLocalDirectorPhoto(context, item.id, 160, item.customGuide).apply {
                    val label = tile.contentDescription
                    onReady = { ready ->
                        tile.isEnabled = ready
                        tile.contentDescription = if (ready) label else context.getString(R.string.moon_local_ref_not_ready, label)
                    }
                }
                real != null -> MoonLicensedDirectorPhotos.SquarePhoto(context, real).apply { showLines(true) }
                fashion != null -> MoonDirectorWaterfall.Photo(context,fashion,true)
                item.customGuide != null -> MoonDirectorGuideCard(context, item.customGuide)
                MoonDirectorGuideGeometry.hasGeometry(MoonDirectorTemplate.find(item.id)) ->
                    MoonDirectorGuideCard(context,item.id)
                else -> palette.label(context.getString(R.string.moon_director_visual_none), 14).apply {
                    gravity = Gravity.CENTER
                    setTextColor(palette.quiet)
                }
            }
            image.addView(visual, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            tile.addView(image, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            tile.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(palette.label(item.title, 12).apply {
                    if (selected) typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                if (selected) addView(palette.label("✓", 9).apply {
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    includeFontPadding = false
                    background = palette.shape(palette.selection, 10)
                }, LayoutParams(palette.dp(16), palette.dp(16)).apply {
                    marginStart = palette.dp(4)
                })
            }, LayoutParams(LayoutParams.MATCH_PARENT, captionHeight))
            cards.addView(tile, LayoutParams(palette.dp(96), palette.dp(85)).apply {
                if (index > 0) marginStart = cardGap
            })
        }
    }

    companion object {
        private val ArtSlots = listOf("street-third", "stance-center", "negative-portrait", "half-portrait",
            "architecture-axis", "architecture-depth", "landscape-horizon", "landscape-diagonal",
            "food-table", "food-detail", "product-focus", "stage-performer")
        private val previewReviewed = setOf("architecture-axis", "food-table", "food-detail", "product-focus", "stance-center", "half-portrait")
        private var cachedAtlas: java.lang.ref.WeakReference<Bitmap>? = null
        internal fun atlasSlot(id: String): Int = ArtSlots.indexOf(id)
        internal fun reviewedAtlasSlot(id: String): Int = if (id in previewReviewed) atlasSlot(id) else -1
        @Synchronized internal fun atlasBitmap(context: Context): Bitmap? =
            cachedAtlas?.get() ?: BitmapFactory.decodeResource(context.resources, R.drawable.moon_director_atlas)
                ?.also { cachedAtlas = java.lang.ref.WeakReference(it) }
    }

    internal class PhotoTile(context: Context, private val atlas: Bitmap?, private val slot: Int) : View(context) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val crop = Rect()
        private val dst = Rect()
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val image = atlas ?: return
            if (w <= 0 || h <= 0) return
            val x = slot % 4
            val y = slot / 4
            val left = x * image.width / 4
            val top = y * image.height / 3
            val right = (x + 1) * image.width / 4
            val bottom = (y + 1) * image.height / 3
            // Contain full-figure pose, then trim tiny cell boundaries if landscape.
            val target = w.toFloat() / h
            val pw = right - left
            val ph = bottom - top
            val trimX = ((pw - ph * target) / 2f).toInt().coerceAtLeast(0)
            val trimY = ((ph - pw / target) / 2f).toInt().coerceAtLeast(0)
            crop.set(left+trimX, top+trimY, right-trimX, bottom-trimY)
            dst.set(0, 0, w, h)
        }

        override fun onDraw(canvas: Canvas) {
            if (atlas != null && !crop.isEmpty) canvas.drawBitmap(atlas, crop, dst, paint)
        }
    }
}

/** Uses the very same static optical artwork as Settings; never samples the camera texture. */
internal class DirectorPalette(val context: Context, val night: Boolean) {
    val ink = if (night) 0xfff0f1f5.toInt() else 0xff14171d.toInt()
    val quiet = if (night) 0xffb5b5b5.toInt() else 0xff4a4a4a.toInt()
    val selection = if (night) 0xff333333.toInt() else 0xff333333.toInt()
    val tile = if (night) 0x7736404e else 0x66f8faff
    val line = if (night) 0x4bafbac7 else 0x4b3e495f
    val lineStrong = if (night) 0xffa8a8a8.toInt() else 0xff555555.toInt()
    fun dp(v: Int) = (context.resources.displayMetrics.density * v).roundToInt()
    fun shape(fill: Int, radius: Int, edge: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (edge != null) setStroke(dp(1).coerceAtLeast(1), edge)
    }
    fun hit(fill: Int, edge: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(if (night) 0x33ffffff else 0x280e1e3d),
        shape(fill, 12, edge),
        shape(Color.WHITE, 12))
    fun label(value: String, sp: Int) = TextView(context).apply {
        text = MoonI18n.tr(context, value)
        textSize = sp.toFloat()
        setTextColor(ink)
    }
    fun pill(value: String, active: Boolean) = label(value, 13).apply {
        gravity = Gravity.CENTER
        setTextColor(if (active) Color.WHITE else ink)
        isSelected = active
        isFocusable = true
        background = hit(if (active) selection else Color.TRANSPARENT)
        maxLines = 2
    }
    fun material(content: View): FrameLayout {
        return FrameLayout(context).apply {
            background = shape(if (night) 0xff0d0d0d.toInt() else 0xffe6e6e6.toInt(), 24, line)
            clipToOutline = true
            // The decorative image must NOT provide an intrinsic wrap_content height.
            // FrameLayout lays out the actual controls first, then stretches this layer
            // to the exact measured size of the material.
            addView(object : androidx.appcompat.widget.AppCompatImageView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    fun exactOnly(spec: Int): Int = if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY)
                        MeasureSpec.getSize(spec) else 0
                    setMeasuredDimension(exactOnly(widthMeasureSpec), exactOnly(heightMeasureSpec))
                }
            }.apply {
                setImageResource(if (night) R.drawable.moon_optical_night else R.drawable.moon_optical_day)
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                alpha = if (night) .77f else .84f
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
    }
}

internal object MoonDirectorSettingsDialog {
    data class State(val enabled: Boolean = true, val showGuide: Boolean = true,
                     val guideStyle: MoonDirectorPanel.Guide = MoonDirectorPanel.Guide.OUTLINE,
                     val recommendations: Boolean = true, val photoSuggestions: Boolean = false,
                     val speech: Boolean = false)
    fun show(context: Context, isNight: Boolean, state: State, onDismiss: () -> Unit = {},
             onArmOneShot: () -> Unit = {}, onChange: (State) -> Unit) {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val p = DirectorPalette(context, isNight)
        var current = state
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p.dp(18), p.dp(12), p.dp(18), p.dp(12))
        }
        fun publish(next: State) {
            if (next == current) return
            current = next
            onChange(next)
        }
        fun separator() {
            layout.addView(View(context).apply {
                setBackgroundColor(p.line)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, p.dp(1)))
        }
        fun toggle(label: String, initial: Boolean, change: (Boolean) -> Unit): Switch {
            return Switch(context).apply {
                text = label
                textSize = 14f
                setTextColor(p.ink)
                isChecked = initial
                minHeight = p.dp(53)
                setOnCheckedChangeListener { _, value -> change(value) }
                layout.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                separator()
            }
        }
        layout.addView(p.label("摄影智能", 21).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = p.dp(50)
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        })
        toggle("摄影导演", current.enabled) { publish(current.copy(enabled = it)) }
        toggle("显示站姿线", current.showGuide) { publish(current.copy(showGuide = it)) }
        val styles = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val rows = listOf("轮廓" to MoonDirectorPanel.Guide.OUTLINE, "骨骼" to MoonDirectorPanel.Guide.SKELETON)
        fun renderStyles() {
            styles.removeAllViews()
            styles.addView(p.label("辅助样式", 15).apply {
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, p.dp(52), 1f))
            rows.forEach { (label, mode) ->
                styles.addView(p.pill(label, current.guideStyle == mode).apply {
                    setOnClickListener {
                        publish(current.copy(guideStyle = mode))
                        renderStyles()
                    }
                }, LinearLayout.LayoutParams(p.dp(64), p.dp(46)))
            }
        }
        renderStyles()
        layout.addView(styles, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        separator()
        toggle("构图推荐", current.recommendations) { publish(current.copy(recommendations = it)) }
        layout.addView(p.label("打开浮层时优先显示推荐模板", 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(p.quiet)
            minHeight = p.dp(34)
        })
        toggle("拍后视觉推荐", current.photoSuggestions) { publish(current.copy(photoSuggestions = it)) }
        layout.addView(p.label("仅在相册点按并确认后，使用你的 OpenAI API Key 分析缩小的照片副本。", 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(p.quiet)
            minHeight = p.dp(34)
        })
        toggle(context.getString(R.string.moon_director_assist_speech), current.speech) { publish(current.copy(speech = it)) }
        layout.addView(p.label(context.getString(R.string.moon_director_assist_speech_explain), 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(p.quiet)
            minHeight = p.dp(38)
        })
        layout.addView(p.pill(context.getString(R.string.moon_director_assist_arm), false).apply {
            setOnClickListener {
                dialog.dismiss()
                onArmOneShot()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, p.dp(48)))
        layout.addView(p.label(context.getString(R.string.moon_director_assist_arm_explain), 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(p.quiet)
            minHeight = p.dp(42)
        })
        layout.addView(p.pill("完成", true).apply {
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, p.dp(48)).apply {
            topMargin = p.dp(6)
        })
        dialog.setContentView(p.material(ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(layout)
        }))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.25f)
        }
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels - p.dp(36)).coerceAtMost(p.dp(480)),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }
}
