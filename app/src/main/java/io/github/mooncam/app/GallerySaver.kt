package io.github.mooncam.app

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GallerySaver {
    data class SavedPhoto(
        val uri: Uri,
        val displayName: String,
        val dateAddedSeconds: Long
    )

    /**
     * Save with hard timeouts and fallbacks. Some OEM MediaProviders
     * (Flyme) can hang insert/openOutputStream/update indefinitely with no
     * exception; an unbounded call latches the shutter busy and the photo
     * silently never lands. Each attempt runs on a daemon thread with a
     * timeout, then falls back: chosen album -> Pictures/Moon-Cam (ASCII,
     * no subfolder) -> app-specific external Pictures. Returns the Uri and
     * a user-visible note when a fallback location was used.
     */
    fun saveFileResilient(context: Context, source: File, displayName: String): Pair<Uri, String?> {
        val attempts: List<Pair<String?, String?>> = listOf(
            null to null,
            "Pictures/Moon-Cam" to "相册写入无响应，原片已改存 Pictures/Moon-Cam",
            "" to "相册写入无响应，原片已改存 Moon 应用目录，请在相册页导出"
        )
        var lastError: Exception? = null
        for ((forcedPath, note) in attempts) {
            try {
                val uri = withTimeout(8_000L, "MediaStore save") {
                    if (forcedPath == "") saveToAppDir(context, source, displayName)
                    else save(context, displayName, forcedRelativePath = forcedPath) { output ->
                        val expected = source.length()
                        check(source.inputStream().use { it.copyTo(output) } == expected) {
                            "Photo data became unavailable"
                        }
                    }
                }
                return uri to note
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError ?: IllegalStateException("Unable to save the photo")
    }

    fun saveToAppDirPublic(context: Context, source: File, displayName: String): Uri =
        saveToAppDir(context, source, displayName)

    private fun saveToAppDir(context: Context, source: File, displayName: String): Uri {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "Moon-Cam")
        check(dir.isDirectory || dir.mkdirs()) { "Unable to create the fallback photo folder" }
        val target = File(dir, displayName)
        source.inputStream().use { input ->
            target.outputStream().use { output ->
                check(input.copyTo(output) == source.length()) { "Photo data became unavailable" }
            }
        }
        return Uri.fromFile(target)
    }

    private fun <T> withTimeout(timeoutMs: Long, what: String, block: () -> T): T {
        val future = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "moon-gallery-save").apply { isDaemon = true }
        }.submit(java.util.concurrent.Callable { block() })
        try {
            return future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (error: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            throw IllegalStateException("$what timed out after ${timeoutMs}ms", error)
        } catch (error: java.util.concurrent.ExecutionException) {
            throw (error.cause as? Exception) ?: error
        }
    }

    fun saveFile(context: Context, source: File, displayName: String): Uri {
        check(source.isFile && source.length() > 0) { "No photo data was captured" }
        val expected = source.length()
        return save(context, displayName) { output ->
            // 截断拷贝（磁盘满等）不能算保存成功：字节数必须与源文件一致。
            check(source.inputStream().use { it.copyTo(output) } == expected) { "Photo data became unavailable" }
        }
    }

    /**
     * RAW dual-save archive copy (DNG). Extra file only: callers save the
     * JPEG original first and treat a DNG failure as a notice, never as a
     * failed photo.
     */
    fun saveDngFile(context: Context, source: File, displayName: String): Uri {
        check(source.isFile && source.length() > 0) { "No RAW data was captured" }
        val expected = source.length()
        return save(context, displayName, "image/x-adobe-dng") { output ->
            check(source.inputStream().use { it.copyTo(output) } == expected) {
                "RAW data became unavailable"
            }
        }
    }

    fun saveImportedOriginal(context: Context, source: File): Uri {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(source.absolutePath, bounds)
        val mime = bounds.outMimeType ?: error("Unsupported photo")
        val extension = when (mime) {
            "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"
            "image/heif", "image/heic" -> "heic"; "image/avif" -> "avif"
            "image/gif" -> "gif"; "image/bmp" -> "bmp"
            else -> error("Unsupported photo")
        }
        val expected = source.length()
        check(expected > 0) { "No photo data was captured" }
        return save(context, "MOONCAM_ORIGINAL_${java.util.UUID.randomUUID()}.$extension", mime) {
            out -> source.inputStream().use { input -> check(input.copyTo(out) == expected) }
        }
    }

    fun saveBytes(context: Context, bytes: ByteArray, displayName: String): Uri {
        check(bytes.isNotEmpty()) { "No photo data was captured" }
        return save(context, displayName) { output -> output.write(bytes) }
    }

    fun saveEditedFile(
        context: Context,
        editedFile: File,
        displayName: String,
        source: File,
        preserveSourceCaptureTime: Boolean = true,
        verifyBeforePublish: ((Uri) -> Unit)? = null
    ): Uri {
        return GalleryExportStaging.withCopy(context.cacheDir, editedFile) { temp ->
            copyUsefulExif(source, temp, preserveSourceCaptureTime)
            save(context, displayName, verifyBeforePublish = verifyBeforePublish) { out ->
                check(temp.inputStream().use { it.copyTo(out) } > 0) { "Photo data became unavailable" }
            }.also { uri ->
                if (!preserveSourceCaptureTime) {
                    markImportedResultAsNew(context, uri, System.currentTimeMillis())
                }
            }
        }
    }

    /**
     * 修图覆盖原图：把成片写回已有 MediaStore 条目，不新建文件。
     * 先在临时副本上备好 EXIF 并校验可读，再截断写入，避免写一半才发现坏图。
     * 授权不足抛 SecurityException、格式不支持抛 IllegalStateException，
     * 调用方据此回退另存。文件名/目录/拍摄时间保留原条目的，只更新修改时间与尺寸。
     */
    fun overwriteEditedFile(
        context: Context,
        target: Uri,
        editedFile: File,
        source: File,
        preserveSourceCaptureTime: Boolean = true
    ): Uri {
        check(MoonSaveOptions.isOverwritableType(context, target)) {
            "Only JPEG photos can be overwritten in place"
        }
        return GalleryExportStaging.withCopy(context.cacheDir, editedFile) { temp ->
            copyUsefulExif(source, temp, preserveSourceCaptureTime)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(temp.absolutePath, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == "image/jpeg") {
                "Edited photo is not a readable JPEG"
            }
            val resolver = context.contentResolver
            // "wt" 先截断原文件：写一半失败（磁盘满/IO）原图就没了。
            // 先把原图备份到 cache，写入失败时原样恢复，再抛错让调用方另存。
            val backup = File.createTempFile("moon-overwrite-backup-", ".jpg", context.cacheDir)
            try {
                val backedUp = resolver.openInputStream(target)?.use { input ->
                    backup.outputStream().use { input.copyTo(it) }
                } ?: error("Unable to read the original photo for overwrite")
                check(backedUp > 0 && backedUp == backup.length()) { "Unable to back up the original photo" }
                try {
                    resolver.openOutputStream(target, "wt")?.use { out ->
                        check(temp.inputStream().use { it.copyTo(out) } == temp.length()) {
                            "Photo data became unavailable"
                        }
                    } ?: error("Unable to open the original photo for overwrite")
                    val written = resolver.openFileDescriptor(target, "r")?.use { it.statSize } ?: -1L
                    check(written == temp.length()) { "Overwritten photo size mismatch" }
                } catch (error: Exception) {
                    runCatching {
                        resolver.openOutputStream(target, "wt")?.use { out ->
                            backup.inputStream().use { it.copyTo(out) }
                        }
                    }
                    throw error
                }
            } finally {
                backup.delete()
            }
            runCatching {
                resolver.update(
                    target,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1_000L)
                        put(MediaStore.Images.Media.WIDTH, bounds.outWidth)
                        put(MediaStore.Images.Media.HEIGHT, bounds.outHeight)
                        put(MediaStore.Images.Media.SIZE, temp.length())
                    },
                    null, null
                )
            }
            target
        }
    }

    fun findCompleted(context: Context, displayName: String): Uri? {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val known = (listOf(GalleryPaths.relative(GalleryPaths.classify(displayName))) +
            MoonPhotoDestination.knownExportPaths(context)).distinct()
        val pathColumn = MediaStore.Images.Media.RELATIVE_PATH
        return known.chunked(100).firstNotNullOfOrNull { paths ->
            val slots = paths.joinToString(",") { "?" }
            context.contentResolver.query(
                images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.SIZE),
                "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND $pathColumn IN ($slots) AND ${MediaStore.Images.Media.IS_PENDING} = 0",
                (listOf(displayName) + paths.map { it + "/" }).toTypedArray(),
                "${MediaStore.Images.Media._ID} DESC"
            )?.use {
                // 0 字节的已发布行（写一半被发布/系统异常）不算保存成功，
                // 否则调用方会删掉手里的唯一副本。
                if (it.moveToFirst() && it.getLong(1) > 0)
                    ContentUris.withAppendedId(images, it.getLong(0)) else null
            }
        }
    }

    fun listEditedPhotos(context: Context): List<SavedPhoto> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        fun prefix(value: String) = value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
        val moon = prefix("MOONCAM_")
        val locations = GalleryPaths.Kind.entries.map { GalleryPaths.relative(it) + "/" to moon } +
            MoonPhotoDestination.knownExportPaths(context).map { "$it/" to moon } +
            listOf(
                GalleryPaths.ROOT + "/" to moon,
                Environment.DIRECTORY_PICTURES + "/${MoonUpgradeCompat.PREVIOUS_ALBUM}/" to prefix("${MoonUpgradeCompat.PREVIOUS_PREFIX}_")
            )
        val photos = mutableListOf<SavedPhoto>()
        locations.distinct().chunked(100).forEach { batch ->
            val selection = batch.joinToString(" OR ", prefix = "(", postfix = ") AND ${MediaStore.Images.Media.IS_PENDING} = 0") {
                "(${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? ESCAPE '!')"
            }
            val selectionArgs = batch.flatMap { (path, pattern) -> listOf(path, pattern) }.toTypedArray()
            context.contentResolver.query(
                collection, projection, selection, selectionArgs,
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    photos += SavedPhoto(
                        uri = ContentUris.withAppendedId(collection, cursor.getLong(idColumn)),
                        displayName = cursor.getString(nameColumn),
                        dateAddedSeconds = cursor.getLong(dateColumn)
                    )
                }
            }
        }
        return photos.sortedWith(compareByDescending<SavedPhoto> { it.dateAddedSeconds }
            .thenByDescending { ContentUris.parseId(it.uri) })
    }

    fun delete(context: Context, uri: Uri): Boolean =
        context.contentResolver.delete(uri, null, null) > 0

    /** 删除结果：已删 / 需用户授权（附系统授权 IntentSender）/ 失败（附真实原因）。 */
    sealed interface DeleteResult {
        data object Deleted : DeleteResult
        data class NeedsConsent(val sender: android.content.IntentSender) : DeleteResult
        data class Failed(val reason: String) : DeleteResult
    }

    /**
     * Android 11+ 删除非本 App 创建的 MediaStore 媒体（导入图、重装后的
     * 旧图、其他 App 的图）会被系统拦：抛 RecoverableSecurityException
     * 或返回 0，必须走 MediaStore.createDeleteRequest 让用户授权后系统
     * 代删。旧实现直接 delete 吞异常，表现为「无法删除照片」。
     */
    fun deleteWithConsent(context: Context, uri: Uri): DeleteResult {
        if (uri.scheme == "file") {
            val file = uri.path?.let { File(it) }
            return if (file == null || !file.exists() || file.delete()) DeleteResult.Deleted
            else DeleteResult.Failed("应用目录里的文件删除失败，可能被占用。")
        }
        val resolver = context.contentResolver
        try {
            if (resolver.delete(uri, null, null) > 0) return DeleteResult.Deleted
            // 返回 0：条目已不存在算删掉；还在就是系统不让删，走授权。
            val exists = runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                    ?.use { it.moveToFirst() } ?: false
            }.getOrDefault(true)
            if (!exists) return DeleteResult.Deleted
            return consentRequest(context, uri)
                ?: DeleteResult.Failed("系统拒绝删除这张照片，且无法请求授权。")
        } catch (e: SecurityException) {
            val sender = if (android.os.Build.VERSION.SDK_INT >= 29)
                runCatching { (e as android.app.RecoverableSecurityException).userAction.actionIntent.intentSender }.getOrNull()
            else null
            return if (sender != null) DeleteResult.NeedsConsent(sender)
            else consentRequest(context, uri)
                ?: DeleteResult.Failed("系统要求授权删除，但授权入口不可用。")
        } catch (e: Exception) {
            return DeleteResult.Failed("删除出错：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 批量删除结果：已删 / 失败（附原因）/ 需一次系统授权的集合。 */
    data class BatchDeleteResult(
        val deleted: Set<Uri>,
        val failed: Map<Uri, String>,
        val needsConsent: List<Uri>,
        val sender: android.content.IntentSender?
    )

    /**
     * 批量删除：本 App 创建的直接删；非本 App 的收集起来走一次
     * MediaStore.createDeleteRequest(全部 Uri) 系统授权，不逐张弹。
     * 授权通过后系统已代删，调用方用 [stillExists] 复核每张的去向。
     */
    fun deleteBatchWithConsent(context: Context, uris: List<Uri>): BatchDeleteResult {
        val deleted = linkedSetOf<Uri>()
        val failed = linkedMapOf<Uri, String>()
        val consent = mutableListOf<Uri>()
        val resolver = context.contentResolver
        uris.distinct().forEach { uri ->
            if (uri.scheme == "file") {
                val file = uri.path?.let { File(it) }
                if (file == null || !file.exists() || file.delete()) deleted += uri
                else failed[uri] = "应用目录里的文件删除失败，可能被占用。"
                return@forEach
            }
            try {
                if (resolver.delete(uri, null, null) > 0) deleted += uri
                else if (!stillExists(context, uri)) deleted += uri
                else consent += uri
            } catch (e: SecurityException) {
                consent += uri
            } catch (e: Exception) {
                failed[uri] = "删除出错：${e.message ?: e.javaClass.simpleName}"
            }
        }
        var sender: android.content.IntentSender? = null
        if (consent.isNotEmpty()) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                sender = runCatching {
                    MediaStore.createDeleteRequest(resolver, consent).intentSender
                }.getOrNull()
            }
            if (sender == null) {
                consent.forEach { failed[it] = "系统拒绝删除，且无法请求授权。" }
                consent.clear()
            }
        }
        return BatchDeleteResult(deleted, failed, consent, sender)
    }

    /** MediaStore 条目是否还在；查不到按还在算，不假装已删。 */
    fun stillExists(context: Context, uri: Uri): Boolean {
        if (uri.scheme == "file") return uri.path?.let { File(it).exists() } ?: false
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                ?.use { it.moveToFirst() } ?: false
        }.getOrDefault(true)
    }

    private fun consentRequest(context: Context, uri: Uri): DeleteResult.NeedsConsent? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            DeleteResult.NeedsConsent(
                MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender)
        }.getOrNull()
    }

    fun markImportedResultAsNew(context: Context, uri: Uri, createdAtMillis: Long) {
        val resolver = context.contentResolver
        runCatching {
            resolver.openFileDescriptor(uri, "rw")?.use { descriptor ->
                val exif = ExifInterface(descriptor.fileDescriptor)
                val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
                    .format(Date(createdAtMillis))
                exif.setAttribute(ExifInterface.TAG_DATETIME, date)
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, date)
                exif.saveAttributes()
            }
        }
        runCatching {
            resolver.update(
                uri,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DATE_TAKEN, createdAtMillis)
                    put(MediaStore.Images.Media.DATE_MODIFIED, createdAtMillis / 1_000L)
                },
                null,
                null
            )
        }
    }

    private fun copyUsefulExif(
        source: File,
        destination: File,
        preserveSourceCaptureTime: Boolean
    ) {
        runCatching {
            val from = ExifInterface(source.absolutePath)
            val to = ExifInterface(destination.absolutePath)
            val tags = buildList {
                if (preserveSourceCaptureTime) {
                    add(ExifInterface.TAG_DATETIME)
                    add(ExifInterface.TAG_DATETIME_ORIGINAL)
                    add(ExifInterface.TAG_DATETIME_DIGITIZED)
                    add(ExifInterface.TAG_OFFSET_TIME)
                    add(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
                    add(ExifInterface.TAG_OFFSET_TIME_DIGITIZED)
                }
                addAll(listOf(
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_LENS_MAKE,
                ExifInterface.TAG_LENS_MODEL,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_FLASH
                ))
            }
            // 成片自带的上游元数据先清掉：GPS/XMP/描述可能含定位或提示词，
            // 只保留下面白名单从原片复制的拍摄参数。逐个 runCatching，
            // 某种格式不支持删标签时不拖垮整次复制。
            listOf(
                ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
                ExifInterface.TAG_XMP, ExifInterface.TAG_IMAGE_DESCRIPTION,
                ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
                "HostComputer", ExifInterface.TAG_CAMERA_OWNER_NAME,
                ExifInterface.TAG_BODY_SERIAL_NUMBER, ExifInterface.TAG_LENS_SERIAL_NUMBER
            ).forEach { tag -> runCatching { to.setAttribute(tag, null) } }
            tags.forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
            // Keep the provider result's orientation. Never copy the source orientation onto an edited JPEG.
            to.setAttribute(ExifInterface.TAG_SOFTWARE, "Moon-Cam")
            to.setAttribute(ExifInterface.TAG_USER_COMMENT, "Moon-Cam photographic development")
            to.saveAttributes()
        }
        // 剥离失败不能静默：JPEG 成片若还带着 GPS/XMP，抛错让调用方重试/另存，
        // 不能把带定位的成片当已清理发布。
        val isJpeg = runCatching {
            destination.inputStream().use { it.read() == 0xFF && it.read() == 0xD8 }
        }.getOrDefault(false)
        if (isJpeg) {
            val check = ExifInterface(destination.absolutePath)
            val leaked = listOf(
                ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_XMP
            ).any { check.getAttribute(it) != null }
            check(!leaked) { "Edited photo still carries location metadata" }
        }
    }

    private fun save(
        context: Context,
        displayName: String,
        mimeType: String? = null,
        verifyBeforePublish: ((Uri) -> Unit)? = null,
        forcedRelativePath: String? = null,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType ?: if (displayName.endsWith(".png", true)) "image/png" else "image/jpeg")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                // A stale custom-folder grant must never block saving a photo:
                // fall back to the Moon album path instead of failing the save.
                forcedRelativePath ?: runCatching {
                    MoonPhotoDestination.writePath(context, GalleryPaths.classify(displayName))
                }.getOrElse { GalleryPaths.relative(GalleryPaths.classify(displayName)) }
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create the gallery file")

        try {
            resolver.openOutputStream(uri)?.use(writer)
                ?: error("Unable to open the gallery file")
            verifyBeforePublish?.invoke(uri)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1) { "Unable to publish the gallery file" }
            return uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }
}
