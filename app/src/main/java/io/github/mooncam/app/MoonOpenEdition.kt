package io.github.mooncam.app

import android.app.Activity
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Open-edition replacements for the commercial modules (official cloud
 * developing, accounts, credits, payments). The open build is bring-your-
 * own-API-key only: no account system, no credits, no purchase entry.
 * These stubs keep the shared UI code compiling while every commercial
 * path stays permanently disabled (MoonCloud.enabled() is always false,
 * so cloud enqueue / points UI never activates). The only live network
 * calls here are the public, unauthenticated endpoints the open build
 * already used (prompt pack / telemetry / content report / prompt
 * translation), which carry no credentials.
 */

object MoonSubmitPolicy {
    const val SUBMIT_BUDGET_MS = 90_000L
    val ENDPOINTS = listOf("https://moon.oblivia.cc")
    fun baseUrl(): String = ENDPOINTS.first()

    data class Step(val route: String, val chunkSize: Int?)
    val LADDER = listOf(
        Step("raw-h2", null), Step("raw-h1", null),
        Step("chunked-h2-64k", 64 * 1024), Step("chunked-h1-64k", 64 * 1024),
        Step("chunked-h2-32k", 32 * 1024)
    )
    fun orderedSteps(lastSuccessRoute: String?): List<Step> {
        val hit = LADDER.firstOrNull { it.route == lastSuccessRoute } ?: return LADDER
        return listOf(hit) + LADDER.filter { it != hit }
    }
    fun protocolOf(route: String) = if (route.contains("h2")) "h2" else "h1"
    fun budgetExceeded(startMs: Long, nowMs: Long, budgetMs: Long = SUBMIT_BUDGET_MS) =
        nowMs - startMs >= budgetMs
    fun remainingMs(startMs: Long, nowMs: Long, budgetMs: Long = SUBMIT_BUDGET_MS) =
        (budgetMs - (nowMs - startMs)).coerceAtLeast(0)

    data class UploadSession(val uploadId: String, val sha256: String, val totalSize: Int,
        val chunkSize: Int, val idempotencyKey: String, val createdMs: Long) {
        fun encode() = listOf(uploadId, sha256, totalSize, chunkSize, idempotencyKey, createdMs)
            .joinToString("|")
        fun matches(sha: String, total: Int, key: String) =
            sha256 == sha && totalSize == total && idempotencyKey == key
    }
    fun decodeSession(raw: String?): UploadSession? {
        val p = raw?.split("|") ?: return null
        if (p.size != 6) return null
        return runCatching { UploadSession(p[0], p[1], p[2].toInt(), p[3].toInt(), p[4], p[5].toLong()) }
            .getOrNull()?.takeIf { it.uploadId.isNotBlank() && it.chunkSize > 0 }
    }
    fun missingChunks(chunks: Int, received: Collection<Int>) =
        (0 until chunks).filter { it !in received.toSet() }
    fun shouldRecreateSession(statusCode: Int) = statusCode == 404 || statusCode == 410
    const val FALLBACK_LONG_EDGE = 1280
    const val FALLBACK_TARGET_BYTES = 250_000
}

object MoonCloud {
    val BASE_URL: String get() = MoonSubmitPolicy.baseUrl()

    data class CloudModel(val id: String, val label: String, val resolutions: List<String>, val points: Map<String, Int>)

    // Labels only, for rendering legacy job history; never selectable.
    val MODELS = listOf(
        CloudModel("nano-banana-2-lite", "快速冲洗", listOf("1K"), mapOf("1K" to 1)),
        CloudModel("nano-banana-2.1", "精修冲洗", listOf("1K", "2K", "4K"), mapOf("1K" to 1, "2K" to 2, "4K" to 3)),
        CloudModel("grok-4.7", "备用冲洗", listOf("1K", "2K"), mapOf("1K" to 2, "2K" to 2))
    )

    class AuthExpiredException(message: String) : IOException(message)

    data class CloudResult(val jpegBytes: ByteArray, val pointsCharged: Int)

    sealed interface RefetchResult {
        data class Done(val jpegBytes: ByteArray, val pointsCharged: Int) : RefetchResult
        data class Failed(val pointsRefunded: Int) : RefetchResult
        data class Pending(val status: String) : RefetchResult
        data object Expired : RefetchResult
    }

    /** Official cloud developing does not exist in the open edition. */
    fun enabled(context: Context): Boolean = false
    fun setEnabled(context: Context, value: Boolean) { /* no-op */ }
    fun model(context: Context): CloudModel = MODELS[0]
    fun resolution(context: Context): String = "1K"
    fun select(context: Context, model: CloudModel, resolution: String) { /* no-op */ }
    fun pointsFor(context: Context): Int = 0
    fun pointsFor(modelId: String?, resolution: String?): Int =
        MODELS.firstOrNull { it.id == modelId }?.points?.get(resolution) ?: 1
    fun modelLabel(modelId: String?): String =
        MODELS.firstOrNull { it.id == modelId }?.label ?: "官方冲洗"
    fun etaText(modelId: String?): String = ""
    fun cachedPoints(context: Context): Int? = null
    fun clearCachedPoints(context: Context) { /* no-op */ }
    fun cachePoints(context: Context, points: Int) { /* no-op */ }
    fun deviceToken(context: Context): String? = null
    fun introSeen(context: Context): Boolean = true
    fun markIntroSeen(context: Context) { /* no-op */ }
    fun reregister(context: Context): Int = throw IOException("开源版没有官方冲洗账号。")
    fun fetchBalance(context: Context): Int = throw IOException("开源版没有点数余额。")
    fun develop(
        context: Context, source: File, prompt: String, modelId: String,
        resolution: String, quality: PhotoQuality, idempotencyKey: String,
        canSend: () -> Boolean = { true }, onJobSubmitted: (String) -> Unit = {},
        presetId: String? = null
    ): CloudResult = throw IOException("开源版请使用自己的 API 密钥冲洗。")
    fun fetchJobResult(context: Context, jobId: String, modelId: String?, resolution: String?): RefetchResult =
        RefetchResult.Expired
}

