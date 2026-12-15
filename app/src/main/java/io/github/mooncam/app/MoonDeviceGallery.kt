package io.github.mooncam.app

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** First visible media item and the signed pixel displacement relative to the grid's top. */
internal data class MoonDeviceGalleryAnchor(val photo: Uri, val dateAdded: Long?, val mediaId: Long, val topPx: Int)

private enum class GalleryTab(val label: String) { ALL("全部"), PHOTO("照片"), VIDEO("视频"), ALBUM("相簿") }
private enum class GalleryKind { PHOTO, VIDEO }
private enum class GalleryLoad { INITIAL, NEWER, OLDER }
private data class GalleryBucket(val volume: String, val id: String?, val title: String)
private data class GalleryMedia(
    val id: Long, val date: Long?, val volume: String, val kind: GalleryKind,
    val bucket: GalleryBucket, val durationMs: Long = 0L
) {
    val uri: Uri get() = ContentUris.withAppendedId(if (kind == GalleryKind.PHOTO)
        MediaStore.Images.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume), id)
}
private data class GalleryWindow(
    val rows: List<GalleryMedia>, val moreNewer: Boolean, val moreOlder: Boolean,
    val anchor: Uri? = null, val anchorTop: Int = 0
)
private data class GalleryScroll(val uri: Uri, val top: Int)
private class GalleryMemory {
    var tab = GalleryTab.ALL
    var bucket: GalleryBucket? = null
    val tabAnchors = mutableMapOf<GalleryTab, MoonDeviceGalleryAnchor>()
    val bucketAnchors = android.util.LruCache<GalleryBucket, MoonDeviceGalleryAnchor>(8)
}
private class GalleryPage(val restore: MoonDeviceGalleryAnchor? = null) {
    val rows = mutableListOf<GalleryMedia>()
    var initialized = false
    var loading = false
    var moreNewer = false
    var moreOlder = false
    var failed: GalleryLoad? = null
    var failureMessage: String? = null
    var denied = false
    var scroll: GalleryScroll? = null
}
private sealed interface GalleryCell {
    data class Heading(val label: String, val backToAlbums: Boolean = false) : GalleryCell
    data class Media(val value: GalleryMedia, val photoNumber: Int) : GalleryCell
    data class Album(val bucket: GalleryBucket, val cover: GalleryMedia, val loadedCount: Int) : GalleryCell
}
private val galleryOrder = compareByDescending<GalleryMedia> { it.date }.thenByDescending { it.id }
    .thenBy { it.kind.ordinal }.thenBy { it.volume }

