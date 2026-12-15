package io.github.mooncam.app

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/** Keeps the non-destructive link between an imported gallery image and its Moon-Cam result. */
class ImportLinkStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    internal data class ResultDetails(val title: String, val finishedAt: Long, val category: PresetCategory? = null,
        val agent: Boolean = false, val prompt: String? = null, val inputUri: String? = null, val presetId: String? = null,
        val textEdit: Boolean = false)

    fun link(resultUri: Uri, originalUri: Uri) = synchronized(LOCK) {
        val links = readLinks()
        links.put(resultUri.toString(), originalUri.toString())
        preferences.edit().putString(KEY_LINKS, links.toString()).commit()
    }

    // Store result metadata locally, never the photo bytes or credentials.
    internal fun recordResult(resultUri: Uri, title: String, finishedAt: Long, category: PresetCategory? = null, direction: String? = null, inputUri: String? = null, presetId: String? = null,
        textEdit: Boolean = false) = synchronized(LOCK) {
        val details = readDetails()
        details.put(resultUri.toString(), JSONObject().put("title", title).put("finishedAt", finishedAt).put("category", category?.id).put("prompt", direction).put("input", inputUri).put("presetId", presetId).put("textEdit", textEdit))
        preferences.edit().putString(KEY_RESULT_DETAILS, details.toString()).commit()
    }

    internal fun recordAgentResult(resultUri: Uri, draft: AgentHandoff.Draft): Boolean = synchronized(LOCK) {
        val key = resultUri.toString()
        val links = readLinks().put(key, draft.project.toString())
        val details = readDetails().put(key, JSONObject().put("title", draft.title)
            .put("finishedAt", System.currentTimeMillis()).put("category", draft.category?.id)
            .put("agent", true).put("prompt", draft.prompt).put("input", draft.source.toString()).put("presetId", draft.presetId))
        preferences.edit().putString(KEY_LINKS, links.toString())
            .putString(KEY_RESULT_DETAILS, details.toString()).commit()
    }

    internal fun resultDetails(): Map<String, ResultDetails> = synchronized(LOCK) {
        val details = readDetails()
        details.keys().asSequence().mapNotNull { key ->
            val row = details.optJSONObject(key) ?: return@mapNotNull null
            val title = row.optString("title")
            val time = row.optLong("finishedAt")
            if (time > 0) key to ResultDetails(title, time, PresetCategory.byId(row.optString("category")),
                row.optBoolean("agent"), row.optString("prompt").takeIf { it.isNotBlank() },
                row.optString("input").takeIf { it.startsWith("content:") }, row.optString("presetId").ifBlank { null },
                row.optBoolean("textEdit")) else null
        }.toMap()
    }

    private fun readDetails(): JSONObject = runCatching {
        JSONObject(preferences.getString(KEY_RESULT_DETAILS, null) ?: "{}")
    }.getOrDefault(JSONObject())

    fun originalFor(resultUri: Uri): Uri? = synchronized(LOCK) {
        readLinks().optString(resultUri.toString())
            .takeIf { it.isNotBlank() }
            ?.let(Uri::parse)
    }

    fun snapshot(): Map<String, String> = synchronized(LOCK) {
        val links = readLinks()
        links.keys().asSequence().associateWith { links.optString(it) }.filterValues { it.isNotBlank() }
    }

    fun remove(resultUri: Uri) = synchronized(LOCK) {
        val links = readLinks()
        links.remove(resultUri.toString())
        val details = readDetails()
        details.remove(resultUri.toString())
        val normalized = preferences.getStringSet(KEY_NORMALIZED_DATES, emptySet()).orEmpty()
            .toMutableSet()
            .apply { remove(resultUri.toString()) }
        preferences.edit()
            .putString(KEY_LINKS, links.toString())
            .putString(KEY_RESULT_DETAILS, details.toString())
            .putStringSet(KEY_NORMALIZED_DATES, normalized)
            .commit()
    }

    fun isDateNormalized(resultUri: Uri): Boolean =
        resultUri.toString() in preferences.getStringSet(KEY_NORMALIZED_DATES, emptySet()).orEmpty()

    fun markDateNormalized(resultUri: Uri) = synchronized(LOCK) {
        val normalized = preferences.getStringSet(KEY_NORMALIZED_DATES, emptySet()).orEmpty()
            .toMutableSet()
            .apply { add(resultUri.toString()) }
        preferences.edit().putStringSet(KEY_NORMALIZED_DATES, normalized).commit()
    }

    private fun readLinks(): JSONObject = runCatching {
        JSONObject(preferences.getString(KEY_LINKS, null) ?: "{}")
    }.getOrDefault(JSONObject())

    private companion object {
        val LOCK = Any()
        const val PREFERENCES = MoonUpgradeCompat.RESULT_LINK_PREFS
        const val KEY_LINKS = "links"
        const val KEY_RESULT_DETAILS = "result_details"
        const val KEY_NORMALIZED_DATES = "normalized_dates"
    }
}
