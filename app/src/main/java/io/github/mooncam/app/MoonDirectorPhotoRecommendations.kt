package io.github.mooncam.app

import android.app.Dialog
import android.content.ContentResolver
import android.content.Context
import android.graphics.Color
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** Pure, conservative photography signals. No semantic scene, identity, or quality claim. */
internal object DirectorPhotoSignals {
    data class Profile(val mean: Double, val shadows: Double, val highlights: Double,
                       val saturation: Double, val warmBias: Double, val aspect: Double)

    fun sample(pixels: IntArray, width: Int, height: Int): Profile? {
        if (width < 2 || height < 2 || width.toLong() * height != pixels.size.toLong()) return null
        var count = 0
        var shadowCount = 0
        var highlightCount = 0
        var luma = 0.0
        var saturation = 0.0
        var warmBias = 0.0
        for (px in pixels) {
            if ((px ushr 24) < 128) continue
            val r = (px ushr 16) and 0xff
            val g = (px ushr 8) and 0xff
            val b = px and 0xff
            val light = (54 * r + 183 * g + 19 * b) / 256
            luma += light / 255.0
            saturation += (maxOf(r, g, b)-minOf(r, g, b)) / 255.0
            warmBias += (r-b) / 255.0
            if (light < 58) shadowCount++
            if (light > 230) highlightCount++
            count++
        }
        if (count < maxOf(4,pixels.size/4)) return null
        return Profile(luma/count, shadowCount.toDouble()/count, highlightCount.toDouble()/count,
            saturation/count, warmBias/count, width.toDouble()/height)
    }

    data class Choice(val id: String, val title: String, val category: String)
    data class Ranked(val id: String, val reason: String)
    private val followsCamera = setOf("跟随相机影调", "跟随相机", "原片")
    private val titleFamilies = Regex("[\\s·•・—_～]+")

    fun rank(profile: Profile, options: List<Choice>, limit: Int): List<Ranked> {
        if (limit <= 0) return emptyList()
        val source = options.filter { it.id.isNotBlank() && it.title.isNotBlank() && it.title.trim() !in followsCamera }
            .distinctBy { it.id }.distinctBy { it.title.lowercase(Locale.ROOT).replace(titleFamilies, "") }
        val result = mutableListOf<Ranked>()
        val ids = mutableSetOf<String>()
        fun add(category: String, words: List<String>, reason: String, preferred: List<String> = emptyList()) {
            if (result.size >= limit) return
            val best = source.filter { it.category == category && it.id !in ids }
                .sortedWith(compareByDescending<Choice> { pick ->
                    val lower = pick.title.lowercase(Locale.ROOT)
                    val keyword = words.indexOfFirst { it in lower }
                    val id = preferred.indexOf(pick.id)
                    (if (keyword < 0) 0 else words.size - keyword) +
                        (if (id < 0) 0 else 50 + preferred.size-id)
                }.thenBy { it.id }).firstOrNull() ?: return
            ids.add(best.id)
            result.add(Ranked(best.id, reason))
        }
        val dark = profile.mean < .32 && profile.shadows > .35
        val bright = profile.mean > .70 || profile.highlights > .20
        val softColor = profile.saturation < .12
        when {
            dark -> add("color", listOf("低照","夜色","夜景","暗调","自然"), "暗部占比较大，可试温和整理影调", listOf("natural"))
            bright -> add("color", listOf("柔光","高光","清透","自然"), "亮部较多，可试柔和高光", listOf("film","natural"))
            softColor -> add("color", listOf("黑白","单色","自然"), "色差较小，可试黑白层次", listOf("mono","natural"))
            profile.warmBias > .12 -> add("color", listOf("暖调","日系","胶片","自然"), "整体偏暖，可试柔和胶片色", listOf("film","natural"))
            else -> add("color", listOf("自然","中性","还原"), "保留原来构图，只整理色彩和明暗", listOf("natural"))
        }
        if (dark) add("quality", listOf("降噪","细节","修复"), "可另试保守修复；未判断这张照片是否有噪点")
        val styleWords = when {
            dark -> listOf("电影","夜","暗","胶片")
            softColor -> listOf("黑白","留白","素描","胶片")
            profile.warmBias > .12 -> listOf("暖","胶片","油画","电影")
            else -> listOf("电影","胶片","摄影","杂志")
        }
        add("style",styleWords,"如果想换表现方式，可试这款风格")
        if (profile.aspect < .82) add("layout", listOf("竖版","留白","海报","杂志"), "竖画幅可试竖版或留白排版")
        else if (profile.aspect > 1.20) add("layout", listOf("横版","叙事","留白","拼贴"), "横画幅可试叙事排版")
        else add("layout", listOf("方形","方版","拼贴","海报"), "接近方幅，可试方形排版")
        if (!dark) add("quality", listOf("细节","修复","自然"), "想保留原色时，可选保守细节优化")
        return result
    }
}

internal object MoonDirectorPhotoRecommendations {
    data class Suggestion(val preset: GradePreset, val reason: String)

