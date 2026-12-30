package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import android.text.method.LinkMovementMethod
import androidx.core.text.HtmlCompat
import android.widget.ImageView
import android.widget.SeekBar
import java.util.concurrent.Executor
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs

private fun Context.filmDp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

/** Theme-aware monochrome chrome shared by the local and AI recipe pickers. */
internal fun Context.moonPickerOutline(selected: Boolean = false, clickable: Boolean = false) =
    GradientDrawable().apply {
        setColor(getColor(R.color.chrome_bg))
        cornerRadius = filmDp(7).toFloat()
        setStroke(filmDp(if (selected) 2 else 1), getColor(if (selected) R.color.chrome_fg else R.color.chrome_line))
    }.let { shape ->
        if (clickable) RippleDrawable(ColorStateList.valueOf(getColor(R.color.chrome_line)), shape, null)
        else shape
    }

private enum class FilmCategory(val label: String, val recipes: List<LocalFilmRecipe>) {
    ALL("全部", LocalFilmRecipe.entries),
    DIGITAL("数码", listOf(LocalFilmRecipe.CCD)),
    FILM("胶片", listOf(LocalFilmRecipe.WARM, LocalFilmRecipe.DISPOSABLE, LocalFilmRecipe.CINE8)),
    INSTANT("拍立得", listOf(LocalFilmRecipe.INSTANT)),
    SCENE("景物", listOf(LocalFilmRecipe.DAY_SCENE, LocalFilmRecipe.NIGHT_SCENE)),
    MONO("黑白", listOf(LocalFilmRecipe.MONO))
}

private enum class FilmSampleScene(val label: String, val resId: Int) {
    SCENIC("景物", R.drawable.moon_film_sample_scenic),
    PORTRAIT("人像", R.drawable.onboarding_portrait),
    NIGHT("夜景", R.drawable.moon_film_sample_night)
}

private fun AppCompatActivity.showFilmSampleCredits() {
    val padding = filmDp(22)
    val credit = TextView(this).apply {
        setPadding(padding, filmDp(10), padding, filmDp(12))
        text = HtmlCompat.fromHtml(
            MoonI18n.tr(this, """景物：<a href="https://commons.wikimedia.org/wiki/File:Cinque_Terre,_Vernazza.jpg">Vernazza</a> · Alexander Klyuch · 公有领域。<br><br>
               夜景：<a href="https://commons.wikimedia.org/wiki/File:Shinjuku_by_Night.jpg">Shinjuku by Night</a> · Fboas · <a href="https://creativecommons.org/licenses/by/3.0/">CC BY 3.0</a>。<br>
               景物和夜景缩小后随应用分发。各方案的滤镜效果由 Moon 在本机生成。<br><br>人像：Moon 内置引导样片。"""),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )
        movementMethod = LinkMovementMethod.getInstance()
    }
    AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "样片来源")).setView(credit)
        .setPositiveButton(MoonI18n.tr(this, "关闭"), null).show()
}

