package io.github.mooncam.app

import android.graphics.Bitmap
import android.net.Uri
import android.view.Gravity
import android.graphics.drawable.GradientDrawable
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

internal data class FilmDialogDraft(
    val recipeName: String,
    val strength: Int,
    val comparing: Boolean,
    val saving: Boolean = false
)

// A reopened dialog must not enqueue another save while the old Activity's save is still running.
private val activeFilmSaves = ConcurrentHashMap.newKeySet<Uri>()

internal fun AppCompatActivity.showLocalFilm(
    source: Uri,
    executor: ExecutorService,
    restore: FilmDialogDraft? = null,
    onDraftChanged: (FilmDialogDraft) -> Unit = {},
    onClosed: () -> Unit = {},
    overwriteUri: Uri? = null,
    onSaved: (Uri) -> Unit
) {
    fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(4), dp(18), 0)
    }
    val photo = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = MoonI18n.tr(this, "滤镜预览，点按对照输入照片")
    }
    body.addView(photo, LinearLayout.LayoutParams(-1, dp((resources.configuration.screenHeightDp * .32f).toInt().coerceIn(96, 260))))
    var selected = LocalFilmRecipe.entries.firstOrNull { it.name == restore?.recipeName }
    val row = LinearLayout(this)
    val gallery = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    body.addView(gallery, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })
    val thumbs = linkedMapOf<LocalFilmRecipe?, ImageView>()
    val cards = linkedMapOf<LocalFilmRecipe?, Pair<LinearLayout, TextView>>()
    val thumbBitmaps = mutableListOf<Bitmap>()
    val caption = TextView(this).apply { textSize = 11.5f; gravity = Gravity.CENTER }
    body.addView(caption)
    val slider = SeekBar(this).apply {
        max = 100
        progress = restore?.strength?.coerceIn(0, 100) ?: LocalFilmStrength.read(this@showLocalFilm)
        contentDescription = MoonI18n.tr(this, "滤镜强度")
    }
    body.addView(slider)
    val compare = TextView(this).apply {
        text = MoonI18n.tr(this, "点按预览图切换原片／滤镜")
        textSize = 10.5f
        gravity = Gravity.CENTER
    }
    body.addView(compare)
    val outputNote = TextView(this).apply {
        text = MoonI18n.tr(this, "正在读取副本尺寸…")
        textSize = 10.5f
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, 0)
    }
    body.addView(outputNote)
    val feedback = TextView(this).apply {
        textSize = 11.5f
        gravity = Gravity.CENTER
        accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    body.addView(feedback)
    val scroll = ScrollView(this).apply { addView(body) }
    val dialog = AlertDialog.Builder(this).setTitle(MoonI18n.tr(this, "本地胶片滤镜")).setView(scroll)
        .setPositiveButton(MoonI18n.tr(this, "保存副本"), null).setNegativeButton(MoonI18n.tr(this, "关闭"), null).create()
    val generation = AtomicInteger()
    var sourceBitmap: Bitmap? = null
    var current: Bitmap? = null
    var comparing = restore?.comparing ?: false
    var saving = false
    var saved = false
    var saveUncertain = restore?.saving == true

    fun publishDraft() = onDraftChanged(
        FilmDialogDraft(selected?.name.orEmpty(), slider.progress, comparing, saving || saveUncertain)
    )
    fun showCompareNote() {
        compare.text = when {
            comparing -> "正在看输入照片 · 点按返回滤镜"
            selected != null -> "正在看滤镜 · 点按对照输入照片"
            else -> "点按照片对照当前输入"
        }
    }

    fun refresh(preview: Boolean) {
        val film = selected
        val strength = slider.progress
        caption.text = if (film == null) MoonI18n.tr(this, "当前照片 · 未应用滤镜") else MoonI18n.tr(this, film.note) + " · " + MoonI18n.tr(this, "强度") + " $strength%"
        if (!preview || comparing) return
        val request = generation.incrementAndGet()
        photo.postDelayed({
            if (!dialog.isShowing || comparing || request != generation.get()) return@postDelayed
            executor.execute {
                if (request != generation.get()) return@execute
                val base = sourceBitmap
                val rendered = runCatching {
                    if (base == null) error("No preview")
                    checkNotNull(base.copy(Bitmap.Config.ARGB_8888, true)).also { bitmap ->
                        try {
                            if (film != null) LocalFilmRenderer.apply(bitmap, film, strength, source.toString().hashCode())
                        } catch (error: Exception) { bitmap.recycle(); throw error }
                    }
                }.getOrNull()
                runOnUiThread {
                    if (!dialog.isShowing || request != generation.get() || comparing) rendered?.recycle()
                    else if (rendered == null) caption.text = MoonI18n.tr(this, "无法读取滤镜预览")
                    else {
                        photo.setImageBitmap(rendered)
                        current?.recycle()
                        current = rendered
                    }
                }
            }
        }, 75L)
    }

    dialog.setOnDismissListener {
        generation.incrementAndGet()
        photo.setImageDrawable(null)
        current?.recycle()
        current = null
        thumbs.values.forEach { it.setImageDrawable(null) }
        thumbBitmaps.forEach { it.recycle() }
        thumbBitmaps.clear()
        // Serialize recycling behind pending renders that may still reference the source.
        if (!executor.isShutdown) runCatching {
            executor.execute { sourceBitmap?.recycle(); sourceBitmap = null }
        }
        if (!saved && !saving && !isChangingConfigurations && !isDestroyed && !isFinishing) onClosed()
    }
    photo.contentDescription = MoonI18n.tr(this, "滤镜预览，点按对照当前输入")
    photo.setOnClickListener {
        if (saving || sourceBitmap == null) return@setOnClickListener
        comparing = !comparing
        publishDraft()
        showCompareNote()
        if (comparing) {
            generation.incrementAndGet()
            photo.setImageBitmap(sourceBitmap)
        } else {
            photo.setImageBitmap(current ?: sourceBitmap)
            refresh(true)
        }
    }
    fun mark() {
        cards.forEach { (film, views) ->
            val active = film == selected
            views.first.isSelected = active
            views.first.background = if (active) GradientDrawable().apply {
                setColor(getColor(R.color.surface_container_high))
                cornerRadius = dp(10).toFloat()
            } else null
            views.second.text = (if (active) "✓ " else "") + MoonI18n.tr(this, film?.label ?: "原色")
        }
        slider.isEnabled = !saving && selected != null
        photo.isEnabled = !saving
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !saving
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = !saving && sourceBitmap != null && selected != null
            text = MoonI18n.tr(this, if (saving) "保存中…" else "保存副本")
        }
    }
    for (film in listOf<LocalFilmRecipe?>(null) + LocalFilmRecipe.entries) {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            minimumHeight = dp(88)
        }
        val preview = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val name = TextView(this).apply {
            textSize = 10.5f
            maxLines = 2
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.chrome_fg))
        }
        tile.addView(preview, LinearLayout.LayoutParams(dp(61), dp(61)))
        tile.addView(name, LinearLayout.LayoutParams(-1, dp(32)))
        tile.contentDescription = MoonI18n.tr(this, film?.label ?: "原色")
        tile.isFocusable = true
        tile.setOnClickListener {
            if (saving) return@setOnClickListener
            selected = film
            comparing = false
            if (!saveUncertain) feedback.text = ""
            showCompareNote()
            publishDraft()
            mark()
            refresh(true)
        }
        row.addView(tile, LinearLayout.LayoutParams(dp(79), -2).apply { marginEnd = dp(5) })
        thumbs[film] = preview
        cards[film] = tile to name
    }
    mark()
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) publishDraft()
            refresh(true)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = refresh(true)
    })
    dialog.show()
    val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    val close = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
    close.setOnClickListener { if (!saving) dialog.dismiss() }
    dialog.setCanceledOnTouchOutside(true)
    save.isEnabled = false
    caption.text = MoonI18n.tr(this, "正在读取输入照片…")
    showCompareNote()
    if (saveUncertain) feedback.text = MoonI18n.tr(this, "上次保存结果未知。未自动重试，请先检查相册。")
    publishDraft()
    try {
        executor.execute {
            var size: LocalFilmRenderer.OutputSize? = null
            val base = runCatching {
                LocalFilmRenderer.decode(applicationContext, source, LocalFilmRenderer.PREVIEW_EDGE) { size = it }
            }.getOrNull()
            val tiles = base?.let { bitmap ->
                val sx = minOf(bitmap.width, bitmap.height)
                val cut = Bitmap.createBitmap(bitmap, (bitmap.width - sx) / 2, (bitmap.height - sx) / 2, sx, sx)
                val scaled = Bitmap.createScaledBitmap(cut, 110, 110, true)
                val map = thumbs.keys.associateWith { film ->
                    runCatching {
                        scaled.copy(Bitmap.Config.ARGB_8888, true).also { b ->
                            if (film != null) LocalFilmRenderer.apply(b, film, 90, 17)
                        }
                    }.getOrNull()
                }
                if (scaled !== cut && scaled !== bitmap) scaled.recycle()
                if (cut !== bitmap) cut.recycle()
                map
            }.orEmpty()
            runOnUiThread {
                if (!dialog.isShowing) {
                    base?.recycle()
                    tiles.values.filterNotNull().forEach { it.recycle() }
                } else if (base == null || size == null) {
                    base?.recycle()
                    caption.text = MoonI18n.tr(this, "无法读取当前照片")
                    outputNote.text = MoonI18n.tr(this, "副本尺寸不可用")
                } else {
                    val output = checkNotNull(size)
                    outputNote.text = MoonI18n.tr(this, "副本：${output.width} × ${output.height} · JPEG / sRGB\n最长边 ≤ ${LocalFilmRenderer.OUTPUT_EDGE}，不保留 HDR 或原图元数据")
                    sourceBitmap = base
                    photo.setImageBitmap(base)
                    tiles.forEach { (film, b) -> if (b != null) { thumbBitmaps.add(b); thumbs[film]?.setImageBitmap(b) } }
                    mark()
                    refresh(selected != null)
                }
            }
        }
    } catch (_: RejectedExecutionException) {
        caption.text = MoonI18n.tr(this, "无法读取当前照片")
        outputNote.text = MoonI18n.tr(this, "副本尺寸不可用")
    }
    fun saveFailed(message: String) {
        saving = false
        saveUncertain = false
        publishDraft()
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        mark()
        feedback.text = message
    }
    save.setOnClickListener {
        if (saving || sourceBitmap == null) return@setOnClickListener
        val choice = selected ?: return@setOnClickListener
        if (!activeFilmSaves.add(source)) {
            feedback.text = MoonI18n.tr(this, "此照片已有副本正在保存，请稍后检查相册。")
            return@setOnClickListener
        }
        saving = true
        saveUncertain = false
        publishDraft()
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        // 保存异常缓慢时不能无限锁死对话框：90 秒后允许关闭，任务继续，
        // 完成后副本会出现在相册（onSaved 在对话框关闭后不再回调）。
        feedback.postDelayed({
            if (saving && dialog.isShowing) {
                dialog.setCancelable(true)
                dialog.setCanceledOnTouchOutside(true)
                feedback.text = MoonI18n.tr(this, "保存时间较长，可以先关闭；完成后副本会出现在相册。")
            }
        }, 90_000L)
        mark()
        val strength = slider.progress
        feedback.text = MoonI18n.tr(this, if (overwriteUri != null) "正在本机覆盖原图，不上传。" else "正在本机保存副本，不上传。")
        try {
            executor.execute {
                val result = try {
                    runCatching { LocalFilmRenderer.save(applicationContext, source, choice, strength, overwriteUri = overwriteUri) }
                } finally {
                    activeFilmSaves.remove(source)
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing || !dialog.isShowing) return@runOnUiThread
                    result.onSuccess {
                        LocalFilmStrength.write(this@showLocalFilm, strength)
                        saved = true
                        dialog.dismiss()
                        onSaved(it)
                    }.onFailure {
                        saveFailed(if (overwriteUri != null) "滤镜未保存。可重试或关闭。" else "滤镜副本未保存，输入照片未改动。可重试或关闭。")
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            activeFilmSaves.remove(source)
            saveFailed("保存任务未启动，输入照片未改动。可关闭后重试。")
        }
    }
}
