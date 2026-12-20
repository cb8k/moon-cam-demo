package io.github.mooncam.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

/**
 * App 内更新：查 moon.oblivia.cc 的版本清单 → 下载对应渠道 APK（断点续传、
 * 进度、sha256 + 包名 + 签名三重校验）→ 调系统安装器覆盖安装。
 *
 * 安全口径：
 * - 清单只从 https://moon.oblivia.cc 拉（域名锁定，usesCleartextTraffic=false）；
 * - APK 地址只接受 https 且 host 在白名单（moon.oblivia.cc / github.com /
 *   objects.githubusercontent.com，后两者是开源版 GitHub Release 资产）；
 * - 下载完先验 sha256 与清单一致，再验包名与当前 App 相同、签名证书与
 *   当前 App 相同，任一不符直接删包不拉起安装（防中间人换包）；
 * - 渠道按包名分：商业版下商业包、开源版下开源包，互不串。
 */
internal object MoonAppUpdate {
    private const val MANIFEST_URL = "https://moon.oblivia.cc/v1/app/version"
    private const val COMMERCIAL_PACKAGE = "io.github.noisystyle.nxtcam.cn.paralleltest"
    private val ALLOWED_HOSTS = setOf("moon.oblivia.cc", "github.com", "objects.githubusercontent.com")
    private const val PREFS = "moon_app_update"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_DISMISSED = "dismissed_version_code"
    private const val KEY_CACHED = "cached_manifest"
    private const val KEY_LAST_ATTEMPT = "last_attempt_ms"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    // 检查与下载分开排队：下载再久，手动检查也不会卡在它后面无反馈。
    private val checkExecutor = Executors.newSingleThreadExecutor()
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val checking = AtomicBoolean(false)
    @Volatile private var downloading = false
    // 单线程一条、多线程四条连接都登记在这里，取消时全部断开。
    private val downloadCalls = CopyOnWriteArrayList<okhttp3.Call>()
    @Volatile private var downloadCanceled = false

    // 分段并行下载：跨境直连单连接常被限速，四条 Range 连接并行能快数倍。
    private const val PARALLEL_SEGMENTS = 4
    private const val PARALLEL_MIN_BYTES = 4L * 1024 * 1024

    data class Release(
        val versionCode: Long,
        val versionName: String,
        val notes: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
        val force: Boolean,
    )

    sealed interface CheckResult {
        data class Available(val release: Release) : CheckResult
        data object Latest : CheckResult
        data class Failed(val reason: String) : CheckResult
    }