/** Read only: browsing requests MediaStore metadata, and passes just a selected URI to Moon. */
internal fun AppCompatActivity.showMoonDeviceGallery(
    host: FrameLayout, thumbnails: PhotoPreviewLoader, executor: Executor,
    access: DevicePhotoAccess,
    restore: MoonDeviceGalleryAnchor? = null,
    onAnchorChanged: (MoonDeviceGalleryAnchor) -> Unit = {},
    onManageAccess: () -> Unit,
    onPick: () -> Unit,
    onSelected: (Uri) -> Unit,
    videoAccess: Boolean = false,
    onVideoSelected: (Uri) -> Unit = {},
    onManageVideoAccess: () -> Unit = {},
    onPhotoNavigation: (List<Uri>) -> Unit = {}
) {
    val owner = this
    fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    val pageSize = 96
    val contextSize = 24
    // Retain navigation, never prior media rows/authorization, when the host refreshes.
    val memory = (host.tag as? GalleryMemory) ?: GalleryMemory().also { host.tag = it }
    var tab = memory.tab
    var bucket = memory.bucket
    val pages = GalleryTab.entries.associateWith { lane ->
        GalleryPage(memory.tabAnchors[lane] ?: restore.takeIf { lane == GalleryTab.ALL })
    }
    val bucketPages = android.util.LruCache<GalleryBucket, GalleryPage>(8)
    var albumScroll = memory.tabAnchors[GalleryTab.ALBUM]?.let { GalleryScroll(it.photo, it.topPx) }
    fun page(): GalleryPage = bucket?.let { key ->
        bucketPages.get(key) ?: GalleryPage(memory.bucketAnchors.get(key)).also { bucketPages.put(key,it) }
    } ?: pages.getValue(tab)
    fun allowed(forTab: GalleryTab): List<GalleryKind> = buildList {
        if (forTab != GalleryTab.VIDEO && access != DevicePhotoAccess.NONE) add(GalleryKind.PHOTO)
        if (forTab != GalleryTab.PHOTO && videoAccess) add(GalleryKind.VIDEO)
    }

    val rowTabs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    val state = TextView(this).apply {
        gravity = Gravity.CENTER
        minHeight = dp(28)
    }
    val recover = LinearLayout(this).apply { gravity = Gravity.CENTER }
    val managePhotos = Button(this).apply {
        text = if (access == DevicePhotoAccess.SELECTED) "调整授权照片" else "相册权限设置"
        setOnClickListener { onManageAccess() }
    }
    val manageVideos = Button(this).apply {
        text = "允许访问视频"
        setOnClickListener { onManageVideoAccess() }
    }
    val systemPick = Button(this).apply {
        text = "系统选片"
        setOnClickListener { onPick() }
    }
    recover.addView(managePhotos)
    recover.addView(manageVideos)
    recover.addView(systemPick)
    val older = TextView(this).apply { gravity = Gravity.CENTER; minHeight = dp(48); isFocusable = true }
    val grid = RecyclerView(this).apply {
        contentDescription = "本机照片网格"
        itemAnimator = null
        setHasFixedSize(false)
        setItemViewCacheSize(2)
    }
    val manager = GridLayoutManager(this, 3)
    grid.layoutManager = manager
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(rowTabs, LinearLayout.LayoutParams(-1, dp(44)))
        addView(state, LinearLayout.LayoutParams(-1, -2))
        addView(recover, LinearLayout.LayoutParams(-1, -2))
        addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(older, LinearLayout.LayoutParams(-1, -2))
    }
    var cells = emptyList<GalleryCell>()
    val liveCovers = java.util.WeakHashMap<ImageView, Boolean>()
    val stamp = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE)
    val zone = ZoneId.systemDefault()
    fun dateLabel(epoch: Long?) = epoch?.let {
        runCatching { stamp.format(Instant.ofEpochSecond(it).atZone(zone)) }.getOrDefault("日期未知")
    } ?: "日期未知"
    fun currentScroll(): GalleryScroll? {
        val p = manager.findFirstVisibleItemPosition()
        for (i in p.coerceAtLeast(0) until minOf(cells.size, p + 4)) {
            val target = manager.findViewByPosition(i) ?: continue
            val media = when (val cell = cells[i]) {
                is GalleryCell.Media -> cell.value
                is GalleryCell.Album -> cell.cover
                else -> continue
            }
            return GalleryScroll(media.uri, manager.getDecoratedTop(target) - grid.paddingTop)
        }
        return null
    }
    fun saveScroll() {
        val here = currentScroll() ?: return
        if (tab == GalleryTab.ALBUM && bucket == null) albumScroll = here
        else page().scroll = here
        page().rows.firstOrNull { it.uri == here.uri }?.let {
            val anchor = MoonDeviceGalleryAnchor(here.uri, it.date, it.id, here.top)
            val folder = bucket
            if (folder == null) memory.tabAnchors[tab] = anchor else memory.bucketAnchors.put(folder, anchor)
            if (tab == GalleryTab.ALL && folder == null) onAnchorChanged(anchor)
        }
    }
    fun restoreScroll(position: GalleryScroll?) {
        if (position == null) {
            manager.scrollToPositionWithOffset(0, 0)
            return
        }
        val pos = cells.indexOfFirst { cell ->
            when (cell) {
                is GalleryCell.Media -> cell.value.uri == position.uri
                is GalleryCell.Album -> cell.cover.uri == position.uri
                else -> false
            }
        }
        manager.scrollToPositionWithOffset(if (pos >= 0) pos else 0, if (pos >= 0) position.top else 0)
    }

    class Header(val label: TextView) : RecyclerView.ViewHolder(label)
    class Tile(val frame: FrameLayout, val image: ImageView, val badge: TextView) : RecyclerView.ViewHolder(frame) {
        var uri: Uri? = null
    }
    lateinit var render: (GalleryScroll?) -> Unit
    lateinit var load: (GalleryLoad) -> Unit
    val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = cells.size
        override fun getItemViewType(position: Int) = if (cells[position] is GalleryCell.Heading) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) return Header(TextView(owner).apply {
                layoutParams = RecyclerView.LayoutParams(-1, dp(36))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
                textSize = 13f
                setTextColor(owner.getColor(R.color.chrome_fg))
            })
            val frame = object : FrameLayout(owner) {
                override fun onMeasure(w: Int, h: Int) {
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY))
                }
            }.apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) }
                setBackgroundResource(R.drawable.timeline_tile)
                isClickable = true
                isFocusable = true
            }
            val image = ImageView(owner).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val badge = TextView(owner).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5), 0, dp(5), 0)
                setTextColor(Color.WHITE)
                textSize = 11f
                maxLines = 2
                setBackgroundResource(R.drawable.photo_type_badge)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            frame.addView(image, FrameLayout.LayoutParams(-1, -1))
            frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = dp(5); marginEnd = dp(5)
            })
            liveCovers[image] = true
            return Tile(frame, image, badge)
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val entry = cells[position]) {
                is GalleryCell.Heading -> (holder as Header).label.apply {
                    text = entry.label
                    isClickable = entry.backToAlbums
                    isFocusable = entry.backToAlbums
                    if (entry.backToAlbums) {
                        contentDescription = "返回相簿"
                        setOnClickListener {
                            saveScroll()
                            bucket = null
                            render(albumScroll)
                            if (!page().initialized) load(GalleryLoad.INITIAL)
                        }
                    } else {
                        contentDescription = null
                        setOnClickListener(null)
                        isClickable = false
                    }
                }
                is GalleryCell.Media, is GalleryCell.Album -> {
                    val card = holder as Tile
                    val media = if (entry is GalleryCell.Media) entry.value else (entry as GalleryCell.Album).cover
                    card.uri = media.uri
                    val label = when {
                        entry is GalleryCell.Album -> entry.bucket.title
                        media.kind == GalleryKind.VIDEO -> {
                            val seconds = media.durationMs.coerceAtLeast(0L) / 1000
                            "▶ " + String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
                        }
                        else -> ""
                    }
                    card.badge.text = label
                    card.badge.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
                    card.frame.contentDescription = when {
                        entry is GalleryCell.Album -> "相簿 ${entry.bucket.title}，已加载 ${entry.loadedCount} 项"
                        media.kind == GalleryKind.VIDEO -> "本机视频，$label"
                        else -> "本机照片 ${(entry as GalleryCell.Media).photoNumber}"
                    }
                    if (card.frame.isAttachedToWindow) thumbnails.show(card.image, media.uri, 256, true)
                    card.frame.setOnClickListener {
                        saveScroll()
                        if (entry is GalleryCell.Album) {
                            bucket = entry.bucket
                            render(page().scroll)
                            if (!page().initialized) load(GalleryLoad.INITIAL)
                        } else if (media.kind == GalleryKind.VIDEO) {
                            onVideoSelected(media.uri)
                        } else {
                            onPhotoNavigation(page().rows.asSequence().filter { it.kind == GalleryKind.PHOTO }.map { it.uri }.toList())
                            onSelected(media.uri)
                        }
                    }
                }
            }
        }
        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
            if (holder is Tile) holder.uri?.let { thumbnails.show(holder.image, it, 256, true) }
        }
        override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
            if (holder is Tile) thumbnails.clear(holder.image)
        }
        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is Tile) { holder.uri = null; thumbnails.clear(holder.image) }
        }
    }
    manager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int) = if (cells.getOrNull(position) is GalleryCell.Heading) 3 else 1
    }
    grid.adapter = adapter

    val tabViews = mutableMapOf<GalleryTab, TextView>()
    fun renderTabs() {
        memory.tab = tab
        memory.bucket = bucket
        GalleryTab.entries.forEach { choice ->
            val indicator = tabViews.getOrPut(choice) {
                TextView(owner).apply {
                    text = choice.label; gravity = Gravity.CENTER; isFocusable = true
                    setOnClickListener {
                        val current = page()
                        if (choice == tab && bucket == null) return@setOnClickListener
                        if (current.initialized) saveScroll()
                        tab = choice
                        bucket = null
                        render(if (tab == GalleryTab.ALBUM) albumScroll else page().scroll)
                        if (!page().initialized) load(GalleryLoad.INITIAL)
                    }
                    rowTabs.addView(this, LinearLayout.LayoutParams(0, -1, 1f))
                }
            }
            val selected = choice == tab
            if (indicator.isSelected != selected || indicator.background == null) {
                indicator.isSelected = selected
                indicator.setTextColor(owner.getColor(if (selected) R.color.chrome_selected_fg else R.color.chrome_fg))
                if (selected) indicator.setBackgroundResource(R.drawable.moon_mode_choice)
                else indicator.background = null
            }
        }
    }
    render = { target ->
        val p = page()
        val kinds = allowed(tab)
        renderTabs()
        cells = buildList {
            val rootAlbum = tab == GalleryTab.ALBUM && bucket == null
            if (rootAlbum) {
                p.rows.groupBy { it.bucket }.forEach { (folder, photos) ->
                    val cover = photos.firstOrNull() ?: return@forEach
                    add(GalleryCell.Album(folder, cover, photos.size))
                }
            } else {
                if (bucket != null) add(GalleryCell.Heading("‹  ${bucket?.title.orEmpty()}", backToAlbums = true))
                var previous = ""
                var photoNumber = 0
                p.rows.forEach { item ->
                    val day = dateLabel(item.date)
                    if (day != previous) { add(GalleryCell.Heading(day)); previous = day }
                    if (item.kind == GalleryKind.PHOTO) photoNumber++
                    add(GalleryCell.Media(item, photoNumber))
                }
            }
        }
        adapter.notifyDataSetChanged()
        restoreScroll(target)
        val albumIndex = tab == GalleryTab.ALBUM && bucket == null
        state.text = when {
            p.failureMessage != null -> p.failureMessage
            kinds.isEmpty() && tab == GalleryTab.VIDEO -> "请允许访问本机视频"
            kinds.isEmpty() -> devicePhotoEmptyMessage(access)
            p.loading && p.rows.isEmpty() -> "正在读取已授权媒体…"
            p.rows.isEmpty() && tab == GalleryTab.VIDEO -> "没有可读取的视频"
            p.rows.isEmpty() && (tab == GalleryTab.PHOTO || !videoAccess) -> devicePhotoEmptyMessage(access)
            p.rows.isEmpty() -> "没有可读取的媒体"
            albumIndex && p.moreOlder -> "已加载 ${cells.size} 个相簿，可继续加载更多"
            else -> null
        }
        state.visibility = if (state.text.isNullOrBlank()) View.GONE else View.VISIBLE
        managePhotos.visibility = if (tab != GalleryTab.VIDEO && (access != DevicePhotoAccess.FULL || p.denied)) View.VISIBLE else View.GONE
        manageVideos.visibility = if (tab == GalleryTab.VIDEO && (!videoAccess || p.denied)) View.VISIBLE else View.GONE
        systemPick.visibility = if (tab != GalleryTab.VIDEO && (p.rows.isEmpty() || p.failureMessage != null)) View.VISIBLE else View.GONE
        recover.visibility = if (listOf(managePhotos, manageVideos, systemPick).any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
        older.text = when {
            p.loading -> "正在读取…"
            p.failed != null -> "重试"
            albumIndex -> "加载更多相簿"
            else -> "加载更多"
        }
        older.isEnabled = !p.loading
        older.visibility = if (p.moreOlder || (p.failed != null && !p.denied)) View.VISIBLE else View.GONE
    }

    fun readTable(kind: GalleryKind, start: GalleryMedia?, newer: Boolean, inclusive: Boolean, limit: Int, folder: GalleryBucket?): List<GalleryMedia> {
        val collection = if (kind == GalleryKind.PHOTO) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val id = MediaStore.MediaColumns._ID
        val date = MediaStore.MediaColumns.DATE_ADDED
        val volume = MediaStore.MediaColumns.VOLUME_NAME
        val bucketId = MediaStore.MediaColumns.BUCKET_ID
        val bucketName = MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
        val projection = if (kind == GalleryKind.PHOTO) arrayOf(id, date, volume, bucketId, bucketName)
            else arrayOf(id, date, volume, bucketId, bucketName, MediaStore.Video.Media.DURATION)
        val where = mutableListOf<String>()
        val params = mutableListOf<String>()
        start?.let { item ->
            val include = if (item.kind == kind) inclusive
                else if (newer) kind.ordinal < item.kind.ordinal else kind.ordinal > item.kind.ordinal
            val selection = devicePhotoPageSelection(date, id, item.date, item.id, newer, include)
            where += "(${selection.where})"
            params += selection.parameters
        }
        folder?.let {
            where += "$volume = ?"; params += it.volume
            if (it.id == null) where += "$bucketId IS NULL" else {
                where += "$bucketId = ?"; params += it.id
            }
        }
        val selection = where.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val arguments = params.takeIf { it.isNotEmpty() }?.toTypedArray()
        val d = if (newer) "ASC" else "DESC"
        val sort = "$date $d, $id $d"
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sort)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            if (selection != null) {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arguments)
            }
        }
        val cursor = try { contentResolver.query(collection, projection, query, null) }
        catch (_: IllegalArgumentException) {
            @Suppress("DEPRECATION")
            contentResolver.query(collection, projection, selection, arguments, sort)
        } ?: error("MediaStore returned no cursor")
        return cursor.use {
            buildList {
                repeat(limit) {
                    if (!cursor.moveToNext()) return@buildList
                    val physical = cursor.getString(2) ?: MediaStore.VOLUME_EXTERNAL
                    add(GalleryMedia(cursor.getLong(0), if (cursor.isNull(1)) null else cursor.getLong(1), physical, kind,
                        GalleryBucket(physical, cursor.getString(3), cursor.getString(4)?.takeIf(String::isNotBlank) ?: "未命名相簿"),
                        if (kind == GalleryKind.VIDEO) cursor.getLong(5) else 0))
                }
            }
        }
    }

    fun readPage(kinds: List<GalleryKind>, start: GalleryMedia?, newer: Boolean, inclusive: Boolean, limit: Int, folder: GalleryBucket?): List<GalleryMedia> {
        val order = if (newer) galleryOrder.reversed() else galleryOrder
        return kinds.flatMap { k -> readTable(k, start, newer, inclusive, limit, folder) }
            .asSequence().filter { item ->
                if (start == null) true
                else order.compare(item, start).let { it > 0 || (inclusive && it == 0 && item.uri == start.uri) }
            }.distinctBy { it.uri }.sortedWith(order).take(limit).toList()
    }
    fun initial(p: GalleryPage, kinds: List<GalleryKind>, folder: GalleryBucket?): GalleryWindow {
        val restoreKey = p.restore
        val volume = restoreKey?.photo?.pathSegments?.firstOrNull()
        if (restoreKey != null && volume != null) {
            val kind = if ("video" in restoreKey.photo.pathSegments) GalleryKind.VIDEO else GalleryKind.PHOTO
            if (kind in kinds) {
                val k = GalleryMedia(restoreKey.mediaId, restoreKey.dateAdded, volume, kind, GalleryBucket(volume, null, ""))
                if (k.uri == restoreKey.photo) {
                    val tail = readPage(kinds, k, false, true, pageSize + 1, folder)
                    if (tail.firstOrNull()?.uri == k.uri) {
                        val before = readPage(kinds, k, true, false, contextSize + 1, folder)
                        return GalleryWindow(before.take(contextSize).asReversed() + tail.take(pageSize),
                            before.size > contextSize, tail.size > pageSize, k.uri, restoreKey.topPx)
                    }
                }
            }
        }
        val first = readPage(kinds, null, false, false, pageSize + 1, folder)
        return GalleryWindow(first.take(pageSize), false, first.size > pageSize)
    }
    load = loadPage@ { direction ->
        val p = page()
        val forTab = tab
        val folder = bucket
        val kinds = allowed(forTab)
        if (kinds.isEmpty() || p.loading || direction == GalleryLoad.OLDER && !p.moreOlder ||
            direction == GalleryLoad.NEWER && !p.moreNewer) return@loadPage
        p.loading = true
        older.isEnabled = false
        older.text = "正在读取…"
        val boundary = if (direction == GalleryLoad.NEWER) p.rows.firstOrNull() else p.rows.lastOrNull()
        executor.execute {
            val result = runCatching {
                if (direction == GalleryLoad.INITIAL) initial(p, kinds, folder)
                else {
                    val page = readPage(kinds, checkNotNull(boundary), direction == GalleryLoad.NEWER, false, pageSize + 1, folder)
                    if (direction == GalleryLoad.NEWER)
                        GalleryWindow(page.take(pageSize).asReversed(), page.size > pageSize, false)
                    else GalleryWindow(page.take(pageSize), false, page.size > pageSize)
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing || panel.parent !== host) return@runOnUiThread
                p.loading = false
                val isCurrent = forTab == tab && folder == bucket
                val visible = if (isCurrent) currentScroll() else null
                result.fold(onSuccess = { window ->
                    p.initialized = true
                    p.failed = null
                    p.failureMessage = null
                    p.denied = false
                    when (direction) {
                        GalleryLoad.INITIAL -> {
                            p.rows.clear(); p.rows.addAll(window.rows)
                            p.moreNewer = window.moreNewer; p.moreOlder = window.moreOlder
                        }
                        GalleryLoad.NEWER -> { p.rows.addAll(0, window.rows); p.moreNewer = window.moreNewer }
                        GalleryLoad.OLDER -> { p.rows.addAll(window.rows); p.moreOlder = window.moreOlder }
                    }
                    val target = window.anchor?.let { GalleryScroll(it, window.anchorTop) } ?: visible
                    if (isCurrent) render(target)
                }, onFailure = { error ->
                    p.failed = direction
                    p.denied = error is SecurityException
                    if (p.denied) {
                        (pages.values + bucketPages.snapshot().values).forEach {
                            it.rows.clear(); it.initialized = false; it.moreNewer = false; it.moreOlder = false
                        }
                        liveCovers.keys.toList().forEach(thumbnails::clear)
                    }
                    p.failureMessage = if (p.denied) "当前授权不能读取这些媒体，请调整权限。"
                        else "暂时无法读取，可重试或使用系统选片。"
                    android.util.Log.w("MoonDeviceGallery", "MediaStore read failed: ${error.javaClass.simpleName}")
                    if (isCurrent || p.denied) render(visible)
                })
            }
        }
    }
    panel.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) { liveCovers.keys.toList().forEach(thumbnails::clear) }
    })
    grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(view: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) return
            saveScroll()
            if (manager.findFirstVisibleItemPosition() in 0..3 && page().failed == null) load(GalleryLoad.NEWER)
        }
    })
    older.setOnClickListener { load(page().failed ?: GalleryLoad.OLDER) }
    host.removeAllViews()
    host.addView(panel, FrameLayout.LayoutParams(-1, -1))
    render(null)
    load(GalleryLoad.INITIAL)
}
