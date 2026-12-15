package io.github.mooncam.app

import android.content.Context
import org.json.JSONObject

/** Monotonic labels within a project; removing a sibling never renumbers an existing version. */
internal class StableVersionStore(context: Context) {
    private val storage = context.getSharedPreferences("moon_version_sequence", Context.MODE_PRIVATE)

    @Synchronized fun <T> assign(project: String, entries: List<RollEntry<T>>): List<RollEntry<T>> {
        val variants = setOf(RollEntry.Role.LOCAL, RollEntry.Role.RESULT)
        if (entries.none { it.role in variants }) return entries
        val ledger = runCatching { JSONObject(storage.getString(project, "{}") ?: "{}") }.getOrElse { JSONObject() }
        var changed = false
        val assigned = hashMapOf<String, Int>()
        entries.asReversed().forEach { item ->
            if (item.role !in variants) return@forEach
            val field = "next_${item.role.name}"
            val existing = ledger.optInt(item.key)
            if (existing > 0) assigned[item.key] = existing
            else {
                val next = ledger.optInt(field, 1)
                ledger.put(item.key, next)
                ledger.put(field, next + 1)
                assigned[item.key] = next
                changed = true
            }
        }
        if (changed) storage.edit().putString(project, ledger.toString()).apply()
        return entries.map { it.copy(stableVersion = assigned[it.key]) }
    }
}