    /** Background only: decode a reduced copy of the actual saved photo, never the camera preview. */
    fun readProfile(context: Context, source: Uri): DirectorPhotoSignals.Profile? {
        if (source.scheme !in setOf(ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_FILE)) return null
        if (Thread.currentThread().isInterrupted) return null
        return try {
            val decoderSource = if (source.scheme == ContentResolver.SCHEME_FILE) {
                ImageDecoder.createSource(File(requireNotNull(source.path)))
            } else ImageDecoder.createSource(context.applicationContext.contentResolver, source)
            val bitmap = ImageDecoder.decodeBitmap(decoderSource) { decoder, info, _ ->
                val max = maxOf(info.size.width,info.size.height)
                if (max > 160) {
                    fun scale(value: Int) = (value * (160.0 / max)).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(scale(info.size.width),scale(info.size.height))
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                val count = bitmap.width.toLong()*bitmap.height
                if (count > 160L*160 || Thread.currentThread().isInterrupted) return null
                val pixels = IntArray(count.toInt())
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                DirectorPhotoSignals.sample(pixels,bitmap.width,bitmap.height)
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) { null }
    }

    /** Keep the profile independent of recipe state so edits and deleted presets are respected. */
    fun forProfile(profile: DirectorPhotoSignals.Profile, presets: List<GradePreset>, limit: Int = 4): List<Suggestion> {
        if (presets.isEmpty()) return emptyList()
        val lookup = presets.associateBy { it.id }
        val inputs = presets.map { DirectorPhotoSignals.Choice(it.id,it.recipe.title,it.recipe.category.id) }
        return DirectorPhotoSignals.rank(profile,inputs,limit.coerceIn(0,6))
            .mapNotNull { row -> lookup[row.id]?.let { Suggestion(it,row.reason) } }
    }

    /** Main thread only. Selection goes to the caller; this surface makes no API request. */
    fun show(context: Context, isNight: Boolean, suggestions: List<Suggestion>,
             bindPreview: (ImageView, GradePreset) -> Boolean, noteOverride: String? = null,
             onBrowseAll: () -> Unit, onChoose: (GradePreset) -> Unit) {
        fun px(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        fun rounded(fill: Int, corner: Int) = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = px(corner).toFloat()
        }
        val ink = if (isNight) 0xfff5f5f5.toInt() else 0xff141414.toInt()
        val quiet = if (isNight) 0xffb5b5b5.toInt() else 0xff4a4a4a.toInt()
        val surface = if (isNight) 0xff202020.toInt() else 0xfff2f2f2.toInt()
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val shell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16),px(8),px(16),px(20))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (isNight) intArrayOf(0xff2a2a2a.toInt(),0xff121212.toInt())
                else intArrayOf(0xfffafafa.toInt(),0xffd9d9d9.toInt())).apply {
                    cornerRadius = px(22).toFloat()
                }
        }
        fun label(value: String, size: Float, tint: Int) = TextView(context).apply {
            text = MoonI18n.tr(context, value); textSize = size; setTextColor(tint)
        }
        shell.addView(label("⌄",22f,ink).apply {
            gravity = Gravity.CENTER
            contentDescription = MoonI18n.tr(context, "关闭冲洗推荐")
            minimumHeight = px(48)
            setOnClickListener { dialog.dismiss() }
        })
        shell.addView(label(MoonI18n.tr(context, "冲洗推荐"),21f,ink).apply {
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            setTypeface(typeface,android.graphics.Typeface.BOLD)
        })
        shell.addView(label(noteOverride ?: "按原片明暗、色彩和画幅离线推荐。卡片为配方示意。",13f,quiet).apply {
            setPadding(0,px(6),0,px(12))
        })
        val cards = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        suggestions.forEach { suggestion ->
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(surface,14)
                isFocusable = true
                clipToOutline = true
                contentDescription = "${suggestion.preset.recipe.title}，${suggestion.reason}"
                setOnClickListener {
                    dialog.dismiss()
                    onChoose(suggestion.preset)
                }
            }
            val thumb = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (bindPreview(thumb,suggestion.preset)) tile.addView(thumb,LinearLayout.LayoutParams(-1,px(92)))
            else tile.addView(label(suggestion.preset.recipe.category.label,12f,quiet).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },LinearLayout.LayoutParams(-1,px(48)))
            tile.addView(label(suggestion.preset.recipe.title,15f,ink).apply {
                setPadding(px(10),px(8),px(10),px(3)); maxLines = 2
            })
            tile.addView(label(suggestion.reason,12f,quiet).apply {
                setPadding(px(10),0,px(10),px(10)); maxLines = 3
            })
            cards.addView(tile,LinearLayout.LayoutParams(px(156),-2).apply { marginEnd=px(8) })
        }
        if (suggestions.isNotEmpty()) shell.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false; addView(cards)
        })
        shell.addView(androidx.appcompat.widget.AppCompatButton(context).apply {
            text = context.getString(R.string.moon_director_manual_recipe)
            isAllCaps = false
            minHeight = px(48)
            setOnClickListener { dialog.dismiss(); onBrowseAll() }
        }, LinearLayout.LayoutParams(-1,-2).apply { topMargin = px(8) })
        val host = FrameLayout(context).apply {
            addView(shell,FrameLayout.LayoutParams(-1,-2))
            setOnApplyWindowInsetsListener { view,insets ->
                val bars = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets,view)
                    .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                view.setPadding(bars.left,0,bars.right,bars.bottom)
                insets
            }
        }
        dialog.setContentView(host)
        dialog.show()
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.22f)
            setLayout(minOf(context.resources.displayMetrics.widthPixels,px(600)),WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }
}
