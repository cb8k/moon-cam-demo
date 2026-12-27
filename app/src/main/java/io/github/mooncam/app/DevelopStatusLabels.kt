package io.github.mooncam.app

internal fun jobServiceLabel(job: PendingGeneration): String = job.provider.displayName

internal fun GenerationStatus.label() = when (this) {
    GenerationStatus.QUEUED -> "已排队"
    GenerationStatus.PROCESSING -> "冲洗中"
    GenerationStatus.READY_TO_SAVE -> "保存中"
    GenerationStatus.PAUSED -> "已暂停"
}

internal fun jobTitle(job: PendingGeneration) =
    job.recipe?.title?.takeIf { it.isNotBlank() } ?: "跟随相机影调"

internal fun queueSummary(jobs: List<PendingGeneration>): String {
    val counts = jobs.groupingBy { it.status }.eachCount()
    return GenerationStatus.entries.mapNotNull { status ->
        counts[status]?.let { "${status.label()} $it" }
    }.joinToString(" · ")
}

/** 冲洗中带已等待秒数：卡住时用户能看出等了多久，不再无限旋转无进度。 */
internal fun PendingGeneration.statusLabelWithElapsed(nowMs: Long = System.currentTimeMillis()): String =
    if (status == GenerationStatus.PROCESSING) {
        val sec = ((nowMs - createdAt) / 1000).coerceAtLeast(0)
        if (sec > 120) "上游较慢，还在冲洗 · 已等待 ${sec} 秒" else "冲洗中 · 已等待 ${sec} 秒"
    } else status.label()