object MoonAccount {
    data class Order(val id: String, val points: Int, val amountYuan: String, val status: String,
                     val createdAt: Long = 0L, val paidAt: Long = 0L)
    data class Album(val id: String, val title: String, val photos: Int, val url: String)

    fun email(context: Context): String? = null
    fun isLoggedIn(context: Context): Boolean = false
    fun emailVerified(context: Context): Boolean = false
    fun autoConfirmOwner(context: Context): Boolean? = null
    fun token(context: Context): String? = null
    fun logout(context: Context) { /* no-op */ }
    fun register(context: Context, email: String, password: String): String =
        throw IOException("开源版没有账号系统。")
    fun login(context: Context, email: String, password: String): Int =
        throw IOException("开源版没有账号系统。")
    fun fetchBalance(context: Context): Int = throw IOException("开源版没有点数余额。")
    fun uploadPrompts(context: Context, packJson: String) { /* no-op */ }
    fun downloadPrompts(context: Context): String? = null
    fun sendVerifyCode(context: Context): String = throw IOException("开源版没有账号系统。")
    fun verifyEmail(context: Context, code: String): String = throw IOException("开源版没有账号系统。")
    fun sendResetCode(email: String): String = throw IOException("开源版没有账号系统。")
    fun resetPassword(email: String, code: String, newPassword: String): String =
        throw IOException("开源版没有账号系统。")
    fun deleteAccount(context: Context, password: String) { /* no account to delete */ }
    fun orders(context: Context): List<Order> = emptyList()
    fun createOrder(context: Context, points: Int): Order = throw IOException("开源版没有购买入口。")
    fun orderStatus(context: Context, orderId: String): Order = throw IOException("开源版没有订单。")
    fun albums(context: Context): List<Album> = emptyList()
    fun createAlbum(context: Context, title: String): Album = throw IOException("开源版没有云相册。")
    fun uploadAlbumPhoto(context: Context, albumId: String, bytes: ByteArray): String =
        throw IOException("开源版没有云相册。")

    /** Report AI content: public endpoint, works without an account. */
    @Throws(IOException::class)
    fun reportContent(context: Context, reason: String, detail: String, jobId: String?, recipeTitle: String?) {
        val conn = try {
            (URL(MoonCloud.BASE_URL + "/v1/reports").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                outputStream.use {
                    it.write(JSONObject()
                        .put("reason", reason).put("detail", detail)
                        .put("job_id", jobId ?: "").put("recipe_title", recipeTitle ?: "")
                        .toString().toByteArray())
                }
            }
        } catch (error: IOException) { throw IOException("连不上服务器，检查网络后再试。") }
        if (conn.responseCode != 201) throw IOException("没提交成功（${conn.responseCode}）。")
    }
}

object MoonPlayBilling {
    val PRODUCTS = emptyList<Pair<String, Int>>()
    @Volatile var cachedPrices: Map<Int, String>? = null
    fun queryPrices(c: Context, done: (Map<Int, String>) -> Unit) { done(emptyMap()) }
    fun buy(activity: Activity, points: Int) { /* no purchase entry in open edition */ }
}

object MoonAutoConfirm {
    fun enabled(context: Context): Boolean = false
    fun setEnabled(context: Context, value: Boolean) { /* no-op */ }
    fun hasSecret(context: Context): Boolean = false
    fun listenerGranted(context: Context): Boolean = false
    fun generateAndBind(context: Context): String = throw IOException("开源版没有自动确认。")
    fun reportAmount(context: Context, amountCents: Int) { /* no-op */ }
    fun parseAmountCents(text: String): Int? = null
}

object MoonPromptSync {
    data class SyncResult(val localCount: Int, val mergedCount: Int, val addedFromAccount: Int)
    fun onAccountChanged(context: Context) { /* no-op */ }
    fun statusText(context: Context): String = ""
    fun scheduleSync(context: Context) { /* local only in open edition */ }
    fun syncNow(context: Context) { /* no-op */ }
    fun syncBlocking(context: Context): SyncResult = SyncResult(0, 0, 0)
}

object MoonCloudLedger {
    data class Entry(
        val atMillis: Long, val modelLabel: String, val resolution: String,
        val delta: Int, val status: String
    )
    fun record(context: Context, modelId: String?, resolution: String?, delta: Int, status: String,
               jobId: String? = null) { /* no credits ledger in open edition */ }
    fun entries(context: Context): List<Entry> = emptyList()
}