internal object LocalFilmStrength {
    private const val PREFS = "moon_film_strength"
    private const val KEY = "preferred_strength"
    fun read(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getInt(KEY, 70).coerceIn(0, 100)
    fun write(context: Context, strength: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY, strength.coerceIn(0, 100)).apply()
}

internal fun AppCompatActivity.showCaptureFilmSelector(
    selected: LocalFilmRecipe?, executor: Executor, onSelected: (LocalFilmRecipe?) -> Unit
) = showFilmSelector(selected, true, executor, onSelected = onSelected)

internal fun AppCompatActivity.showFilmSelector(
    selected: LocalFilmRecipe?, includeOff: Boolean, executor: Executor, sampleUri: Uri? = null,
    strength: Int = LocalFilmStrength.read(this), onSelected: (LocalFilmRecipe?) -> Unit
) {
    val categories = FilmCategory.entries
    var index = 0
    var scene = FilmSampleScene.SCENIC
    var draft = selected ?: if (includeOff) null else LocalFilmRecipe.entries.first()
    fun sourceCaption() = if (sampleUri == null) "同一张样片 · 离线，不上传" else "当前照片 · 离线，不上传"
    var chosenStrength = strength.coerceIn(0, 100)
    var previews: Map<LocalFilmRecipe?, Bitmap> = emptyMap()
    val activeRows = mutableMapOf<LocalFilmRecipe?, FilmChoiceRow>()
    var lastRender = 0
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(filmDp(14), 0, filmDp(14), filmDp(6))
    }
    val tabs = LinearLayout(this)
    val chips = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs)
    }
    body.addView(chips)
    val sceneBar = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@showFilmSelector).apply { text = MoonI18n.tr(this, "样片") })
    }
    if (sampleUri == null) body.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(sceneBar)
    })
    val sourceNote = TextView(this).apply {
        text = sourceCaption()
        textSize = 10.5f
        setTextColor(getColor(R.color.muted_white))
    }
    body.addView(sourceNote)
    val strengthNote = TextView(this).apply {
        text = MoonI18n.tr(this, "拍摄滤镜强度：$chosenStrength%")
        textSize = 11.5f
        setTextColor(getColor(R.color.muted_white))
    }
    val slider = SeekBar(this).apply {
        max = 100
        progress = chosenStrength
        contentDescription = MoonI18n.tr(this, "拍摄滤镜强度")
    }
    if (includeOff) {
        body.addView(strengthNote)
        body.addView(slider)
    }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val swipeBox = FilmSwipeBox(this).apply {
        addView(ScrollView(this@showFilmSelector).apply { addView(list) },
            FrameLayout.LayoutParams(-1, -1))
    }
    body.addView(swipeBox, LinearLayout.LayoutParams(-1,
        filmDp((resources.configuration.screenHeightDp * if (includeOff) .42f else .48f).toInt().coerceIn(102, 380))))
    val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "本地滤镜"))
        .setView(body).setNegativeButton(MoonI18n.tr(this, "取消"), null).setPositiveButton(MoonI18n.tr(this, "应用滤镜"), null).create()

    fun markDraft() {
        activeRows.forEach { (recipe, row) ->
            row.bindFilmChoice(recipe, when (recipe) {
                draft -> "✓ 已选"
                selected -> "当前"
                else -> ""
            })
            row.setChoiceMarked(recipe == draft)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.text =
            if (draft == null) "保留原片" else "应用滤镜"
    }
    fun display(next: Int) {
        index = next.coerceIn(categories.indices)
        tabs.removeAllViews()
        categories.forEachIndexed { position, category ->
            tabs.addView(TextView(this).apply {
                text = category.label
                textSize = 13f
                minHeight = filmDp(48)
                gravity = Gravity.CENTER
                setPadding(filmDp(10), 0, filmDp(10), 0)
                isSelected = index == position
                alpha = if (isSelected) 1f else .65f
                if (isSelected) setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.chrome_fg))
                background = this@showFilmSelector.moonPickerOutline(isSelected, clickable = true)
                setOnClickListener { display(position) }
            })
        }
        chips.post {
            tabs.getChildAt(index)?.let { chip ->
                if (chip.left < chips.scrollX || chip.right > chips.scrollX + chips.width) {
                    chips.smoothScrollTo(chip.left, 0)
                }
            }
        }
        list.removeAllViews()
        activeRows.clear()
        val options = if (index == 0 && includeOff) listOf<LocalFilmRecipe?>(null) + categories[index].recipes
                      else categories[index].recipes
        options.forEach { recipe ->
            list.addView(FilmChoiceRow(this, expanded = true).apply {
                activeRows[recipe] = this
                showSample(previews[recipe])
                setOnClickListener {
                    draft = recipe
                    markDraft()
                }
            })
        }
        markDraft()
        (list.parent as? ScrollView)?.scrollTo(0, 0)
    }
    fun renderSamples() {
        val level = chosenStrength
        val previewScene = scene
        val ticket = ++lastRender
        sourceNote.text = MoonI18n.tr(this, if (previews.isEmpty()) "正在载入预览 · 离线，不上传" else sourceCaption())
        executor.execute {
            val rendered = runCatching {
                val base = if (sampleUri != null) LocalFilmRenderer.decode(this, sampleUri, 264)
                    else ImageDecoder.decodeBitmap(ImageDecoder.createSource(resources, previewScene.resId)) { decoder, metadata, _ ->
                        val (w, h) = OriginalCaptureProfile.previewDimensions(metadata.size.width, metadata.size.height, 264)
                        decoder.setTargetSize(w, h)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                buildMap<LocalFilmRecipe?, Bitmap> {
                    put(null, base)
                    for (recipe in LocalFilmRecipe.entries) {
                        val sample = checkNotNull(base.copy(Bitmap.Config.ARGB_8888, true))
                        LocalFilmRenderer.apply(sample, recipe, level, sampleUri?.toString()?.hashCode() ?: 31)
                        put(recipe, sample)
                    }
                }
            }.getOrNull()
            runOnUiThread {
                if (dialog.isShowing && ticket == lastRender) {
                    if (rendered == null) sourceNote.text = MoonI18n.tr(this, "预览不可用 · 本地滤镜不上传")
                    else {
                        sourceNote.text = sourceCaption()
                        previews = rendered
                        activeRows.forEach { (recipe, row) -> row.showSample(previews[recipe]) }
                    }
                }
            }
        }
    }
    fun updateSceneTabs() {
        while (sceneBar.childCount > 1) sceneBar.removeViewAt(1)
        FilmSampleScene.entries.forEach { choice ->
            sceneBar.addView(TextView(this).apply {
                text = choice.label
                textSize = 12f
                minHeight = filmDp(48)
                gravity = Gravity.CENTER
                setPadding(filmDp(9), 0, filmDp(9), 0)
                isSelected = choice == scene
                if (isSelected) setTypeface(typeface, Typeface.BOLD)
                alpha = if (isSelected) 1f else .65f
                setOnClickListener {
                    if (scene != choice) {
                        scene = choice
                        previews = emptyMap()
                        activeRows.values.forEach { it.showSample(null) }
                        updateSceneTabs()
                        renderSamples()
                    }
                }
            })
        }
        sceneBar.addView(TextView(this).apply {
            text = MoonI18n.tr(this, "样片来源")
            textSize = 10.5f
            minHeight = filmDp(48)
            gravity = Gravity.CENTER
            setPadding(filmDp(6), 0, filmDp(6), 0)
            setTextColor(getColor(R.color.muted_white))
            setOnClickListener { showFilmSampleCredits() }
        })
    }
    if (sampleUri == null) updateSceneTabs()
    var refreshPending = false
    val refreshSamples = Runnable {
        refreshPending = false
        if (dialog.isShowing) renderSamples()
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
            chosenStrength = progress
            strengthNote.text = MoonI18n.tr(strengthNote.context, "拍摄滤镜强度：$progress%")
            if (!fromUser) return
            lastRender++
            body.removeCallbacks(refreshSamples)
            refreshPending = body.postDelayed(refreshSamples, 140L)
        }
        override fun onStartTrackingTouch(bar: SeekBar?) = Unit
        override fun onStopTrackingTouch(bar: SeekBar?) {
            if (refreshPending) {
                refreshPending = false
                body.removeCallbacks(refreshSamples)
                renderSamples()
            }
        }
    })
    dialog.setOnDismissListener { body.removeCallbacks(refreshSamples); lastRender++ }
    swipeBox.onSwipe = { delta -> display(index + delta) }
    display(0)
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        if (includeOff) LocalFilmStrength.write(this, chosenStrength)
        dialog.dismiss()
        onSelected(draft)
    }
    markDraft()
    renderSamples()
}

