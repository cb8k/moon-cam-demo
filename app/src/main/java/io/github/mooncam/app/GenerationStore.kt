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
    val overwriteUri: String? = null,
    // Official cloud mode (Moon Gateway): model/resolution on the server,
    // charged in points. Null for bring-your-own-key jobs.
    val cloudModel: String? = null,
    val cloudResolution: String? = null,
    // Server job id once submitted; lets a paused/timed-out cloud job
    // fetch its result again (kept 7 days) without being charged twice.
    val cloudJobId: String? = null,
    // Manual-retry generation for the idempotency key. Bumped only after the
    // server job is known failed/refunded (or its result expired), so a
    // retry after a lost submit response reuses the same key and can never
    // double-charge, while a retry after a refund gets a fresh key.
    val cloudAttempt: Int = 0,
    // 自动恢复轮次（1.5.21）：暂停任务启动/联网/新冲洗成功后自动恢复，
    // 跨启动计数落盘，最多 3 轮防循环；手动重试清零重新计。
    val autoRecoverRounds: Int = 0,
    val autoRecoverAt: Long = 0L,
    // 成片实际像素（1.5.21 分辨率守卫/显示），markResultReady 时读文件头填。
    val resultWidth: Int = 0,
    val resultHeight: Int = 0
) {
    internal val isCloud: Boolean get() = cloudModel != null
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

    // 卡顿专项（1.5.26）：list() 被队列状态/点击路径反复调用，此前每次
    // 全量 JSON 解码。按原文缓存解码结果，原文变化自动失效；TTL 过滤
    // 仍每次执行（便宜）。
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

    /** Record the gateway job id as soon as the server accepts a cloud job. */
    fun noteCloudJobId(id: String, jobId: String) = update(id) {
        if (it.isCloud && it.cloudJobId != jobId) it.copy(cloudJobId = jobId) else it
    }

    fun markResultReady(id: String, resultPath: String, actualCostUsd: Double?) = update(id) {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeFile(resultPath, bounds) }
        it.copy(
            status = GenerationStatus.READY_TO_SAVE,
            pauseEvidence = null,
            resultPath = resultPath,
            resultWidth = bounds.outWidth.coerceAtLeast(0),
            resultHeight = bounds.outHeight.coerceAtLeast(0),
            actualCostUsd = actualCostUsd,
            localSaveFailures = 0,
            lastError = null
        )
    }

    /**
     * Manual retry of a paused cloud job that never got a server job id.
     * Same local id is reused as the idempotency key, so even if the first
     * submit secretly landed, the server returns that job instead of charging twice.
     */
    fun requeuePausedCloud(id: String, manual: Boolean = false): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst {
            it.id == id && it.status == GenerationStatus.PAUSED && it.isCloud && it.cloudJobId.isNullOrBlank()
        }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(status = GenerationStatus.QUEUED, lastError = null,
            pauseEvidence = null, autoRetries = 0,
            autoRecoverRounds = if (manual) 0 else jobs[i].autoRecoverRounds)
        commitOrRestore(jobs, before)
    }

    /**
     * Manual retry after the server job failed and refunded (or its result
     * expired): fresh attempt suffix, so the resubmit is a new server job.
     * Only valid while the old server job id is on record as evidence.
     */
    fun requeuePausedCloudAfterFailure(id: String, manual: Boolean = false): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst {
            it.id == id && it.status == GenerationStatus.PAUSED && it.isCloud &&
                !it.cloudJobId.isNullOrBlank()
        }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(status = GenerationStatus.QUEUED, lastError = null,
            pauseEvidence = null, autoRetries = 0, cloudJobId = null,
            cloudAttempt = jobs[i].cloudAttempt + 1,
            autoRecoverRounds = if (manual) 0 else jobs[i].autoRecoverRounds)
        commitOrRestore(jobs, before)
    }

    /**
     * Claim one automatic-recovery round for a paused job (1.5.21).
     * Persisted count caps recovery at 3 rounds across restarts, with
     * backoff between rounds; false means exhausted or still backing off.
     */
    fun claimAutoRecover(id: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.PAUSED }
        if (i < 0) return@synchronized false
        val job = jobs[i]
        if (job.autoRecoverRounds >= MAX_AUTO_RECOVER_ROUNDS) return@synchronized false
        val backoffMs = when (job.autoRecoverRounds) {
            0 -> 0L
            1 -> 2 * 60 * 1000L
            else -> 10 * 60 * 1000L
        }
        if (job.autoRecoverAt > 0 && now - job.autoRecoverAt < backoffMs) return@synchronized false
        jobs[i] = job.copy(autoRecoverRounds = job.autoRecoverRounds + 1,
            autoRecoverAt = now, lastError = "恢复冲洗中…")
        commitOrRestore(jobs, before)
    }

    /** Stop auto-recovering this job (expired+charged, 401/402): keep the record, explain why. */
    fun exhaustAutoRecover(id: String, error: String): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.PAUSED }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(autoRecoverRounds = MAX_AUTO_RECOVER_ROUNDS,
            lastError = error, pausedAt = System.currentTimeMillis())
        commitOrRestore(jobs, before)
    }

    /**
     * 手动「一键全部重试」（1.5.21）：把可恢复的暂停任务恢复轮次清零，
     * 交 GenerationWorker 串行按四类逻辑恢复。过期已扣点、401/402、
     * 自有密钥发送不确定/成片丢失的跳过并计数说明，口径同自动恢复。
     * 返回 (已排队数, 跳过原因计数)。
     */
    fun prepareRetryAllPaused(): Pair<Int, Map<String, Int>> = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        var queued = 0
        val skipped = mutableMapOf<String, Int>()
        fun skip(reason: String) { skipped[reason] = (skipped[reason] ?: 0) + 1 }
        for (i in jobs.indices) {
            val job = jobs[i]
            if (job.status != GenerationStatus.PAUSED) continue
            val error = job.lastError.orEmpty()
            val hasCloudJob = !job.cloudJobId.isNullOrBlank()
            when {
                hasCloudJob && (error.contains("保留期") || error.contains("已清理") ||
                    error.contains("没有这张")) -> skip("成片已过期，重冲会再扣点")
                error.contains("点数不够") -> skip("点数不够，去点数页充值")
                error.contains("登录失效") -> skip("登录失效，去额度页登录")
                !job.isCloud && job.pausedAction == GenerationPausedAction.REVIEW_CHARGES ->
                    skip("自有密钥扣费状态未知，需手动核对")
                job.pausedAction == GenerationPausedAction.OUTPUT_MISSING && !hasCloudJob &&
                    job.resultPath?.let { java.io.File(it).isFile } != true ->
                    skip("成片已丢失，需手动确认")
                else -> {
                    jobs[i] = job.copy(autoRecoverRounds = 0, autoRecoverAt = 0L,
                        lastError = "恢复冲洗中…")
                    queued++
                }
            }
        }
        if (queued > 0 && !commitOrRestore(jobs, before)) return@synchronized 0 to skipped
        queued to skipped
    }

    /** OUTPUT_MISSING but the result file is actually on disk: go straight to save. */
    internal fun forceReadyToSave(id: String): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst {
            it.id == id && it.status == GenerationStatus.PAUSED && it.resultPath != null
        }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(status = GenerationStatus.READY_TO_SAVE,
            localSaveFailures = 0, lastError = null, pauseEvidence = null)
        commitOrRestore(jobs, before)
    }

    /** Record what a refetch learned (failed/refunded, expired) on the paused row. */
    fun updatePausedError(id: String, error: String): Boolean = synchronized(LOCK) {
        val before = preferences.getString(KEY_JOBS, null)
        val jobs = decode(before).toMutableList()
        val i = jobs.indexOfFirst { it.id == id && it.status == GenerationStatus.PAUSED }
        if (i < 0) return@synchronized false
        jobs[i] = jobs[i].copy(lastError = error, pausedAt = System.currentTimeMillis())
        commitOrRestore(jobs, before)
    }

    fun markQueued(id: String, error: String? = null): Boolean =
        updatePaused(id, GenerationPausedAction.RETRY_UNSENT) {
            it.copy(status = GenerationStatus.QUEUED, lastError = error, pauseEvidence = null)
        }

    /** A confirmed resend gets a separate billing ID; replace only the selected paused row. */
    internal fun replaceUncertainWithRetry(id: String, newId: String, reservation: BudgetReservation): Boolean =
        updatePaused(id, GenerationPausedAction.REVIEW_CHARGES) {
            it.copy(id = newId, reservation = reservation, status = GenerationStatus.QUEUED,
                lastError = null, pauseEvidence = null, cloudJobId = null)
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
            when {
                // 官方冲洗同任务号幂等：进程被杀后直接重新排队，
                // 已提交的任务服务器原样返回并继续取结果，不重复扣点。
                job.status == GenerationStatus.PROCESSING && job.isCloud ->
                    job.copy(status = GenerationStatus.QUEUED, lastError = null, pauseEvidence = null)
                job.status == GenerationStatus.PROCESSING -> job.copy(
                    status = GenerationStatus.PAUSED,
                    lastError = "冲洗曾中断，扣费状态未知。请先核查服务商账单。",
                    pauseEvidence = GenerationPauseEvidence.SEND_UNCERTAIN,
                    pausedAt = System.currentTimeMillis()
                )
                else -> job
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
                    .put("pausedAt", job.pausedAt).put("autoRetries", job.autoRetries).put("discardOriginal", job.discardOriginal).put("overwriteUri", job.overwriteUri)
                    .put("cloudModel", job.cloudModel).put("cloudResolution", job.cloudResolution)
                    .put("cloudJobId", job.cloudJobId).put("cloudAttempt", job.cloudAttempt)
                    .put("autoRecoverRounds", job.autoRecoverRounds).put("autoRecoverAt", job.autoRecoverAt)
                    .put("resultWidth", job.resultWidth).put("resultHeight", job.resultHeight), job.apiRoute())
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
                            cloudModel = item.optString("cloudModel").takeIf { it.isNotBlank() && it != "null" },
                            cloudResolution = item.optString("cloudResolution").takeIf { it.isNotBlank() && it != "null" },
                            cloudJobId = item.optString("cloudJobId").takeIf { it.isNotBlank() && it != "null" },
                            cloudAttempt = item.optInt("cloudAttempt", 0).coerceAtLeast(0),
                            autoRecoverRounds = item.optInt("autoRecoverRounds", 0).coerceIn(0, MAX_AUTO_RECOVER_ROUNDS),
                            autoRecoverAt = item.optLong("autoRecoverAt", 0L),
                            resultWidth = item.optInt("resultWidth", 0).coerceAtLeast(0),
                            resultHeight = item.optInt("resultHeight", 0).coerceAtLeast(0),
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
        const val MAX_AUTO_RECOVER_ROUNDS = 3
        val TERMINAL_ACTIONS = setOf(
            GenerationPausedAction.OUTPUT_MISSING,
            GenerationPausedAction.REVIEW_CHARGES
        )
    }
}