    private fun channel(c: Context): String =
        if (c.packageName == COMMERCIAL_PACKAGE) "commercial" else "open"

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Blocking; call off the main thread. */
    fun check(c: Context): CheckResult {
        val request = Request.Builder().url(MANIFEST_URL)
            .header("User-Agent", "Moon-Cam/${MoonAbout.versionName(c)}")
            .build()
        return runCatching {
            client().newCall(request).execute().use { response ->
                val finalUrl = response.request.url
                if (finalUrl.scheme != "https" || finalUrl.host != "moon.oblivia.cc") {
                    return CheckResult.Failed("版本清单地址被重定向到未授权域名")
                }
                if (!response.isSuccessful) return CheckResult.Failed("服务器返回 ${response.code}")
                val body = response.body?.string().orEmpty()
                val release = parse(c, body)
                    ?: return CheckResult.Failed("版本清单读不懂")
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_CACHED, body)
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .apply()
                if (release.versionCode > MoonAbout.versionCode(c)) {
                    CheckResult.Available(release)
                } else {
                    CheckResult.Latest
                }
            }
        }.getOrElse { CheckResult.Failed(it.message ?: "网络不可用") }
    }

    private fun parse(c: Context, body: String): Release? = runCatching {
        val root = JSONObject(body)
        val ch = root.optJSONObject(channel(c)) ?: root
        val url = ch.optString("url").trim()
        val uri = Uri.parse(url)
        require(uri.scheme == "https" && uri.host in ALLOWED_HOSTS) { "下载地址不合规" }
        Release(
            versionCode = ch.optLong("versionCode", 0),
            versionName = ch.optString("versionName").trim(),
            notes = ch.optString("notes").trim(),
            url = url,
            sha256 = ch.optString("sha256").trim().lowercase(),
            sizeBytes = ch.optLong("sizeBytes", 0),
            force = ch.optBoolean("force", false),
        ).takeIf {
            it.versionCode > 0 && it.versionName.isNotBlank() &&
                it.sha256.matches(Regex("[0-9a-f]{64}"))
        }
    }.getOrNull()

    /** 上次查到的新版（给设置行红点/文案用，不发网络）。 */
    fun cachedAvailable(c: Context): Release? {
        val body = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CACHED, null) ?: return null
        val release = parse(c, body) ?: return null
        return release.takeIf { it.versionCode > MoonAbout.versionCode(c) }
    }

    /**
     * 启动自动检查：24 小时最多一次，静默；有新版且没被用户对该版本点过
     * 「稍后」才弹窗，强制更新无视稍后记录。失败不打扰。
     */
    fun autoCheck(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK, 0)
        val forceCached = cachedAvailable(activity)?.force == true
        if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS && !forceCached) return
        // 上次检查失败（多半离线）时 1 小时内不再重试，避免每次冷启动都发请求；
        // 强制更新的缓存不受此限。手动检查不受影响。
        val lastAttempt = prefs.getLong(KEY_LAST_ATTEMPT, 0)
        if (!forceCached && System.currentTimeMillis() - lastAttempt < 60L * 60 * 1000 &&
            lastAttempt > last
        ) return
        prefs.edit().putLong(KEY_LAST_ATTEMPT, System.currentTimeMillis()).apply()
        if (!checking.compareAndSet(false, true)) return
        checkExecutor.execute {
            try { autoCheckBlocking(activity, prefs) } finally { checking.set(false) }
        }
    }

    private fun autoCheckBlocking(activity: Activity, prefs: android.content.SharedPreferences) {
        val result = check(activity)
        if (result is CheckResult.Available) {
            val dismissed = prefs.getLong(KEY_DISMISSED, 0)
            if (result.release.force || dismissed != result.release.versionCode) {
                activity.runOnUiThread {
                    if (!activity.isDestroyed && !activity.isFinishing) {
                        showUpdateDialog(activity, result.release)
                    }
                }
            }
        }
    }

    /** 设置页「检查更新」手动入口：全程有反馈。 */
    fun checkManually(activity: Activity, onStatus: (String) -> Unit) {
        if (!checking.compareAndSet(false, true)) {
            onStatus("正在检查…")
            return
        }
        onStatus("正在检查…")
        checkExecutor.execute {
            val result = try { check(activity) } finally { checking.set(false) }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when (result) {
                    is CheckResult.Latest ->
                        onStatus("已是最新版本 ${MoonAbout.versionName(activity)}")
                    is CheckResult.Failed ->
                        onStatus("检查失败：${result.reason}，点按重试")
                    is CheckResult.Available -> {
                        onStatus("有新版本 ${result.release.versionName}，点按更新")
                        showUpdateDialog(activity, result.release)
                    }
                }
            }
        }
    }

    fun showUpdateDialog(activity: Activity, release: Release) {
        val sizeText = if (release.sizeBytes > 0) {
            " · 约 ${"%.1f".format(release.sizeBytes / 1048576.0)} MB"
        } else ""
        val message = buildString {
            append("当前 ${MoonAbout.versionName(activity)} → 新版 ${release.versionName}$sizeText")
            if (release.notes.isNotBlank()) append("\n\n").append(release.notes)
            append("\n\n下载后校验完整性，再调系统安装器覆盖安装，原片与设置都保留。")
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle("Moon-Cam ${release.versionName} 可更新")
            .setMessage(message)
            .setCancelable(!release.force)
            .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(activity, release) }
        if (!release.force) {
            val dismissLater = {
                activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_DISMISSED, release.versionCode).apply()
            }
            builder.setNegativeButton("稍后") { _, _ -> dismissLater() }
            // 返回键/点外面关掉也算「稍后」，否则下次自动检查又弹同一版。
            builder.setOnCancelListener { dismissLater() }
        }
        builder.show()
    }

    private fun apkFile(c: Context, release: Release): File {
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        return File(dir, "moon-cam-${release.versionCode}.apk")
    }

    private fun downloadAndInstall(activity: Activity, release: Release) {
        if (downloading) {
            Toast.makeText(activity, "正在下载更新…", Toast.LENGTH_SHORT).show()
            return
        }
        downloading = true
        downloadCanceled = false
        downloadCalls.clear()
        val progress = AlertDialog.Builder(activity)
            .setTitle("正在下载 Moon-Cam ${release.versionName}")
            .setMessage("准备中…")
            .setCancelable(false)
            .setNegativeButton("后台下载") { dialog, _ -> dialog.dismiss() }
            .setPositiveButton("取消下载") { _, _ ->
                downloadCanceled = true
                downloadCalls.forEach { it.cancel() }
            }
            .create()
        progress.show()
        downloadExecutor.execute {
            var speedStartAt = 0L
            var speedStartDone = -1L
            val error = runCatching { download(activity, release) { done, total ->
                val now = System.currentTimeMillis()
                if (speedStartDone < 0) { speedStartDone = done; speedStartAt = now }
                val elapsedSec = (now - speedStartAt) / 1000.0
                val speedBps = if (elapsedSec >= 1.0 && done > speedStartDone) {
                    (done - speedStartDone) / elapsedSec
                } else 0.0
                activity.runOnUiThread {
                    if (progress.isShowing) {
                        val pct = if (total > 0) (done * 100 / total) else 0
                        val speedText = if (speedBps > 0) {
                            val etaSec = if (total > done) ((total - done) / speedBps).toLong() else 0
                            " · ${"%.1f".format(speedBps / 1048576.0)} MB/s" +
                                (if (etaSec > 0) " · 约剩 $etaSec 秒" else "")
                        } else ""
                        progress.setMessage(
                            "已下载 ${"%.1f".format(done / 1048576.0)} MB" +
                                (if (total > 0) " / ${"%.1f".format(total / 1048576.0)} MB（$pct%）" else "") +
                                speedText
                        )
                    }
                }
            } }.exceptionOrNull()
            downloading = false
            activity.runOnUiThread {
                if (progress.isShowing) progress.dismiss()
                if (activity.isDestroyed) return@runOnUiThread
                if (downloadCanceled) {
                    Toast.makeText(activity, "已取消下载，已下载部分保留，下次更新可续传", Toast.LENGTH_LONG).show()
                } else if (error != null) {
                    val apk = apkFile(activity, release)
                    val part = File(apk.parentFile, apk.name + ".part")
                    val hasSegments = (0 until PARALLEL_SEGMENTS).any {
                        File(apk.parentFile, "${apk.name}.seg$it").let { f -> f.isFile && f.length() > 0 }
                    }
                    val resumeNote = if ((part.isFile && part.length() > 0) || hasSegments) {
                        "已下载部分保留，点重试会断点续传。"
                    } else {
                        "没有可续传的部分，点重试会重新下载。"
                    }
                    AlertDialog.Builder(activity)
                        .setTitle("更新下载失败")
                        .setMessage("${error.message ?: "网络中断"}\n\n$resumeNote")
                        .setPositiveButton("重试") { _, _ -> downloadAndInstall(activity, release) }
                        .setNegativeButton("取消", null)
                        .show()
                } else {
                    install(activity, release)
                }
            }
        }
    }

    /** Blocking download with resume + integrity checks. Throws on failure. */
    private fun download(c: Context, release: Release, restarted: Boolean = false,
                         onProgress: (Long, Long) -> Unit) {
        val target = apkFile(c, release)
        val part = File(target.parentFile, target.name + ".part")
        // 已下好且校验过的包直接复用。
        if (target.isFile && sha256Of(target) == release.sha256) {
            onProgress(target.length(), target.length())
            verifyPackage(c, target)
            return
        }
        // 上次下完没来得及改名：整包已在 .part 且校验对得上，直接用。
        if (release.sizeBytes > 0 && part.isFile && part.length() == release.sizeBytes &&
            sha256Of(part) == release.sha256
        ) {
            if (target.exists()) target.delete()
            check(part.renameTo(target)) { "保存更新包失败" }
            verifyPackage(c, target)
            return
        }
        // 包大小已知且够大：四段并行下载；服务器不支持 Range 时回落单线程。
        if (release.sizeBytes >= PARALLEL_MIN_BYTES) {
            try {
                downloadParallel(c, release, target, part, onProgress)
                return
            } catch (e: RangeUnsupportedException) {
                // 分段文件已在 downloadParallel 内清理，继续走下面的单线程路径。
            }
        }
        var existing = if (part.isFile) part.length() else 0L
        if (release.sizeBytes > 0 && existing > release.sizeBytes) {
            part.delete(); existing = 0
        }
        val request = Request.Builder().url(release.url)
            .header("User-Agent", "Moon-Cam/${MoonAbout.versionName(c)}")
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .build()
        check(!downloadCanceled) { "已取消下载" }
        val call = client().newCall(request)
        downloadCalls += call
        call.execute().use { response ->
            val finalUrl = response.request.url
            require(finalUrl.scheme == "https" && finalUrl.host in ALLOWED_HOSTS) {
                "下载地址被重定向到未授权域名"
            }
            if (response.code == 416 && existing > 0) {
                // 断点已下满（上次下完没来得及改名）或服务端不认这个 Range：
                // 校验对得上就直接用，对不上删掉从头下，绝不原地重试死循环。
                if (part.isFile && sha256Of(part) == release.sha256) {
                    if (target.exists()) target.delete()
                    check(part.renameTo(target)) { "保存更新包失败" }
                    verifyPackage(c, target)
                    return
                }
                part.delete()
                check(!restarted) { "服务器返回 416" }
                download(c, release, restarted = true, onProgress = onProgress)
                return
            }
            require(response.isSuccessful) { "服务器返回 ${response.code}" }
            val body = response.body ?: error("下载内容为空")
            // 服务器不支持断点（回 200 而非 206）时从头下。
            val append = existing > 0 && response.code == 206
            if (!append) existing = 0
            val total = when {
                release.sizeBytes > 0 -> release.sizeBytes
                body.contentLength() > 0 -> existing + body.contentLength()
                else -> -1L
            }
            var done = existing
            body.byteStream().use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        check(!downloadCanceled) { "已取消下载" }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        }
        require(sha256Of(part) == release.sha256) {
            part.delete()
            "下载包校验不通过，已删除，请重试"
        }
        if (target.exists()) target.delete()
        check(part.renameTo(target)) { "保存更新包失败" }
        verifyPackage(c, target)
    }


    private class RangeUnsupportedException : Exception()

    /**
     * 四段并行下载：每段一个 .segN 文件（长度即该段断点，天然可续传），
     * 全部下完按序合并成 .part 再走同一套 sha256 + 包名 + 签名校验。
     * 旧版单线程留下的 .part 前缀会先切分进各段，不浪费已下载部分。
     */
    private fun downloadParallel(c: Context, release: Release, target: File, part: File,
                                 onProgress: (Long, Long) -> Unit) {
        val total = release.sizeBytes
        val segSize = (total + PARALLEL_SEGMENTS - 1) / PARALLEL_SEGMENTS
        val ranges = (0 until PARALLEL_SEGMENTS).map { i ->
            val start = i * segSize
            start to minOf(total, start + segSize) - 1
        }.filter { it.first <= it.second }
        val segFiles = ranges.indices.map { File(target.parentFile, "${target.name}.seg$it") }

        // 旧 .part 前缀切分播种到各段（仅当还没有分段文件时）。
        if (part.isFile && part.length() in 1 until total &&
            segFiles.none { it.isFile && it.length() > 0 }
        ) {
            val prefixLen = part.length()
            RandomAccessFile(part, "r").use { raf ->
                val buf = ByteArray(64 * 1024)
                ranges.forEachIndexed { i, (start, end) ->
                    val sliceEnd = minOf(end + 1, prefixLen)
                    if (sliceEnd > start) {
                        raf.seek(start)
                        FileOutputStream(segFiles[i]).use { out ->
                            var left = sliceEnd - start
                            while (left > 0) {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) break
                                out.write(buf, 0, n); left -= n
                            }
                        }
                    }
                }
            }
            part.delete()
        }
        // 段文件超长（清单换了包等）直接删段重下该段。
        segFiles.forEachIndexed { i, f ->
            val segLen = ranges[i].second - ranges[i].first + 1
            if (f.isFile && f.length() > segLen) f.delete()
        }

        val doneTotal = AtomicLong(segFiles.sumOf { if (it.isFile) it.length() else 0L })
        val lastReportAt = AtomicLong(0)
        fun report(force: Boolean = false) {
            val now = System.currentTimeMillis()
            val last = lastReportAt.get()
            if (force || now - last >= 200) {
                if (lastReportAt.compareAndSet(last, now) || force) {
                    onProgress(doneTotal.get(), total)
                }
            }
        }
        report(force = true)

        val sharedClient = client()
        val pool = Executors.newFixedThreadPool(ranges.size)
        try {
            val futures = ranges.mapIndexed { i, (start, end) ->
                pool.submit(Callable {
                    downloadSegment(c, release, sharedClient, segFiles[i], start, end) { n ->
                        doneTotal.addAndGet(n); report()
                    }
                })
            }
            var firstError: Throwable? = null
            futures.forEach { f ->
                try { f.get() } catch (e: Exception) {
                    if (firstError == null) firstError = e.cause ?: e
                }
            }
            firstError?.let { throw it }
        } catch (e: RangeUnsupportedException) {
            segFiles.forEach { it.delete() }
            throw e
        } finally {
            pool.shutdownNow()
        }
        check(!downloadCanceled) { "已取消下载" }
        report(force = true)

        // 按序合并，合并后与单线程同一套校验。
        FileOutputStream(part).use { out ->
            val buf = ByteArray(64 * 1024)
            segFiles.forEach { seg ->
                FileInputStream(seg).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }
        require(part.length() == total && sha256Of(part) == release.sha256) {
            part.delete(); segFiles.forEach { it.delete() }
            "下载包校验不通过，已删除，请重试"
        }
        segFiles.forEach { it.delete() }
        if (target.exists()) target.delete()
        check(part.renameTo(target)) { "保存更新包失败" }
        verifyPackage(c, target)
    }

    /** 下一段 [start, end]，段文件已有长度即断点；网络抖动自动续传重试两次。 */
    private fun downloadSegment(c: Context, release: Release, http: OkHttpClient,
                                segFile: File, start: Long, end: Long,
                                onBytes: (Long) -> Unit) {
        val segLen = end - start + 1
        var attempt = 0
        while (true) {
            check(!downloadCanceled) { "已取消下载" }
            val have = if (segFile.isFile) segFile.length() else 0L
            if (have >= segLen) return
            try {
                val request = Request.Builder().url(release.url)
                    .header("User-Agent", "Moon-Cam/${MoonAbout.versionName(c)}")
                    .header("Range", "bytes=${start + have}-$end")
                    .build()
                val call = http.newCall(request)
                downloadCalls += call
                call.execute().use { response ->
                    val finalUrl = response.request.url
                    require(finalUrl.scheme == "https" && finalUrl.host in ALLOWED_HOSTS) {
                        "下载地址被重定向到未授权域名"
                    }
                    // 服务器不认 Range（回 200 全量）：并行无从下手，回落单线程。
                    if (response.code == 200) throw RangeUnsupportedException()
                    require(response.code == 206) { "服务器返回 ${response.code}" }
                    val body = response.body ?: error("下载内容为空")
                    var written = have
                    body.byteStream().use { input ->
                        FileOutputStream(segFile, true).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (written < segLen) {
                                check(!downloadCanceled) { "已取消下载" }
                                val n = input.read(buf, 0,
                                    minOf(buf.size.toLong(), segLen - written).toInt())
                                if (n < 0) break
                                out.write(buf, 0, n)
                                written += n
                                onBytes(n.toLong())
                            }
                        }
                    }
                    if (written < segLen) throw IOException("连接提前结束")
                }
                return
            } catch (e: RangeUnsupportedException) {
                throw e
            } catch (e: Exception) {
                if (downloadCanceled) throw e
                if (++attempt > 2) throw e
                Thread.sleep(800L * attempt)
            }
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = raf.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 包名 + 签名必须与当前 App 一致，否则删包报错，绝不拉起安装。 */
    private fun verifyPackage(c: Context, apk: File) {
        val pm = c.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: run { apk.delete(); error("更新包无法解析，已删除") }
        if (archive.packageName != c.packageName) {
            apk.delete(); error("更新包与当前 App 不匹配，已删除")
        }
        fun signerDigests(info: android.content.pm.PackageInfo): Set<String> {
            val signers = info.signingInfo?.apkContentsSigners ?: return emptySet()
            return signers.map {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
                    .joinToString("") { b -> "%02x".format(b) }
            }.toSet()
        }
        val current = pm.getPackageInfo(c.packageName, flags)
        val a = signerDigests(archive); val b = signerDigests(current)
        if (a.isEmpty() || a != b) {
            apk.delete(); error("更新包签名与当前 App 不一致，已删除")
        }
    }

    private fun install(activity: Activity, release: Release) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(activity)
                .setTitle("需要允许安装更新")
                .setMessage("系统需要你允许 Moon-Cam 安装应用，才能在 App 内更新。点「去设置」打开「允许安装未知应用」，回来再点检查更新即可，更新包已下载好不用重下。")
                .setPositiveButton("去设置") { _, _ ->
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}"),
                            )
                        )
                    }.onFailure {
                        Toast.makeText(activity,
                            "打不开系统设置页，去系统设置里搜「安装未知应用」给 Moon-Cam 开启",
                            Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val apk = apkFile(activity, release)
        runCatching {
            val uri = FileProvider.getUriForFile(
                activity, "${activity.packageName}.agent.share", apk,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        }.onFailure {
            Toast.makeText(activity, "没能拉起系统安装器，请重试", Toast.LENGTH_LONG).show()
        }
    }
}
