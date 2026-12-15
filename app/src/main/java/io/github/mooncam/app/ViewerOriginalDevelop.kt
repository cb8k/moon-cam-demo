package io.github.mooncam.app

/** Follow only saved project source links, never the last editing input or the displayed result. */
internal fun viewerDevelopOriginal(
    result: String, sourceLinks: Map<String, String>, knownEditions: Set<String>
): String? {
    val seen = hashSetOf(result)
    var current = sourceLinks[result] ?: return null
    while (seen.add(current)) {
        val source = sourceLinks[current]
        if (source == null) return current.takeIf { it.isNotBlank() && it !in knownEditions }
        current = source
    }
    return null
}
