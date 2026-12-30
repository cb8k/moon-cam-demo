package io.github.mooncam.app

import android.content.Context

internal fun GenerationStatus.label(c: Context) = MoonI18n.tr(c, when (this) {
    GenerationStatus.QUEUED -> "已排队"
    GenerationStatus.PROCESSING -> "冲洗中"
    GenerationStatus.READY_TO_SAVE -> "保存中"
    GenerationStatus.PAUSED -> "已暂停"
})

internal fun jobTitle(job: PendingGeneration) =
    job.recipe?.title?.takeIf { it.isNotBlank() } ?: "跟随相机影调"

internal fun queueSummary(c: Context, jobs: List<PendingGeneration>): String {
    val counts = jobs.groupingBy { it.status }.eachCount()
    return GenerationStatus.entries.mapNotNull { status ->
        counts[status]?.let { "${status.label(c)} $it" }
    }.joinToString(" · ")
}

/** 队列/版本列表里显示的服务名；官方任务不再借用占位服务商名。 */
internal fun jobServiceLabel(c: Context, job: PendingGeneration): String =
    if (job.isCloud) {
        val res = job.cloudResolution?.takeIf { it.isNotBlank() }
        MoonI18n.tr(c, "官方冲洗") + " · " + MoonI18n.tr(c, MoonCloud.modelLabel(job.cloudModel)) +
            (res?.let { " · $it" } ?: "")
    } else job.provider.displayName

/** 冲洗中带已等待秒数：卡住时用户能看出等了多久，不再无限旋转无进度。 */
internal fun PendingGeneration.statusLabelWithElapsed(c: Context, nowMs: Long = System.currentTimeMillis()): String =
    if (status == GenerationStatus.PROCESSING) {
        val sec = ((nowMs - createdAt) / 1000).coerceAtLeast(0)
        MoonI18n.tr(c, if (sec > 120) "上游较慢，还在冲洗 · 已等待 ${sec} 秒" else "冲洗中 · 已等待 ${sec} 秒")
    } else status.label(c)
