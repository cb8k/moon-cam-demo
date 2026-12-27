package io.github.mooncam.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

enum class GenerationStatus {
    QUEUED,
    PROCESSING,
    READY_TO_SAVE,
    PAUSED
}

data class PendingGeneration(
    val id: String,
    val sourcePath: String,
    val previewPath: String,
    val look: PhotoLook,
    val quality: PhotoQuality,
    val createdAt: Long,
    val captureZoneId: String,
    val status: GenerationStatus,
    val reservation: BudgetReservation,
    val provider: ImageProvider = ImageProvider.OPENAI,
    val recipe: GradeRecipe? = null,
    val originalGalleryUri: String? = null,
    val useCaptureTimeContext: Boolean = true,
    val resultPath: String? = null,
    val actualCostUsd: Double? = null,
    val lastError: String? = null,
    val configRevision: String = "legacy",
    val executionPrompt: String? = null,
    val inputUri: String? = null,
    val presetId: String? = null,
    val localSaveFailures: Int = 0,
    val textEdit: Boolean = false,
    private val apiRouteJson: String? = null,
    val pauseEvidence: GenerationPauseEvidence? = null,
    val outputLongEdge: Int? = null,
    val pausedAt: Long = 0L,
    val autoRetries: Int = 0,
    // AI 直出不保留原图：源文件只是临时件，任务结束清理，失败提示如实说明。
    val discardOriginal: Boolean = false,
    // 修图覆盖原图的目标条目（入队时已取得授权）；null 表示另存成片。
    val overwriteUri: String? = null
)
 {
    internal fun apiRoute(): MoonQueuedApiRoute =
        if (apiRouteJson == null) {
            if (configRevision == MoonQueuedApiCodec.BLOCK_OLD_READER) MoonQueuedApiRoute.Unavailable
            else MoonQueuedApiRoute.Legacy
        } else runCatching { MoonQueuedApiCodec.read(JSONObject(apiRouteJson)) }
            .getOrDefault(MoonQueuedApiRoute.Unavailable)

    internal fun bindApiRoute(ticket: MoonApiTicket): PendingGeneration {
        require(ticket.provider == provider && ticket.model == provider.editModel(quality)) { "Profile model and reserved quality differ" }
        val encoded = MoonQueuedApiCodec.write(JSONObject(), MoonQueuedApiRoute.Bound(ticket))
        require(MoonQueuedApiCodec.read(encoded) == MoonQueuedApiRoute.Bound(ticket)) { "Invalid API route ticket" }
        return copy(configRevision = MoonQueuedApiCodec.BLOCK_OLD_READER, apiRouteJson = encoded.toString())
    }

    // A completed remote request must never be requeued for generation.
    internal val needsLocalResultSave: Boolean
        get() = resultPath != null || localSaveFailures > 0 || status == GenerationStatus.READY_TO_SAVE

    internal val pausedAction: GenerationPausedAction
        get() = generationPausedAction(needsLocalResultSave, pauseEvidence)
}

class GenerationStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    // 1.5.26 卡顿专项：list() 每次全量 JSON 解码，按原文缓存。
    private var decodeCacheRaw: String? = null
    private var decodeCache: List<PendingGeneration>? = null

    fun list(): List<PendingGeneration> = synchronized(LOCK) {
        val raw = preferences.getString(KEY_JOBS, null)
        val jobs = decodeCache?.takeIf { decodeCacheRaw == raw } ?: decode(raw).also {
            decodeCacheRaw = raw; decodeCache = it
        }
        val now = System.currentTimeMillis()
        // Terminal error records (nothing left to retry) clear themselves after
        // 7 days so stale failures do not hang around forever. Actionable
        // paused jobs (unsent / local save) are kept until the user decides.
        val kept = jobs.filterNot { job ->
            job.status == GenerationStatus.PAUSED && job.pausedAt > 0 &&
                now - job.pausedAt > TERMINAL_PAUSED_TTL_MS &&
                job.pausedAction in TERMINAL_ACTIONS
        }
        if (kept.size != jobs.size) save(kept)
        kept.sortedByDescending { it.createdAt }
    }

    /** User dismisses a paused error record; only terminal records qualify. */
    fun dismissPaused(id: String): PendingGeneration? = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst {
            it.id == id && it.status == GenerationStatus.PAUSED && it.pausedAction in TERMINAL_ACTIONS
        }
        if (i < 0) return@synchronized null
        val job = jobs.removeAt(i)
        if (commitOrRestore(jobs, before)) job else null
    }

    /** Requeue an unsent failure for automatic retry; false when exhausted. */
    fun requeueUnsent(id: String, error: String): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.PROCESSING }
        if (i < 0 || jobs[i].autoRetries >= MAX_AUTO_RETRIES) return@synchronized false
        jobs[i] = jobs[i].copy(
            status = GenerationStatus.QUEUED, lastError = error,
            pauseEvidence = null, autoRetries = jobs[i].autoRetries + 1
        )
        commitOrRestore(jobs, before)
    }

    fun find(id: String): PendingGeneration? = list().firstOrNull { it.id == id }

    fun add(job: PendingGeneration): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before)
        if (jobs.any { it.id == job.id }) return@synchronized false
        commitOrRestore(jobs + job, before)
    }

    internal fun claimQueued(id: String): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.QUEUED && !it.needsLocalResultSave }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(status = GenerationStatus.PROCESSING, lastError = null)
        // Fail closed: never send a potentially billable request without a durable claim.
        commitOrRestore(jobs, before)
    }

    internal fun removeIfStatus(id: String, status: GenerationStatus): PendingGeneration? = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == status }
        if (i < 0) return@synchronized null
        val job = jobs.removeAt(i)
        if (commitOrRestore(jobs, before)) job else null
    }

    fun markResultReady(id: String, resultPath: String, actualCostUsd: Double?) = update(id) {
        it.copy(
            status = GenerationStatus.READY_TO_SAVE,
            pauseEvidence = null,
            resultPath = resultPath,
            actualCostUsd = actualCostUsd,
            localSaveFailures = 0,
            lastError = null
        )
    }

    fun markQueued(id: String, error: String? = null): Boolean =
        updatePaused(id, GenerationPausedAction.RETRY_UNSENT) {
            it.copy(status = GenerationStatus.QUEUED, lastError = error, pauseEvidence = null)
        }

    /** A confirmed resend gets a separate billing ID; replace only the selected paused row. */
    internal fun replaceUncertainWithRetry(id: String, newId: String, reservation: BudgetReservation): Boolean =
        updatePaused(id, GenerationPausedAction.REVIEW_CHARGES) {
            it.copy(id = newId, reservation = reservation, status = GenerationStatus.QUEUED,
                lastError = null, pauseEvidence = null)
        }

    /** 一键全部重试：未发送重新排队、本地保存重试，其余跳过并说明。 */
    fun prepareRetryAllPaused(): Pair<Int, Map<String, Int>> = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        var queued = 0; val skipped = mutableMapOf<String, Int>()
        for (i in jobs.indices) {
            val job = jobs[i]
            if (job.status != GenerationStatus.PAUSED) continue
            when (job.pausedAction) {
                GenerationPausedAction.RETRY_UNSENT -> {
                    jobs[i] = job.copy(status = GenerationStatus.QUEUED, lastError = null, pauseEvidence = null); queued++
                }
                GenerationPausedAction.RETRY_LOCAL_SAVE -> {
                    jobs[i] = job.copy(status = GenerationStatus.READY_TO_SAVE, localSaveFailures = 0, lastError = null, pauseEvidence = null); queued++
                }
                else -> skipped.merge("需手动核对", 1, Int::plus)
            }
        }
        if (queued > 0 && !commitOrRestore(jobs, before)) return@synchronized 0 to skipped
        queued to skipped
    }

    internal fun retryLocalSave(id: String): Boolean = updatePaused(id, GenerationPausedAction.RETRY_LOCAL_SAVE) {
        it.copy(status = GenerationStatus.READY_TO_SAVE, localSaveFailures = 0, lastError = null, pauseEvidence = null)
    }

    internal fun noteLocalSaveFailure(id: String, recoverable: Boolean, error: String): GenerationStatus? =
        synchronized(LOCK) {
            val jobs = decode(preferences.getString(KEY_JOBS, null)).toMutableList()
            val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.READY_TO_SAVE }
            if (i < 0) return@synchronized null
            val attempts = LocalSaveRetryPolicy.nextFailure(jobs[i].localSaveFailures, recoverable)
            val status = if (LocalSaveRetryPolicy.canTry(attempts)) GenerationStatus.READY_TO_SAVE else GenerationStatus.PAUSED
            jobs[i] = jobs[i].copy(status = status, localSaveFailures = attempts, lastError = error, pausedAt = if (status == GenerationStatus.PAUSED) System.currentTimeMillis() else jobs[i].pausedAt,
                pauseEvidence = if (recoverable) null else GenerationPauseEvidence.OUTPUT_MISSING)
            save(jobs)
            status
        }

    private fun updatePaused(id: String, action: GenerationPausedAction, update: (PendingGeneration) -> PendingGeneration): Boolean =
        synchronized(LOCK) {
            val before = preferences.getString(KEY_JOBS, null)
            val jobs = decode(before).toMutableList()
            val i = jobs.indexOfFirst {
                it.id == id && it.status == GenerationStatus.PAUSED && it.pausedAction == action
            }
            if (i < 0) return@synchronized false
            jobs[i] = update(jobs[i])
            commitOrRestore(jobs, before)
        }

    // A failed commit may already have changed SharedPreferences in this process.
    // Restore the snapshot under LOCK so neither the UI nor a worker trusts it.
    private fun commitOrRestore(jobs: List<PendingGeneration>, before: String?): Boolean {
        if (save(jobs)) return true
        preferences.edit().putString(KEY_JOBS, before).commit()
        return false
    }

    fun pause(id: String, error: String, evidence: GenerationPauseEvidence = GenerationPauseEvidence.SEND_UNCERTAIN) = update(id) {
        if (it.status != GenerationStatus.PROCESSING) it
        else it.copy(status = GenerationStatus.PAUSED, lastError = error, pauseEvidence = evidence, pausedAt = System.currentTimeMillis())
    }

    fun recoverInterruptedJobs() = mutate { jobs ->
        jobs.replaceAll { job ->
            if (job.status == GenerationStatus.PROCESSING) {
                job.copy(
                    status = GenerationStatus.PAUSED,
                    lastError = "冲洗曾中断，扣费状态未知。请先核查服务商账单。",
                    pauseEvidence = GenerationPauseEvidence.SEND_UNCERTAIN,
                    pausedAt = System.currentTimeMillis()
                )
            } else {
                job
            }
        }
    }

    fun remove(id: String): PendingGeneration? = synchronized(LOCK) {
        val jobs = decode(preferences.getString(KEY_JOBS, null)).toMutableList()
        val removed = jobs.firstOrNull { it.id == id }
        jobs.removeAll { it.id == id }
        save(jobs)
        removed
    }

    private fun update(id: String, transform: (PendingGeneration) -> PendingGeneration) =
        mutate { jobs -> jobs.replaceAll { if (it.id == id) transform(it) else it } }

    private fun mutate(block: (MutableList<PendingGeneration>) -> Unit) = synchronized(LOCK) {
        val jobs = decode(preferences.getString(KEY_JOBS, null)).toMutableList()
        block(jobs)
        save(jobs)
        Unit
    }

    private fun save(jobs: List<PendingGeneration>): Boolean {
        val array = JSONArray()
        jobs.forEach { job ->
            array.put(
                MoonQueuedApiCodec.write(JSONObject()
                    .put("id", job.id)
                    .put("sourcePath", job.sourcePath)
                    .put("previewPath", job.previewPath)
                    .put("look", job.look.name)
                    .put("quality", job.quality.name)
                    .put("createdAt", job.createdAt)
                    .put("captureZoneId", job.captureZoneId)
                    .put("status", job.status.name)
                    .put("provider", job.provider.name)
                    .put("recipeTitle", job.recipe?.title)
                    .put("recipeDirection", job.recipe?.direction)
                    .put("recipeCreative", job.recipe?.creative ?: false)
                    .put("recipeCategory", job.recipe?.category?.id)
                    .put("reservationMonth", job.reservation.monthKey)
                    .put("reservationAmount", job.reservation.amountUsd)
                    .put("reservationQuality", job.reservation.qualityKey)
                    .put("originalGalleryUri", job.originalGalleryUri)
                    .put("inputUri", job.inputUri).put("presetId", job.presetId).put("textEdit", job.textEdit)
                    .put("useCaptureTimeContext", job.useCaptureTimeContext)
                    .put("resultPath", job.resultPath)
                    .put("localSaveFailures", job.localSaveFailures)
                    .put("actualCostUsd", job.actualCostUsd)
                    .put("lastError", job.lastError)
                    .put("pauseEvidence", job.pauseEvidence?.name)
                    .put("configRevision", job.configRevision)
                    .put("executionPrompt", job.executionPrompt)
                    .put("outputLongEdge", MoonAiDirectOutput.normalize(job.outputLongEdge))
                    .put("pausedAt", job.pausedAt).put("autoRetries", job.autoRetries).put("discardOriginal", job.discardOriginal).put("overwriteUri", job.overwriteUri), job.apiRoute())
            )
        }
        return preferences.edit().putString(KEY_JOBS, array.toString()).commit()
    }

    private fun decode(raw: String?): List<PendingGeneration> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(
                        PendingGeneration(
                            id = item.getString("id"),
                            sourcePath = item.getString("sourcePath"),
                            previewPath = item.getString("previewPath"),
                            look = parsePhotoLook(item.getString("look")),
                            quality = PhotoQuality.valueOf(item.getString("quality")),
                            createdAt = item.getLong("createdAt"),
                            captureZoneId = item.optString(
                                "captureZoneId",
                                ZoneId.systemDefault().id
                            ),
                            status = runCatching {
                                GenerationStatus.valueOf(item.getString("status"))
                            }.getOrDefault(GenerationStatus.QUEUED),
                            provider = ImageProvider.fromId(item.optString("provider")),
                            recipe = item.optString("recipeDirection")
                                .takeIf { it.isNotBlank() && it != "null" }
                                ?.let { direction ->
                                    val creative = item.optBoolean("recipeCreative")
                                    GradeRecipe(item.optString("recipeTitle"), direction, creative,
                                        PresetCategory.read(item.optString("recipeCategory"), creative))
                                },
                            reservation = BudgetReservation(
                                monthKey = item.getString("reservationMonth"),
                                amountUsd = item.getDouble("reservationAmount"),
                                qualityKey = item.getString("reservationQuality")
                            ),
                            originalGalleryUri = item.optString("originalGalleryUri")
                                .takeIf { it.isNotBlank() && it != "null" },
                            useCaptureTimeContext = item.optBoolean("useCaptureTimeContext", true),
                            inputUri = item.optString("inputUri").takeIf { it.startsWith("content:") },
                            presetId = item.optString("presetId").ifBlank { null },
                            textEdit = item.optBoolean("textEdit"),
                            resultPath = item.optString("resultPath")
                                .takeIf { it.isNotBlank() && it != "null" },
                            localSaveFailures = item.optInt("localSaveFailures", 0)
                                .coerceIn(0, LocalSaveRetryPolicy.MAX_ATTEMPTS),
                            actualCostUsd = item.optDouble("actualCostUsd", Double.NaN)
                                .takeIf { it.isFinite() && it >= 0.0 },
                            configRevision = if (item.has("apiRoute") || item.optString("configRevision") == MoonQueuedApiCodec.BLOCK_OLD_READER)
                                MoonQueuedApiCodec.BLOCK_OLD_READER else item.optString("configRevision", "legacy"),
                            apiRouteJson = if (!item.has("apiRoute")) null else
                                MoonQueuedApiCodec.write(JSONObject(), MoonQueuedApiCodec.read(item)).toString(),
                            executionPrompt = item.optString("executionPrompt").takeIf { it.isNotBlank() },
                            pauseEvidence = decodeGenerationPauseEvidence(item.optString("pauseEvidence")),
                            outputLongEdge = MoonAiDirectOutput.normalize(item.opt("outputLongEdge") as? Int),
                            pausedAt = item.optLong("pausedAt", 0L),
                            autoRetries = item.optInt("autoRetries", 0).coerceIn(0, 2),
                            discardOriginal = item.optBoolean("discardOriginal"),
                            overwriteUri = item.optString("overwriteUri").takeIf { it.startsWith("content:") },
                            lastError = item.optString("lastError")
                                .takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private companion object {
        fun parsePhotoLook(value: String): PhotoLook = when (value) {
            // Migrate queues created by versions that exposed these retired profiles.
            "STUDIO" -> PhotoLook.PORTRAIT
            "TATTOO", "FILM" -> PhotoLook.COLOR
            else -> runCatching { PhotoLook.valueOf(value) }.getOrDefault(PhotoLook.COLOR)
        }

        val LOCK = Any()
        const val PREFERENCES = MoonUpgradeCompat.QUEUE_PREFS
        const val KEY_JOBS = "jobs"
        const val TERMINAL_PAUSED_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_AUTO_RETRIES = 2
        val TERMINAL_ACTIONS = setOf(
            GenerationPausedAction.OUTPUT_MISSING,
            GenerationPausedAction.REVIEW_CHARGES
        )
    }
}
