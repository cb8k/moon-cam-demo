package io.github.mooncam.app

/** Group only explicit source links; never infer a pair from similar names or timestamps. */
internal data class RollEntry<T>(
    val value: T,
    val key: String,
    val source: String?,
    val timestamp: Long,
    val role: Role,
    val stableVersion: Int? = null
) {
    enum class Role { ORIGINAL, RESULT, LOCAL, PENDING, UNKNOWN }
}

internal data class RollGroup<T>(val id: String, val entries: List<RollEntry<T>>, private val preferredCoverKey: String? = null) {
    private val original = entries.firstOrNull { it.role == RollEntry.Role.ORIGINAL }
    val source = original?.key ?: entries.firstNotNullOfOrNull { it.source }
    val completed = entries.filter { it.role == RollEntry.Role.RESULT }
    val local = entries.filter { it.role == RollEntry.Role.LOCAL }
    val editions = entries.filter { it.role == RollEntry.Role.RESULT || it.role == RollEntry.Role.LOCAL }
    val pending = entries.count { it.role == RollEntry.Role.PENDING }
    val cover = if (preferredCoverKey == null) defaultCover() else entries.firstOrNull { it.key == preferredCoverKey } ?: defaultCover()

    private fun defaultCover() = editions.firstOrNull() ?: original ?: entries.first()
    val sortTime = original?.timestamp ?: entries.minOf { it.timestamp }

    fun versionOf(entry: RollEntry<T>): Int? {
        entry.stableVersion?.let { return it }
        val versions = if (entry.role == RollEntry.Role.LOCAL) local else completed
        return versions.indexOfFirst { it.key == entry.key }.takeIf { it >= 0 }?.let { versions.size - it }
    }
}

internal fun <T> groupRoll(entries: List<RollEntry<T>>): List<RollGroup<T>> =
    entries.groupBy { it.source ?: it.key }
        .map { (key, rows) -> RollGroup(key, rows.sortedWith(compareByDescending<RollEntry<T>> { it.timestamp }.thenByDescending { it.key })) }
        .sortedWith(compareByDescending<RollGroup<T>> { it.sortTime }.thenBy { it.id })
