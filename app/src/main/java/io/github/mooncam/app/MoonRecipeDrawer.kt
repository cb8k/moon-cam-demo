package io.github.mooncam.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/** Compact two-step selector. A selection is handed back to the host, never submitted here. */
internal class MoonRecipeDrawer(
    context: Context,
    private val store: GradePresetStore,
    private val activeId: String,
    private val recipeArt: (String) -> Drawable?,
    private val onChoose: (GradePreset) -> Unit,
    private val onDismiss: (() -> Unit)? = null,
    private val onLibrary: (() -> Unit)? = null
) : FrameLayout(context) {
    private data class Section(val title: String, val category: PresetCategory? = null)

    private val sections = listOf(
        Section(context.recipeCopy("收藏")), Section(context.recipeCopy("画质"), PresetCategory.QUALITY),
        Section(context.recipeCopy("调色"), PresetCategory.COLOR), Section(context.recipeCopy("风格"), PresetCategory.STYLE),
        Section(context.recipeCopy("艺术家"), PresetCategory.ARTIST), Section(context.recipeCopy("版式"), PresetCategory.LAYOUT)
    )
    private val ink = themeColor(android.R.attr.textColorPrimary, 0xffeeeeee.toInt())
    private val accent = themeColor(android.R.attr.colorAccent, ink)
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(4), dp(14), dp(8))
    }
    private var section: Section? = null
    private var favoriteIds = store.favoriteIds()

    init {
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        render()
    }

    /** Handles Back from a subsection. When already at the root, the host can close the drawer. */
    fun showCategories(): Boolean {
        if (section == null) return false
        section = null
        render()
        return true
    }

    private fun render() {
        panel.removeAllViews()
        val current = section
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        if (current != null) {
            header.addView(action("‹", context.recipeCopy("返回方案分类")) { showCategories() },
                LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        header.addView(label(current?.title ?: context.recipeCopy("AI 方案"), 17f).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            if (current == null) setPaddingRelative(dp(3), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        if (current == null && onLibrary != null) header.addView(action(context.recipeCopy("全部方案"), context.recipeCopy("浏览全部冲洗方案"), onLibrary),
            LinearLayout.LayoutParams(dp(88), dp(48)))
        if (onDismiss != null) {
            header.addView(action("×", context.recipeCopy("关闭 AI 方案"), onDismiss),
                LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        panel.addView(header)
        if (current == null) showSections()
        else showRecipes(current)
    }

    private fun showSections() {
        // Two rows of three category-only tiles fit narrow portrait displays without truncation.
        sections.chunked(3).forEach { row ->
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { index, entry ->
                line.addView(label(entry.title, 14f).apply {
                    gravity = Gravity.CENTER
                    typeface = Typeface.DEFAULT_BOLD
                    background = rounded(swatch(0.09f))
                    foreground = clickInk()
                    setOnClickListener {
                        section = entry
                        render()
                    }
                }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (index > 0) marginStart = dp(6)
                })
            }
            panel.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        }
    }

    private fun showRecipes(current: Section) {
        val recipes = store.all().filter { recipe ->
            if (current.category == null) recipe.id in favoriteIds else store.archive.find(recipe) == null && recipe.recipe.category == current.category
        }
        if (recipes.isEmpty()) {
            panel.addView(label(if (current.category == null) context.recipeCopy("还没有收藏的方案") else context.recipeCopy("这个分类还没有方案"), 13f)
                .apply { gravity = Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(-1, dp(54)))
            return
        }
        // A recycled horizontal list prevents all custom presets (up to 500) binding art together.
        val row = androidx.recyclerview.widget.RecyclerView(context).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context,
                androidx.recyclerview.widget.RecyclerView.HORIZONTAL, false)
            adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<RecipeHolder>() {
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int) = RecipeHolder(LinearLayout(context))
                override fun getItemCount() = recipes.size
                override fun onBindViewHolder(holder: RecipeHolder, position: Int) = holder.bind(recipes[position])
                override fun onViewRecycled(holder: RecipeHolder) {
                    holder.image.setImageDrawable(null)
                    super.onViewRecycled(holder)
                }
            }
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            itemAnimator = null
        }
        panel.addView(row, LinearLayout.LayoutParams(-1, dp(119)))
    }

    private inner class RecipeHolder(
        private val card: LinearLayout,
    ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(card) {
        val image = ImageView(context).apply {
            // Align the upper edge while square-filling the artwork rather than letterboxing.
            scaleType = ImageView.ScaleType.MATRIX
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background = rounded(swatch(0.08f))
            clipToOutline = true
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignArt() }
        }
        private val title = label("", 12f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPaddingRelative(dp(3), 0, dp(1), 0)
        }
        private val star = action("☆", context.recipeCopy("收藏方案")) {}
        private val thumbnail = FrameLayout(context).apply {
            addView(image, LayoutParams(dp(72), dp(72), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(star, LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }

        init {
            card.orientation = LinearLayout.VERTICAL
            card.layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(dp(84), dp(112)).apply {
                marginEnd = dp(7)
            }
            card.addView(thumbnail, LinearLayout.LayoutParams(-1, dp(76)))
            card.addView(title, LinearLayout.LayoutParams(-1, dp(36)))
        }

        fun bind(recipe: GradePreset) {
            val selected = recipe.id == activeId
            card.background = rounded(swatch(if (selected) .16f else .06f), if (selected) accent else null)
            card.foreground = clickInk()
            card.isSelected = selected
            card.setOnClickListener { onChoose(recipe) }
            card.contentDescription = (if (selected) context.recipeCopy("当前方案，") else "") + context.recipeTitle(recipe, store.archive)
            title.text = context.recipeTitle(recipe, store.archive)
            title.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val drawable = recipeArt(recipe.id)
            image.setImageDrawable(drawable)
            image.visibility = if (drawable == null) View.GONE else View.VISIBLE
            thumbnail.layoutParams = LinearLayout.LayoutParams(-1, dp(if (drawable == null) 48 else 76))
            title.layoutParams = LinearLayout.LayoutParams(-1, dp(if (drawable == null) 61 else 36))
            if (drawable != null) alignArt()
            updateStar(recipe, recipe.id in favoriteIds)
            star.setOnClickListener {
                val favorites = favoriteIds.toMutableSet()
                if (!favorites.remove(recipe.id)) favorites.add(recipe.id)
                if (store.setFavorites(favorites)) {
                    favoriteIds = favorites
                    updateStar(recipe, recipe.id in favorites)
                    if (section?.category == null) render()
                }
            }
        }

        private fun updateStar(recipe: GradePreset, favorite: Boolean) {
            star.text = if (favorite) "★" else "☆"
            star.contentDescription = (if (favorite) context.recipeCopy("取消收藏 ") else context.recipeCopy("收藏 ")) + context.recipeTitle(recipe, store.archive)
        }

        private fun alignArt() {
            val drawable = image.drawable ?: return
            val dw = drawable.intrinsicWidth
            val dh = drawable.intrinsicHeight
            if (dw <= 0 || dh <= 0 || image.width <= 0 || image.height <= 0) return
            val scale = maxOf(image.width.toFloat() / dw, image.height.toFloat() / dh)
            image.imageMatrix = android.graphics.Matrix().apply {
                setScale(scale, scale)
                postTranslate((image.width - dw * scale) / 2f, 0f)
            }
        }
    }

    private fun label(text: String, size: Float) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(ink)
    }

    private fun action(text: String, description: String, click: () -> Unit) = label(text, 23f).apply {
        gravity = Gravity.CENTER
        contentDescription = description
        foreground = clickInk()
        setOnClickListener { click() }
    }

    private fun rounded(color: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(9).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun clickInk() = android.graphics.drawable.RippleDrawable(
        ColorStateList.valueOf(swatch(.20f)), null, rounded(0xffffffff.toInt())
    )

    private fun themeColor(id: Int, fallback: Int): Int {
        val value = TypedValue()
        if (!context.theme.resolveAttribute(id, value, true)) return fallback
        if (value.resourceId == 0) return value.data
        val a = context.obtainStyledAttributes(intArrayOf(id))
        return try { a.getColor(0, fallback) } finally { a.recycle() }
    }

    private fun swatch(alpha: Float) = ColorUtils.setAlphaComponent(ink, (255 * alpha).toInt())
    private fun dp(value: Int) = (resources.displayMetrics.density * value + 0.5f).toInt()
}
