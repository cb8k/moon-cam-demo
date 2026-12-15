package io.github.mooncam.app

/** Only append against the exact projected snapshot behind the attached footer. */
internal fun timelineAppendEnd(rendered: List<*>, current: List<*>, count: Int, pageSize: Int): Int? {
    if (rendered !== current || count !in 0 until current.size || pageSize <= 0) return null
    return count + minOf(pageSize, current.size - count)
}
