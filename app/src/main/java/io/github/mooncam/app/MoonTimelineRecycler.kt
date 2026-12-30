package io.github.mooncam.app

import android.animation.AnimatorInflater
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

internal data class MoonTimelineAnchor(val month: String?, val photoGroup: String?, val offset: Int)
internal data class MoonTimelineTile(
    val group: String, val viewerId: String, val uri: Uri, val label: String?, val isAi: Boolean,
    val description: String, val selectionSource: String?
)
internal data class MoonTimelineMonth(val key: String, val title: String, val count: Int)
internal sealed interface MoonTimelineRow {
    val month: MoonTimelineMonth?
    data class Header(override val month: MoonTimelineMonth) : MoonTimelineRow
    data class Photos(override val month: MoonTimelineMonth, val tiles: List<MoonTimelineTile>) : MoonTimelineRow
    data class Action(val label: String, val more: Boolean) : MoonTimelineRow { override val month = null }

    val key: String get() = when (this) {
        is Header -> "header:${month.key}"
        is Photos -> "photos:${month.key}:${tiles.first().group}"
        is Action -> if (more) "action:more" else "action:empty"
    }
}

/** Only attached and pooled groups (3 fixed tile holders per row) allocate photo widgets. */
internal class MoonTimelineRecycler(
    private val list: RecyclerView,
    private val previews: PhotoPreviewLoader,
    private val open: (String) -> Unit,
    private val more: () -> Unit,
    private val selection: (MoonTimelineTile) -> Boolean?,
    private val longPress: (String) -> Boolean = { false }
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val context = list.context
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()
    private val manager = LinearLayoutManager(context)
    private var rows = emptyList<MoonTimelineRow>()
    private var imagesActive = false
    fun notifySelectionChanged() {
        for (i in 0 until list.childCount)
            (list.getChildViewHolder(list.getChildAt(i)) as? PhotoRow)?.let { h ->
                h.cards.forEach(Card::refreshSelection)
            }
    }
    init {
        stateRestorationPolicy = StateRestorationPolicy.PREVENT
        list.layoutManager = manager
        list.itemAnimator = null
        list.setItemViewCacheSize(2)
        list.recycledViewPool.setMaxRecycledViews(0, 4)
        list.recycledViewPool.setMaxRecycledViews(1, 8)
        list.recycledViewPool.setMaxRecycledViews(2, 2)
        list.adapter = this
    }

    fun saveAnchor(): MoonTimelineAnchor? {
        val position = manager.findFirstVisibleItemPosition()
        val row = rows.getOrNull(position) ?: return null
        val month = row.month ?: return null
        val top = manager.findViewByPosition(position)?.let(manager::getDecoratedTop) ?: return null
        return MoonTimelineAnchor(month.key, (row as? MoonTimelineRow.Photos)?.tiles?.firstOrNull()?.group, top - list.paddingTop)
    }

    fun restoreAnchor(anchor: MoonTimelineAnchor?, reset: Boolean = false) {
        val p = anchor?.photoGroup?.let { group ->
            rows.indexOfFirst { it is MoonTimelineRow.Photos && it.tiles.any { tile -> tile.group == group } }.takeIf { it >= 0 }
        } ?: anchor?.month?.let { month ->
            rows.indexOfFirst { it is MoonTimelineRow.Header && it.month.key == month }.takeIf { it >= 0 }
        }
        if (p != null) manager.scrollToPositionWithOffset(p, anchor?.offset ?: 0)
        else if (reset || anchor != null) manager.scrollToPositionWithOffset(0, 0)
    }

    fun setRows(next: List<MoonTimelineRow>, restore: MoonTimelineAnchor? = saveAnchor(), reset: Boolean = false) {
        if (next != rows) {
            val previous = rows
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = previous.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(old: Int, new: Int) = previous[old].key == next[new].key
                override fun areContentsTheSame(old: Int, new: Int): Boolean {
                    val before = previous[old]
                    val after = next[new]
                    // A month's count is drawn in the header, never in an existing photo row.
                    return if (before is MoonTimelineRow.Photos && after is MoonTimelineRow.Photos)
                        before.month.key == after.month.key && before.tiles == after.tiles
                    else before == after
                }
            }, false)
            rows = next
            diff.dispatchUpdatesTo(this)
        }
        if (restore != null || reset) restoreAnchor(restore, reset)
    }

    fun activateImages(active: Boolean) {
        if (imagesActive == active) return
        imagesActive = active
        for (i in 0 until list.childCount) {
            val h = list.getChildViewHolder(list.getChildAt(i)) as? PhotoRow ?: continue
            h.cards.forEach { if (active) it.show() else it.clear() }
        }
    }

    data class Sticky(val month: MoonTimelineMonth, val nextTop: Int?)
    fun sticky(): Sticky? {
        val current = manager.findFirstVisibleItemPosition()
        if (current < 0) return null
        val month = rows.getOrNull(current)?.month
            ?: (rows.lastOrNull { it.month != null }?.month ?: return null)
        var nextTop: Int? = null
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            val row = rows.getOrNull(list.getChildAdapterPosition(child))
            if (row is MoonTimelineRow.Header && row.month.key != month.key &&
                list.getChildAdapterPosition(child) > current) {
                val pos = manager.getDecoratedTop(child)
                nextTop = minOf(nextTop ?: Int.MAX_VALUE, pos)
            }
        }
        return Sticky(month, nextTop)
    }

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = when (rows[position]) {
        is MoonTimelineRow.Header -> 0
        is MoonTimelineRow.Photos -> 1
        is MoonTimelineRow.Action -> 2
    }
    private fun text(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(context.getColor(color))
        maxLines = 1
    }
    private class MonthHolder(root: View, val title: TextView, val count: TextView) : RecyclerView.ViewHolder(root)
    private inner class ActionHolder(val label: TextView) : RecyclerView.ViewHolder(label)
    private inner class PhotoRow(root: View, val cards: List<Card>) : RecyclerView.ViewHolder(root)

    private inner class Card {
        var spec: MoonTimelineTile? = null
        val frame = FrameLayout(context).apply {
            setBackgroundResource(R.drawable.timeline_tile)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            isClickable = true
            isFocusable = true
            stateListAnimator = AnimatorInflater.loadStateListAnimator(context, R.animator.expressive_press)
            setOnClickListener { spec?.viewerId?.let(open) }
            setOnLongClickListener { spec?.viewerId?.let(longPress) ?: false }
        }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val label = text(10f, R.color.chrome_fg).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val picked = text(12f, R.color.chrome_fg).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.photo_type_badge)
        }
        init {
            frame.addView(image, FrameLayout.LayoutParams(-1, -1))
            frame.addView(label, FrameLayout.LayoutParams(-2, dp(21), Gravity.BOTTOM or Gravity.START).apply {
                marginStart = dp(6); bottomMargin = dp(6)
            })
            frame.addView(picked, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(4); marginEnd = dp(4)
            })
            image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun bind(tile: MoonTimelineTile?) {
            if (spec?.uri != tile?.uri) clear()
            spec = tile
            frame.visibility = if (tile == null) View.INVISIBLE else View.VISIBLE
            frame.contentDescription = tile?.description
            image.contentDescription = tile?.description
            label.visibility = if (tile?.label == null) View.GONE else View.VISIBLE
            label.text = tile?.label
            label.layoutParams.width = if (tile?.isAi == true) dp(26) else -2
            label.setTextColor(if (tile?.isAi == true) context.getColor(R.color.chrome_selected_fg) else Color.WHITE)
            label.setBackgroundResource(if (tile?.isAi == true) R.drawable.ai_photo_type_badge else R.drawable.photo_type_badge)
            refreshSelection()
        }
        fun refreshSelection() {
            val value = spec?.let(selection)
            picked.visibility = if (value == null) View.GONE else View.VISIBLE
            picked.text = if (value == true) "✓" else "○"
            picked.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            frame.isSelected = value == true
            // 多选选中态：白圈黑勾 + 压暗 + 白描边，黑白风不抢图。
            image.alpha = if (value == true) 0.55f else 1f
            picked.setTextColor(if (value == true) Color.BLACK else Color.WHITE)
            picked.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (value == true) Color.WHITE else 0x66000000)
                setStroke(dp(1), if (value == true) Color.WHITE else 0xB3FFFFFF.toInt())
            }
            frame.foreground = if (value == true)
                android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(3), Color.WHITE)
                } else null
            androidx.core.view.ViewCompat.setStateDescription(frame,
                value?.let { context.getString(if (it) R.string.moon_burst_selected else R.string.moon_burst_unselected) })
        }
        fun show() {
            if (!imagesActive) return
            val edge = frame.width.takeIf { it > 0 } ?: 300
            label.maxWidth = (edge - dp(12)).coerceAtLeast(1)
            spec?.let { previews.show(image, it.uri, edge.coerceIn(1, 480), true) }
        }
        fun clear() = previews.clear(image)
    }

    /** Square makes row heights adaptive at measurement time, including fold/window resize. */
    private class Squares(context: Context, private val tileMargin: Int) : LinearLayout(context) {
        init { orientation = HORIZONTAL }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(widthMeasureSpec)
            val edge = (available / 3 - tileMargin * 2).coerceAtLeast(1)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(edge + tileMargin * 2, MeasureSpec.EXACTLY))
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = when (type) {
        0 -> {
            val title = text(16f, R.color.chrome_fg).apply { setTypeface(null, Typeface.BOLD); includeFontPadding = false; minWidth = dp(168); ellipsize = null }
            val count = text(12f, R.color.muted_white).apply { setPadding(dp(10), 0, 0, 0) }
            val root = LinearLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, dp(40))
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(title); addView(count)
            }
            MonthHolder(root, title, count)
        }
        1 -> {
            val m = dp(1)
            val root = Squares(context, m).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }
            val tiles = List(3) {
                Card().also { c ->
                    root.addView(c.frame, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(m, m, m, m) })
                    c.frame.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                        if (c.frame.isAttachedToWindow && right-left != oldRight-oldLeft) c.show()
                    }
                }
            }
            PhotoRow(root, tiles)
        }
        else -> ActionHolder(text(14f, R.color.muted_white).apply {
            gravity = Gravity.CENTER
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        })
    }
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is MoonTimelineRow.Header -> (holder as MonthHolder).apply {
                title.text = row.month.title; count.text = MoonI18n.tr(context, "${row.month.count} 张")
            }
            is MoonTimelineRow.Photos -> (holder as PhotoRow).cards.forEachIndexed { i, card ->
                card.bind(row.tiles.getOrNull(i))
                if (card.frame.isAttachedToWindow) card.show()
            }
            is MoonTimelineRow.Action -> (holder as ActionHolder).label.apply {
                text = row.label
                minHeight = dp(if (row.more) 52 else 144)
                if (row.more) setBackgroundResource(R.drawable.grid_cell) else background = null
                setOnClickListener(if (row.more) View.OnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if ((rows.getOrNull(pos) as? MoonTimelineRow.Action)?.more == true) more()
                } else null)
                isFocusable = row.more
                isClickable = row.more
            }
        }
    }
    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        (holder as? PhotoRow)?.cards?.forEach(Card::show)
    }
    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        (holder as? PhotoRow)?.cards?.forEach(Card::clear)
    }
    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        (holder as? PhotoRow)?.cards?.forEach { it.clear(); it.bind(null) }
    }
}