internal class FilmChoiceRow(context: Context, expanded: Boolean = false) : LinearLayout(context) {
    private val artwork = FilmCameraArt(context)
    private val sample = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val tile = FrameLayout(context).apply {
        background = context.moonPickerOutline()
        val inset = context.filmDp(2)
        setPadding(inset, inset, inset, inset)
    }
    private val name = TextView(context).apply { textSize = 15f; setTextColor(context.getColor(R.color.chrome_fg)) }
    private val hint = TextView(context).apply { textSize = 11.5f; setTextColor(context.getColor(R.color.chrome_fg)) }
    private val note = TextView(context).apply { textSize = 11.5f; setTextColor(context.getColor(R.color.muted_white)) }
    init {
        gravity = Gravity.CENTER_VERTICAL
        orientation = HORIZONTAL
        minimumHeight = context.filmDp(61)
        val style = android.util.TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, style, true)) {
            setBackgroundResource(style.resourceId)
        }
        setPadding(context.filmDp(4), context.filmDp(3), context.filmDp(8), context.filmDp(3))
        tile.addView(sample, FrameLayout.LayoutParams(-1, -1))
        tile.addView(artwork, FrameLayout.LayoutParams(-1, -1))
        if (expanded) {
            val thumb = (context.resources.configuration.screenWidthDp * .36f).toInt().coerceIn(96, 136)
            addView(tile, LayoutParams(context.filmDp(thumb), context.filmDp(105)))
            val details = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(name, LayoutParams(-1, -2))
                addView(note, LayoutParams(-1, -2).apply { topMargin = context.filmDp(4) })
                addView(hint, LayoutParams(-1, -2).apply { topMargin = context.filmDp(5) })
            }
            addView(details, LayoutParams(0, -2, 1f).apply { marginStart = context.filmDp(12) })
        } else {
            addView(tile, LayoutParams(context.filmDp(77), context.filmDp(51)))
            addView(name, LayoutParams(0, -2, 1f).apply { marginStart = context.filmDp(12) })
            addView(hint, LayoutParams(-2, -2))
        }
    }
    fun setChoiceMarked(marked: Boolean) {
        isSelected = marked
        background = context.moonPickerOutline(marked, clickable = true)
    }

    fun showSample(bitmap: Bitmap?) {
        sample.setImageBitmap(bitmap)
        sample.visibility = if (bitmap == null) View.GONE else View.VISIBLE
        artwork.visibility = if (bitmap == null) View.VISIBLE else View.GONE
    }

    fun bindFilmChoice(recipe: LocalFilmRecipe?, trailing: String) {
        artwork.recipe = recipe
        artwork.invalidate()
        name.text = MoonI18n.tr(this, recipe?.label ?: "原片直出")
        note.text = MoonI18n.tr(this, recipe?.note ?: "保留原片，不套用任何滤镜")
        hint.text = trailing
        hint.visibility = if (trailing.isEmpty()) View.GONE else View.VISIBLE
    }
}

