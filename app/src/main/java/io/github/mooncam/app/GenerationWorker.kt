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
                    try { processQueuedJob(job) }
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

    private fun saveReadyResult(job: PendingGeneration) {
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
            .setContentTitle("Moon 数字冲洗")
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
    }
}
