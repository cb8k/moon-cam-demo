package io.github.mooncam.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@ExperimentalCamera2Interop
open class GenerationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {
    private val generationStore = GenerationStore(appContext)
    private val budgetStore = MonthlyBudgetStore(appContext)
    private val imageEditor = lazy { OpenAiImageEditor(appContext) }

    // Expedited work requests call getForegroundInfo() before doWork();
    // without this override WorkManager fails the request outright
    // (IllegalStateException) and queued develops never run.
    override fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannel()
        return foregroundInfo("正在冲洗照片")
    }

    override fun onStopped() {
        if (imageEditor.isInitialized()) imageEditor.value.cancelRequests()
        GenerationWorkScheduler.remoteWake.signal()
        super.onStopped()
    }

    override fun doWork(): Result {
        // 进程可能只为冲洗任务被拉起（没走 MainActivity）：先载入提示词包缓存，
        // 让 MoonPromptGuard 用上云端锁定段。
        MoonPromptPack.ensureLoaded(applicationContext)
        val local = inputData.getBoolean(GenerationWorkScheduler.SAVE_ONLY, false)

        if (local) {
            val job = LocalSaveRetryPolicy.next(
                generationStore.list().filter { it.status == GenerationStatus.READY_TO_SAVE },
                PendingGeneration::localSaveFailures,
                PendingGeneration::createdAt
            )
            if (job != null) {
                try { saveReadyResult(job) }
                catch (error: OutOfMemoryError) {
                    // 本机保存 OOM 不能崩进程循环重试：记一次失败走重试策略，成片文件保留。
                    Log.w(LOG_TAG, "Out of memory saving completed image", error)
                    localSaveFailed(job, recoverable = true, "成片已取得，但本机内存不足暂未保存。")
                }
            }
            // Do not use Result.retry(): backoff on this unique chain blocks all later outputs.
            if (generationStore.list().any {
                    it.status == GenerationStatus.READY_TO_SAVE && LocalSaveRetryPolicy.canTry(it.localSaveFailures)
                }) {
                GenerationWorkScheduler.enqueueLocal(applicationContext)
            }
            return Result.success()
        }

        return remoteOwner.withLock {
            if (isStopped) return@withLock Result.success()
            createNotificationChannel()
            try {
                setForegroundAsync(foregroundInfo("正在冲洗照片")).get(15, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@withLock Result.retry()
            } catch (error: Exception) {
                Log.w(LOG_TAG, "Foreground promotion failed; request not sent", error)
                return@withLock Result.retry()
            }
            if (isStopped) return@withLock Result.retry()
            generationStore.recoverInterruptedJobs()
            // 1.5.21: every paused develop auto-recovers (Otto: paused jobs
            // must not sit waiting for a tap, the bug will recur). Runs on
            // app start (MainActivity enqueues when jobs exist), on network
            // recovery (WorkManager CONNECTED constraint) and after each
            // successful develop below. Serial, capped at 3 rounds per job.
            runCatching { autoRecoverPaused() }
                .onFailure { Log.w(LOG_TAG, "Auto-recover scan failed", it) }
            val queue = GenerationParallelQueue(
                slots = if (applicationContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true) 1 else REMOTE_SLOTS,
                wake = GenerationWorkScheduler.remoteWake,
                pending = {
                    generationStore.list()
                        .filter { it.status == GenerationStatus.QUEUED && !it.needsLocalResultSave }
                        .sortedWith(compareBy(PendingGeneration::createdAt, PendingGeneration::id))
                },
                key = PendingGeneration::id,
                stopped = { isStopped },
                process = { job ->
                    try {
                        processQueuedJob(job)
                        // A success proves the route works right now: sweep
                        // paused jobs again while conditions are good.
                        val after = generationStore.find(job.id)
                        if (after == null || after.status == GenerationStatus.READY_TO_SAVE) {
                            runCatching { autoRecoverPaused() }
                                .onFailure { Log.w(LOG_TAG, "Auto-recover sweep failed", it) }
                        }
                    }
                    // OOM is an Error, not an Exception: without this the process
                    // dies, the job is requeued on restart, and it crashes again.
                    catch (error: OutOfMemoryError) {
                        Log.w(LOG_TAG, "Out of memory completing queued image", error)
                        val current = generationStore.find(job.id)
                        if (current?.status == GenerationStatus.PROCESSING) {
                            val message = honest(job, "照片太大，内存不足，冲洗已暂停。原片已保留。")
                            pauseWithRescue(job, message)
                            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
                        }
                    }
                    catch (error: Exception) {
                        Log.w(LOG_TAG, "Unable to complete queued image", error)
                        val current = generationStore.find(job.id)
                        if (current?.status == GenerationStatus.PROCESSING) {
                            val message = honest(job, "冲洗中断，已保留原片。请先核对服务商账单。")
                            pauseWithRescue(job, message)
                            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
                        }
                    }
                },
                cancelCalls = { if (imageEditor.isInitialized()) imageEditor.value.cancelRequests() }
            )
            try {
                queue.drain()
                Result.success()
            } finally {
                if (imageEditor.isInitialized()) imageEditor.value.close()
            }
        }
    }

    /** 不保留原图的任务失败时，文案不能再说「原片已保留」。 */
    private fun honest(job: PendingGeneration, message: String): String =
        if (!job.discardOriginal) message
        else message.replace("原片已保留", "原图未保留（已按设置不保存原图）")
            .replace("已保留原片", "原图未保留（已按设置不保存原图）")
            .replace("原片不覆盖", "原图未保留（已按设置不保存原图）")


    /**
     * P0 1.5.4: a paused/failed develop must never lose the photo. When the
     * user chose not to keep the AI-direct original, rescue it into the
     * gallery on pause instead of leaving it as an invisible temp file.
     */
    private fun pauseWithRescue(job: PendingGeneration, message: String,
        evidence: GenerationPauseEvidence = GenerationPauseEvidence.SEND_UNCERTAIN) {
        var finalMessage = message
        if (job.discardOriginal) {
            val source = File(job.sourcePath)
            if (source.isFile) {
                val name = "MOONCAM_ORIGINAL_" +
                    source.nameWithoutExtension.removePrefix("direct_").removePrefix("capture_") + ".jpg"
                val saved = runCatching {
                    val uri = GallerySaver.findCompleted(applicationContext, name)
                        ?: GallerySaver.saveFile(applicationContext, source, name)
                    // 读回校验：空/坏行不算已保存，不能在文案里假报。
                    val size = applicationContext.contentResolver
                        .openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
                    check(size > 0) { "Rescued original is empty" }
                    uri
                }.getOrNull()
                if (saved != null) {
                    finalMessage = message
                        .replace("原图未保留（已按设置不保存原图）", "原图已保存到相册")
                        .let { if (it.contains("原图已保存到相册")) it else "$it 原图已保存到相册。" }
                }
            }
        }
        generationStore.pause(job.id, finalMessage, evidence)
    }

    /**
     * 自动恢复所有已暂停冲洗（1.5.21，Otto 要求全自动、不等用户点）：
     * 串行逐个处理，单任务最多 3 轮（落盘计数+退避，见 GenerationStore）。
     * 唯一不自动重冲：成片已过 7 天保留期且当时已扣点（重冲=再扣一次）；
     * 401/402 试一次失败即停。自有密钥（非官方）发送不确定/成片丢失的
     * 无法证明没扣费，不自动重发，保留手动核对。
     */
    private fun autoRecoverPaused() {
        if (!recoverLock.tryLock()) return
        try {
            val paused = generationStore.list()
                .filter { it.status == GenerationStatus.PAUSED }
                .sortedWith(compareBy(PendingGeneration::createdAt, PendingGeneration::id))
            for (snapshot in paused) {
                if (isStopped || Thread.currentThread().isInterrupted) return
                val job = generationStore.find(snapshot.id) ?: continue
                if (job.status != GenerationStatus.PAUSED) continue
                runCatching { autoRecoverOne(job) }
                    .onFailure { Log.w(LOG_TAG, "Auto-recover ${job.id} failed", it) }
            }
        } finally {
            recoverLock.unlock()
        }
    }

    private fun autoRecoverOne(job: PendingGeneration) {
        val error = job.lastError.orEmpty()
        val hasCloudJob = !job.cloudJobId.isNullOrBlank()
        // 成片已过期清理且当时已扣点：自动重冲等于再扣一次钱，保持暂停说清。
        if (hasCloudJob && (error.contains("保留期") || error.contains("已清理") ||
                error.contains("没有这张"))) {
            generationStore.exhaustAutoRecover(job.id,
                "这张成片已过服务器 7 天保留期被清理，当时已扣点。自动重冲会再扣一次，所以先暂停；点这张任务选「重试」可手动再冲。原片已保留。")
            return
        }
        // 401/402 已自动试过一轮仍失败：停下指引额度页，不无限循环。
        val authOrPoints = error.contains("登录失效") || error.contains("点数不够")
        if (authOrPoints && job.autoRecoverRounds >= 1) {
            generationStore.exhaustAutoRecover(job.id,
                if (error.contains("点数不够"))
                    "点数不够，已自动恢复试过一次仍未成功。去设置 · 点数页充值后点这张任务重试，原片已保留，没扣点。"
                else
                    "官方冲洗登录失效，已自动恢复试过一次仍未成功。去额度页登录账号后点这张任务重试，不会重复扣点。")
            return
        }
        when (job.pausedAction) {
            GenerationPausedAction.RETRY_LOCAL_SAVE -> {
                if (!generationStore.claimAutoRecover(job.id)) return
                notifyRecovering(job)
                if (generationStore.retryLocalSave(job.id)) {
                    runCatching { GenerationWorkScheduler.enqueueLocal(applicationContext) }
                } else {
                    generationStore.updatePausedError(job.id, "成片保存自动恢复没排上，稍后会再试。原片已保留。")
                }
            }
            GenerationPausedAction.RETRY_UNSENT -> {
                if (!generationStore.claimAutoRecover(job.id)) return
                notifyRecovering(job)
                // 确认没发出去：同幂等键重新排队（官方）/原样重排（自有密钥）。
                val queued = if (job.isCloud && !hasCloudJob) generationStore.requeuePausedCloud(job.id)
                    else if (job.isCloud) { fetchAndFinish(job); return }
                    else generationStore.markQueued(job.id)
                if (!queued) generationStore.updatePausedError(job.id,
                    "自动恢复没排上队，稍后会再试。原片已保留，不会重复扣点。")
            }
            GenerationPausedAction.REVIEW_CHARGES -> {
                if (!job.isCloud) return // 自有密钥发送不确定，无法证明没扣费，不自动重发
                if (!generationStore.claimAutoRecover(job.id)) return
                notifyRecovering(job)
                if (hasCloudJob) fetchAndFinish(job)
                else if (!generationStore.requeuePausedCloud(job.id)) {
                    // 发送不确定但无服务器任务号：同幂等键重提，服务器已有同键任务原样返回。
                    generationStore.updatePausedError(job.id,
                        "自动恢复没排上队，稍后会再试。原片已保留，不会重复扣点。")
                }
            }
            GenerationPausedAction.OUTPUT_MISSING -> {
                // 成片文件其实还在：直接走保存；有服务器任务号：取回；
                // 都没有说明成片已丢且可能已扣费，不自动重冲防重复扣。
                when {
                    job.resultPath?.let { File(it).isFile } == true -> {
                        if (!generationStore.claimAutoRecover(job.id)) return
                        notifyRecovering(job)
                        if (generationStore.forceReadyToSave(job.id)) {
                            runCatching { GenerationWorkScheduler.enqueueLocal(applicationContext) }
                        }
                    }
                    hasCloudJob -> {
                        if (!generationStore.claimAutoRecover(job.id)) return
                        notifyRecovering(job)
                        fetchAndFinish(job)
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun notifyRecovering(job: PendingGeneration) {
        GenerationEvents.notify(applicationContext, job.id,
            GenerationEvents.STATUS_WAITING, error = "恢复冲洗中…")
    }

    /** 有服务器任务号的暂停任务：取回成片/等完成/失败退点后自动重冲。 */
    private fun fetchAndFinish(job: PendingGeneration) {
        val jobId = job.cloudJobId ?: return
        val deadline = System.currentTimeMillis() + 5 * 60 * 1000L
        while (!isStopped && !Thread.currentThread().isInterrupted) {
            val result = try {
                MoonCloud.fetchJobResult(applicationContext, jobId, job.cloudModel, job.cloudResolution)
            } catch (error: MoonCloud.AuthExpiredException) {
                generationStore.exhaustAutoRecover(job.id,
                    "官方冲洗登录失效，自动恢复已停。去额度页登录账号后点这张任务重新取结果，不会重复扣点。")
                return
            } catch (error: Exception) {
                generationStore.updatePausedError(job.id,
                    "自动恢复时没取到结果（${error.message?.take(80) ?: "网络中断"}），稍后会再试。原片已保留，不会重复扣点。")
                return
            }
            when (result) {
                is MoonCloud.RefetchResult.Done -> {
                    val live = generationStore.find(job.id)
                    if (live == null || live.status != GenerationStatus.PAUSED) return
                    val resultFile = File(File(live.sourcePath).parentFile, "moon_result_${live.id}.jpg")
                    val written = runCatching {
                        val bytes = MoonWatermark.apply(applicationContext, result.jpegBytes)
                        check(bytes.isNotEmpty()) { "empty result" }
                        resultFile.outputStream().use { it.write(bytes) }
                        check(resultFile.length() == bytes.size.toLong()) { "truncated" }
                    }.isSuccess
                    if (!written) {
                        generationStore.updatePausedError(job.id,
                            "成片取回了但写不进本机，稍后会自动再取。原片已保留，不会重复扣点。")
                        return
                    }
                    generationStore.markResultReady(live.id, resultFile.absolutePath, null)
                    GenerationEvents.notify(applicationContext, live.id, GenerationEvents.STATUS_SAVING)
                    runCatching { GenerationWorkScheduler.enqueueLocal(applicationContext) }
                    return
                }
                is MoonCloud.RefetchResult.Failed -> {
                    // 已失败退点：换新 attempt 自动重冲，净扣一次。
                    if (!generationStore.requeuePausedCloudAfterFailure(job.id)) {
                        generationStore.updatePausedError(job.id,
                            "服务器冲洗失败，${result.pointsRefunded} 点已退回。自动重冲没排上，稍后会再试。")
                    }
                    return
                }
                is MoonCloud.RefetchResult.Pending -> {
                    if (System.currentTimeMillis() >= deadline) {
                        generationStore.updatePausedError(job.id,
                            "服务器还在处理这张，稍后会自动再取结果。原片已保留，不会重复扣点。")
                        return
                    }
                    Thread.sleep(5_000L)
                }
                MoonCloud.RefetchResult.Expired -> {
                    generationStore.exhaustAutoRecover(job.id,
                        "这张成片已过服务器 7 天保留期被清理，当时已扣点。自动重冲会再扣一次，所以先暂停；点这张任务选「重试」可手动再冲。原片已保留。")
                    return
                }
            }
        }
    }

    private fun processQueuedJob(job: PendingGeneration): Result {
        if (isStopped || Thread.currentThread().isInterrupted || !generationStore.claimQueued(job.id)) return Result.success()
        val source = File(job.sourcePath)
        if (!source.isFile) {
            check(generationStore.removeIfStatus(job.id, GenerationStatus.PROCESSING) != null) {
                "Could not close the missing-source job"
            }
            budgetStore.release(job, status = "source_missing")
            deleteTemporaryFiles(job)
            GenerationEvents.notify(
                applicationContext,
                job.id,
                GenerationEvents.STATUS_FAILED,
                error = "找不到临时照片"
            )
            return Result.success()
        }

        if (job.isCloud) return processCloudJob(job, source)

        val configuration = SecureApiKeyStore(applicationContext)
        val profiles = openMoonApiProfiles(applicationContext)
        val route = job.apiRoute()
        val snapshot = MoonQueuedApiRouter.resolve(route, job.provider, job.quality, job.configRevision,
            legacy = { provider, revision, model ->
                runCatching {
                    profiles.ticketForLegacy(provider, revision, model)?.let { ticket ->
                        profiles.claim(ticket)?.let {
                            MoonQueuedCredentials(it.secret, it.workspace, model) { profiles.recordImageOutput(ticket) }
                        }
                    }
                }.getOrNull()
            },
            claim = { ticket ->
                runCatching {
                    profiles.claim(ticket)?.let {
                        MoonQueuedCredentials(it.secret, it.workspace, ticket.model) { profiles.recordImageOutput(ticket) }
                    }
                }.getOrNull()
            }
        )
        if (snapshot == null) {
            val message = if (route == MoonQueuedApiRoute.Legacy && configuration.revision(job.provider) == job.configRevision)
                "${job.provider.displayName} 的密钥或工作区不可用"
            else honest(job, "服务配置已变更或不可用。原片已保留，请从相册重新选择配方和服务。")
            pauseWithRescue(job, message, GenerationPauseEvidence.NOT_SENT)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
            return Result.success()
        }

        GenerationEvents.notify(
            applicationContext,
            job.id,
            GenerationEvents.STATUS_PROCESSING
        )

        return try {
            val edit = imageEditor.value.enhanceBlocking(
                source = source,
                apiKey = snapshot.secret.forUse(),
                workspace = snapshot.workspace,
                recipe = job.recipe ?: GradePresetStore.cameraRecipe(job.look),
                quality = job.quality,
                provider = job.provider,
                expectedModel = snapshot.model,
                executionPrompt = job.executionPrompt,
                canSend = { !isStopped && !Thread.currentThread().isInterrupted }
            )
            val resultFile = File(source.parentFile, "moon_result_${job.id}.jpg")
            val resultBytes = MoonWatermark.apply(applicationContext, edit.jpegBytes)
            check(resultBytes.isNotEmpty()) { "Provider returned an empty image" }
            resultFile.outputStream().use { it.write(resultBytes) }
            check(resultFile.length() == resultBytes.size.toLong()) { "Result file write truncated" }
            generationStore.markResultReady(job.id, resultFile.absolutePath, edit.actualCostUsd)
            // Failure to save capability evidence must not demote a decoded, ready-to-save result.
            runCatching(snapshot.recordImageOutput).onFailure { Log.w(LOG_TAG, "Unable to record provider capability") }
            runCatching { budgetStore.reconcile(job, edit) }
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_SAVING)
            runCatching { GenerationWorkScheduler.enqueueLocal(applicationContext) }
                .onFailure { Log.w(LOG_TAG, "Local result retained for next start", it) }
            Result.success()
        } catch (error: ImageEditException) {
            // A timeout can arrive after a paid request was accepted. Never resend automatically.
            val message = honest(job, error.message ?: "冲洗已暂停")
            MoonErrorLog.record(applicationContext, "develop:${job.provider.name}", message)
            // Failures confirmed unsent retry themselves a couple of times
            // instead of parking as an error record for the user to clear.
            if (error.safeToRetryUnsent && generationStore.requeueUnsent(job.id, message)) {
                runCatching { GenerationWorkScheduler.enqueue(applicationContext) }
                return Result.success()
            }
            val evidence = if (error.safeToRetryUnsent) GenerationPauseEvidence.NOT_SENT
                           else GenerationPauseEvidence.SEND_UNCERTAIN
            pauseWithRescue(job, message, evidence)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
            Result.success()
        } catch (error: Exception) {
            val message = if (error is java.io.IOException)
                "成片可能已取得但本机写入失败（多为存储空间不足）。请先腾空间，不要直接重新提交以免重复扣费。"
            else "冲洗中断，扣费状态未知。请先核对服务商账单。"
            MoonErrorLog.record(applicationContext, "develop:${job.provider.name}",
                "${error.javaClass.simpleName}: ${error.message ?: message}")
            pauseWithRescue(job, message)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
            Result.success()
        }
    }

    /** Official cloud mode: Moon Gateway charges points, no user API key involved. */
    private fun processCloudJob(job: PendingGeneration, source: File): Result {
        GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_PROCESSING)
        // 前台服务常驻通知显示进度：返回桌面后继续联网生成，不被强杀。
        runCatching {
            setForegroundAsync(foregroundInfo(
                (MoonI18n.tr(applicationContext, "官方冲洗中 · ") + MoonI18n.tr(applicationContext, MoonCloud.modelLabel(job.cloudModel)) + " ${job.cloudResolution ?: ""} · " + MoonI18n.tr(applicationContext, "预计") + MoonI18n.tr(applicationContext, MoonCloud.etaText(job.cloudModel))).trim()
            )).get(10, TimeUnit.SECONDS)
        }
        val recipe = job.recipe ?: GradePresetStore.cameraRecipe(job.look)
        val prompt = job.executionPrompt?.let(MoonPromptGuard::apply) ?: recipe.promptForDelivery()
        val promptWithWatermark = prompt + MoonWatermark.promptNote(applicationContext)
        return try {
            val result = MoonCloud.develop(
                context = applicationContext,
                source = source,
                prompt = promptWithWatermark,
                modelId = requireNotNull(job.cloudModel),
                resolution = job.cloudResolution ?: "2K",
                quality = job.quality,
                idempotencyKey = if (job.cloudAttempt == 0) job.id else "${job.id}-r${job.cloudAttempt}",
                canSend = { !isStopped && !Thread.currentThread().isInterrupted },
                onJobSubmitted = { jobId -> generationStore.noteCloudJobId(job.id, jobId) },
                presetId = job.presetId
            )
            val resultFile = File(source.parentFile, "moon_result_${job.id}.jpg")
            val resultBytes = MoonWatermark.apply(applicationContext, result.jpegBytes)
            check(resultBytes.isNotEmpty()) { "Provider returned an empty image" }
            resultFile.outputStream().use { it.write(resultBytes) }
            check(resultFile.length() == resultBytes.size.toLong()) { "Result file write truncated" }
            generationStore.markResultReady(job.id, resultFile.absolutePath, null)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_SAVING)
            runCatching { GenerationWorkScheduler.enqueueLocal(applicationContext) }
                .onFailure { Log.w(LOG_TAG, "Local result retained for next start", it) }
            Result.success()
        } catch (error: ImageEditException) {
            val message = honest(job, error.message ?: "官方冲洗已暂停")
            MoonErrorLog.record(applicationContext, "develop:moon-cloud",
                "preset=${job.presetId ?: "custom"} $message")
            if (error.safeToRetryUnsent && generationStore.requeueUnsent(job.id, message)) {
                runCatching { GenerationWorkScheduler.enqueue(applicationContext) }
                return Result.success()
            }
            val evidence = if (error.safeToRetryUnsent) GenerationPauseEvidence.NOT_SENT
                           else GenerationPauseEvidence.SEND_UNCERTAIN
            pauseWithRescue(job, message, evidence)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
            Result.success()
        } catch (error: Exception) {
            val message = honest(job, if (error is java.io.IOException)
                "成片可能已取得但本机写入失败（多为存储空间不足）。原片已保留，请腾空间后重试，不会重复扣点。"
            else "官方冲洗中断，点数状态以余额为准。原片已保留。")
            MoonErrorLog.record(applicationContext, "develop:moon-cloud",
                "preset=${job.presetId ?: "custom"} ${error.javaClass.simpleName}: ${error.message ?: message}")
            pauseWithRescue(job, message)
            GenerationEvents.notify(applicationContext, job.id, GenerationEvents.STATUS_FAILED, error = message)
            Result.success()
        }
    }

    private fun saveReadyResult(job: PendingGeneration) {
        val saveStartedAt = android.os.SystemClock.elapsedRealtime()
        val source = File(job.sourcePath)
        val resultFile = job.resultPath?.let(::File)
        try {
            val resolver = applicationContext.contentResolver
            fun verify(uri: android.net.Uri) =
                MoonAiDirectOutput.verifySaved(resolver, uri, job.outputLongEdge)
            val names = MoonAiDirectOutput.saveNames(job.id, job.outputLongEdge)
            var useName: String? = null
            var completed: android.net.Uri? = null
            for (name in names) {
                val found = GallerySaver.findCompleted(applicationContext, name)
                if (found == null) {
                    if (useName == null) useName = name
                    continue
                }
                try {
                    verify(found)
                    completed = found
                    break
                } catch (_: Exception) {
                    // Do not delete or overwrite a MediaStore row from an earlier attempt.
                }
            }
            if (completed == null && resultFile?.isFile != true) {
                localSaveFailed(job, recoverable = false, honest(job, "找不到设备上的成片文件。已保留原片，不会再次上传。"))
                return
            }
            var overwriteFellBack = false
            val uri = completed ?: requireNotNull(resultFile).let { edited ->
                val original = source.takeIf { it.isFile }
                val name = checkNotNull(useName) { "No available local output name" }
                MoonAiDirectOutput.withSizedResult(applicationContext.cacheDir, edited, job.outputLongEdge) { sized ->
                    val target = job.overwriteUri?.let { android.net.Uri.parse(it) }
                    val overwritten = target?.let {
                        runCatching {
                            GallerySaver.overwriteEditedFile(applicationContext, it, sized,
                                original ?: edited,
                                preserveSourceCaptureTime = original != null && job.useCaptureTimeContext)
                        }.onFailure { error ->
                            // 授权失效/格式不支持：不丢成片，回退另存并在完成提示里说明。
                            overwriteFellBack = true
                            Log.w(LOG_TAG, "Overwrite original failed, saving a copy instead", error)
                        }.getOrNull()
                    }
                    overwritten ?: GallerySaver.saveEditedFile(applicationContext, sized, name, original ?: edited,
                        preserveSourceCaptureTime = original != null && job.useCaptureTimeContext,
                        verifyBeforePublish = if (job.outputLongEdge == null) null else ::verify)
                }
            }
            job.originalGalleryUri?.takeIf { it != uri.toString() }?.let { original ->
                ImportLinkStore(applicationContext).apply {
                    check(link(uri, android.net.Uri.parse(original)))
                    markDateNormalized(uri)
                }
            }
            check(ImportLinkStore(applicationContext).recordResult(
                uri,
                (job.recipe ?: GradePresetStore.cameraRecipe(job.look)).title,
                System.currentTimeMillis(),
                (job.recipe ?: GradePresetStore.cameraRecipe(job.look)).category,
                (job.recipe ?: GradePresetStore.cameraRecipe(job.look)).direction,
                job.inputUri ?: job.originalGalleryUri, job.presetId, textEdit = job.textEdit
            ))
            RecipeCoverStore(applicationContext).first(job.presetId, uri)
            generationStore.remove(job.id)
            deleteTemporaryFiles(job)
            Log.i("MoonPerf", "import result save ${android.os.SystemClock.elapsedRealtime() - saveStartedAt}ms")
            GenerationEvents.notify(
                applicationContext,
                job.id,
                GenerationEvents.STATUS_COMPLETED,
                uri = uri,
                error = if (overwriteFellBack) "覆盖原图没成功，已另存成片，原图未改动" else null,
                inputUri = job.inputUri ?: job.originalGalleryUri
            )
        } catch (error: Exception) {
            Log.e(LOG_TAG, "Unable to save completed Moon image", error)
            localSaveFailed(job, recoverable = true, "成片已取得，但未能完成本机保存。")
        }
    }

    private fun localSaveFailed(job: PendingGeneration, recoverable: Boolean, message: String) {
        val status = generationStore.noteLocalSaveFailure(job.id, recoverable, message) ?: return
        GenerationEvents.notify(
            applicationContext, job.id,
            if (status == GenerationStatus.PAUSED) GenerationEvents.STATUS_FAILED else GenerationEvents.STATUS_WAITING,
            error = if (status == GenerationStatus.PAUSED) message else "本机暂未保存成片，将仅重试保存"
        )
    }

    private fun deleteTemporaryFiles(job: PendingGeneration) {
        File(job.sourcePath).delete()
        if (job.previewPath != job.sourcePath) File(job.previewPath).delete()
        job.resultPath?.let { File(it).delete() }
    }

    private fun foregroundInfo(message: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_moon_camera)
            .setContentTitle(MoonI18n.tr(applicationContext, "Moon 数字冲洗"))
            .setContentText(message)
            .setContentIntent(
                PendingIntent.getActivity(
                    applicationContext,
                    0,
                    Intent(applicationContext, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        val notificationId = if (inputData.getBoolean(GenerationWorkScheduler.SAVE_ONLY, false)) SAVE_NOTIFICATION_ID else NOTIFICATION_ID
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Moon 冲洗进度",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示照片冲洗与保存进度"
            setSound(null, null)
        }
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }


    private companion object {
        const val CHANNEL_ID = MoonUpgradeCompat.NOTIFICATION_CHANNEL
        const val NOTIFICATION_ID = 2201
        const val SAVE_NOTIFICATION_ID = 2202
        const val LOG_TAG = "MoonProcessing"
        const val REMOTE_SLOTS = 2
        val remoteOwner = ReentrantLock()
        val recoverLock = ReentrantLock()
    }
}
