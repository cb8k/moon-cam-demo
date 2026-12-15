package io.github.mooncam.app

import android.content.Context
import android.net.Uri

/** Device-local links to finished images. Neither a copy nor an upload of the image. */
internal class RecipeCoverStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("moon_recipe_covers_v1", Context.MODE_PRIVATE)

    fun get(id: String): Uri? = prefs.getString("cover:$id", null)?.let(Uri::parse)

    fun set(id: String, uri: Uri) = synchronized(lock) {
        if (id.isNotBlank() && uri.scheme == "content") {
            prefs.edit().putBoolean("seen:$id", true).putString("cover:$id", uri.toString()).apply()
        }
    }

    fun first(id: String?, uri: Uri) = synchronized(lock) {
        if (!id.isNullOrBlank() && !prefs.getBoolean("seen:$id", false)) set(id, uri)
    }

    fun reset(id: String) = synchronized(lock) {
        prefs.edit().putBoolean("seen:$id", true).remove("cover:$id").apply()
    }

    fun removePhoto(uri: Uri) = synchronized(lock) {
        val edit = prefs.edit()
        prefs.all.filter { (key, value) -> key.startsWith("cover:") && value == uri.toString() }
            .keys.forEach { edit.remove(it) }
        edit.apply()
    }

    private companion object { val lock = Any() }
}
