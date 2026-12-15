package io.github.mooncam.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/** Destination preferences only. MediaStore owns writes and indexing, even in a chosen local folder. */
internal object MoonPhotoDestination {
    enum class Choice(val label: String) {
        MOON("Moon 独立相册"), SYSTEM("系统相机相册"), CUSTOM("自定义文件夹")
    }

    const val SYSTEM_PATH = "DCIM/Camera"
    private const val PREFS = "moon_photo_destination"
    private const val VOLUME_AUTHORITY = "com.android.externalstorage.documents"
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun choice(context: Context) =
        Choice.entries.firstOrNull { it.name == prefs(context).getString("choice", null) } ?: Choice.MOON

    // Reject non-primary storage, cloud providers and paths Android MediaStore cannot use for images.
    internal fun customPath(documentId: String): String? {
        val volume = documentId.substringBefore(':', "")
        val path = documentId.substringAfter(':', "")
        val pieces = path.split('/')
        if (volume != "primary" || path.length > 1024 || pieces.size < 2 || pieces[0] !in setOf("DCIM", "Pictures") ||
            pieces.any { it.isBlank() || it.startsWith(".") || it.contains('\\') || it.any(Char::isISOControl) }) return null
        return path
    }

    private fun customUri(context: Context) = prefs(context).getString("uri", null)?.let(Uri::parse)
    private fun hasWriteGrant(context: Context, uri: Uri) =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    fun chooseBuiltIn(context: Context, choice: Choice) {
        require(choice != Choice.CUSTOM)
        val old = customUri(context)
        prefs(context).edit().putString("choice", choice.name).remove("uri").remove("path").apply()
        old?.let { runCatching { context.contentResolver.releasePersistableUriPermission(it, WRITE) } }
    }

    fun selectCustom(context: Context, uri: Uri) {
        require(uri.scheme == "content" && uri.authority == VOLUME_AUTHORITY && DocumentsContract.isTreeUri(uri))
        val path = requireNotNull(customPath(DocumentsContract.getTreeDocumentId(uri)))
        val old = customUri(context)
        val permissions = context.contentResolver
        val tree = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS)
        val writableDirectory = permissions.query(tree, columns, null, null, null)?.use { row ->
            row.moveToFirst() && row.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR &&
                (row.getInt(1) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0
        } == true
        check(writableDirectory)
        permissions.takePersistableUriPermission(uri, WRITE)
        try {
            check(hasWriteGrant(context, uri))
            val prefs = prefs(context)
            val known = prefs.getStringSet("knownPaths", emptySet()).orEmpty().toMutableSet()
            known += path
            check(prefs.edit()
                .putString("choice", Choice.CUSTOM.name)
                .putString("path", path)
                .putString("uri", uri.toString())
                .putStringSet("knownPaths", known)
                .commit())
        } catch (error: Exception) {
            if (old != uri) runCatching { permissions.releasePersistableUriPermission(uri, WRITE) }
            throw error
        }
        if (old != null && old != uri) runCatching { permissions.releasePersistableUriPermission(old, WRITE) }
    }

    fun shownPath(context: Context, kind: GalleryPaths.Kind): String = when (choice(context)) {
        Choice.MOON -> GalleryPaths.relative(kind)
        Choice.SYSTEM -> SYSTEM_PATH
        Choice.CUSTOM -> prefs(context).getString("path", null) ?: GalleryPaths.relative(kind)
    }

    fun activeGrantMissing(context: Context): Boolean =
        choice(context) == Choice.CUSTOM && customUri(context)?.let { hasWriteGrant(context, it) } != true

    fun writePath(context: Context, kind: GalleryPaths.Kind): String {
        check(!activeGrantMissing(context)) { "照片保存失败：请重新授权自定义文件夹，或改用 Moon 独立相册。" }
        return shownPath(context, kind)
    }

    fun knownExportPaths(context: Context): Set<String> =
        setOf(SYSTEM_PATH) + prefs(context).getStringSet("knownPaths", emptySet()).orEmpty()
}