private class FilmSwipeBox(context: Context) : FrameLayout(context) {
    var onSwipe: ((Int) -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var x = 0f
    private var y = 0f
    private var captured = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = event.x; y = event.y; captured = false }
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
        if (!captured) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val delta = event.x - x
                if (abs(delta) >= context.filmDp(35)) onSwipe?.invoke(if (delta < 0) 1 else -1)
                captured = false
            }
            MotionEvent.ACTION_CANCEL -> captured = false
        }
        return true
    }
}

// Schematic icons, with two selectively reused MIT-licensed DAZZ repo thumbnails.
 // Assets are illustrative, not an actual preview of the selected photograph.
private class FilmCameraArt(context: Context) : View(context) {
    var recipe: LocalFilmRecipe? = null
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val resource = when (recipe) {
            LocalFilmRecipe.WARM -> R.drawable.moon_film_camera_35
            LocalFilmRecipe.INSTANT -> R.drawable.moon_film_camera_instant
            else -> null
        }
        val source = resource?.let { id -> thumbs[id] ?: BitmapFactory.decodeResource(resources, id)
            ?.also { thumbs[id] = it } }
        if (source != null) {
            val edge = minOf(width, height).toFloat()
            val left = (width - edge) / 2f
            val top = (height - edge) / 2f
            brush.isFilterBitmap = true
            canvas.drawBitmap(source, null, RectF(left, top, left + edge, top + edge), brush)
            return
        }
        canvas.save()
        canvas.scale(width / 72f, height / 49f)
        fun box(l: Float, t: Float, r: Float, b: Float, curve: Float, color: Int) {
            brush.color = color
            canvas.drawRoundRect(l, t, r, b, curve, curve, brush)
        }
        fun dot(x: Float, y: Float, r: Float, color: Int) {
            brush.color = color
            canvas.drawCircle(x, y, r, brush)
        }
        val light = when (recipe) {
            LocalFilmRecipe.CCD -> 0xffafc1d6.toInt()
            LocalFilmRecipe.WARM -> 0xffd9a56f.toInt()
            LocalFilmRecipe.CINE8 -> 0xffb8865f.toInt()
            LocalFilmRecipe.DISPOSABLE -> 0xffe8c248.toInt()
            LocalFilmRecipe.INSTANT -> 0xfff2e3ca.toInt()
            LocalFilmRecipe.MONO -> 0xffbcbcbc.toInt()
            LocalFilmRecipe.DAY_SCENE -> 0xffa5c9cc.toInt()
            LocalFilmRecipe.NIGHT_SCENE -> 0xffb1acd1.toInt()
            null -> 0xffdedbd4.toInt()
        }
        val base = when (recipe) {
            LocalFilmRecipe.CCD -> 0xff576e83.toInt()
            LocalFilmRecipe.WARM -> 0xff865a4a.toInt()
            LocalFilmRecipe.CINE8 -> 0xff53342e.toInt()
            LocalFilmRecipe.DISPOSABLE -> 0xff53413b.toInt()
            LocalFilmRecipe.INSTANT -> 0xff78604c.toInt()
            LocalFilmRecipe.MONO -> 0xff525252.toInt()
            LocalFilmRecipe.DAY_SCENE -> 0xff426b66.toInt()
            LocalFilmRecipe.NIGHT_SCENE -> 0xff474364.toInt()
            null -> 0xff777691.toInt()
        }
        box(0f, 0f, 72f, 49f, 7f, light)
        val ink = 0xff242731.toInt()
        if (recipe == LocalFilmRecipe.INSTANT) {
            box(18f, 8f, 54f, 44f, 5f, base)
            box(22f, 10f, 50f, 36f, 3f, Color.WHITE)
            dot(36f, 23f, 8f, ink)
            dot(36f, 23f, 4f, base)
            box(26f, 37f, 46f, 40f, 1f, light)
        } else {
            if (recipe == LocalFilmRecipe.CCD) box(43f, 9f, 58f, 15f, 2f, base)
            else box(19f, 9f, 31f, 15f, 2f, base)
            box(10f, 13f, 62f, 38f, if (recipe == LocalFilmRecipe.DISPOSABLE) 7f else 4f, base)
            if (recipe == LocalFilmRecipe.DISPOSABLE) box(11f, 28f, 61f, 34f, 2f, light)
            box(48f, 17f, 57f, 22f, 1f, light)
            dot(35f, 26f, 10f, ink)
            dot(35f, 26f, 7f, light)
            dot(35f, 26f, 5f, ink)
            dot(33f, 24f, 1.5f, Color.WHITE)
        }
        canvas.restore()
    }
    companion object { private val thumbs = mutableMapOf<Int, Bitmap>() }
}
