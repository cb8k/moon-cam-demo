package io.github.mooncam.app

import android.content.Context
import android.util.Base64
import okhttp3.Call
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class EditResult(
    val jpegBytes: ByteArray,
    val actualCostUsd: Double?,
    val outputSize: String,
    val quality: PhotoQuality,
    val model: String,
    val imageInputTokens: Long?,
    val textInputTokens: Long?,
    val imageOutputTokens: Long?
)

class ImageEditException(
    message: String,
    val retryable: Boolean,
    val safeToRetryUnsent: Boolean = false
) : Exception(message)

enum class PhotoLook(val shortCode: String) {
    COLOR("CL"),
    BLACK_AND_WHITE("BW"),
    PORTRAIT("PT")
}

enum class PhotoQuality(val apiValue: String, val label: String) {
    HIGH("high", "HIGH"),
    MAX("max", "MAX")
}

class OpenAiImageEditor(private val context: Context) {
    private data class CostDetails(
        val actualCostUsd: Double?,
        val imageInputTokens: Long?,
        val textInputTokens: Long?,
        val imageOutputTokens: Long?
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(210, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val requestLock = Any()
    private val activeCalls = mutableSetOf<Call>()
    private var stopped = false

    fun enhanceBlocking(
        source: File,
        apiKey: String,
        recipe: GradeRecipe,
        quality: PhotoQuality,
        provider: ImageProvider = ImageProvider.OPENAI,
        executionPrompt: String? = null,
        workspace: String? = null,
        canSend: () -> Boolean = { true },
        expectedModel: String? = null
    ): EditResult {
        var submitStarted = false
        var upload: File? = null
        try {
            val model = requireNotNull(provider.editModel(quality))
            require(expectedModel == null || expectedModel == model) { "Captured model and quality do not match" }
            val prepared = ImageUtils.prepareForUpload(context, source, quality)
            upload = prepared.file
            if (!canSend()) throw IOException("Stopped before upload")
            val explicit = executionPrompt ?: recipe.direction
            // Do not run custom title compositing for restoration or ordinary color adjustments.
            val exactCopy = MoonExactTypography.extract(explicit)
                .takeIf { recipe.category == PresetCategory.LAYOUT }
            val normal = executionPrompt?.let(MoonPromptGuard::apply) ?: recipe.promptForDelivery()
            val result = executeEdit(
                upload = upload,
                apiKey = apiKey,
                prompt = (exactCopy?.let { MoonExactTypography.forBackground(normal, explicit, it) } ?: normal) +
                    MoonWatermark.promptNote(context, avoidBottomTitleZone = exactCopy != null),
                outputSize = prepared.outputSize,
                quality = quality,
                provider = provider,
                workspace = workspace,
                model = model,
                canSend = canSend,
                beforeSubmit = { submitStarted = true }
            )
            return if (exactCopy == null) result else result.copy(jpegBytes = MoonExactTypography.render(result.jpegBytes, exactCopy))
        } catch (error: Exception) {
            val retryable = when (error) {
                is IOException -> true
                is ApiException -> error.isRetryable()
                else -> false
            }
            val message = when (error) {
                is ApiException -> error.localizedMessageFor(provider)
                is IOException -> "连接 ${provider.displayName} 超时或中断。请确认网络和账单后再试。"
                else -> "冲洗失败：未取得可保存的图像。请查看服务商账单后再试。"
            }
            val unsent = error is IOException && !submitStarted
            throw ImageEditException(if (unsent) "请求尚未发出，可以重试。" else message, retryable, unsent)
        } finally {
            upload?.delete()
        }
    }

    internal fun cancelRequests() {
        val calls = synchronized(requestLock) {
            stopped = true
            activeCalls.toList()
        }
        calls.forEach(Call::cancel)
    }

    private inline fun <T> withCall(request: Request, canSend: () -> Boolean, beforeExecute: () -> Unit = {}, block: (Response) -> T): T {
        val call = synchronized(requestLock) {
            if (stopped || !canSend()) throw IOException("Stopped before request")
            client.newCall(request).also { activeCalls.add(it) }
        }
        try {
            beforeExecute()
            return call.execute().use { block(it) }
        } finally {
            synchronized(requestLock) { activeCalls.remove(call) }
        }
    }

    fun close() {
        cancelRequests()
        val cleanupExecutor = Executors.newSingleThreadExecutor()
        cleanupExecutor.execute {
            try {
                client.dispatcher.cancelAll()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            } finally {
                cleanupExecutor.shutdown()
            }
        }
    }

    private fun executeEdit(
        upload: File,
        apiKey: String,
        prompt: String,
        outputSize: String,
        quality: PhotoQuality,
        provider: ImageProvider,
        workspace: String?,
        model: String,
        canSend: () -> Boolean,
        beforeSubmit: () -> Unit
    ): EditResult {
        if (provider.isDomestic) return executeDomestic(upload, apiKey, prompt, outputSize, quality, provider, model, workspace, canSend, beforeSubmit)
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("quality", quality.apiValue)
            .addFormDataPart("size", if (provider == ImageProvider.OPENAI) "auto" else outputSize)
            .addFormDataPart("output_format", "jpeg")
            .addFormDataPart("output_compression", "96")
        if (provider == ImageProvider.OPENAI) bodyBuilder.addFormDataPart("complexity", "low")
        bodyBuilder.addFormDataPart(
            "image[]",
            upload.name,
            upload.asRequestBody("image/jpeg".toMediaType())
        )

        val request = Request.Builder()
            .url(requireNotNull(provider.endpoint))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(bodyBuilder.build())
            .build()

        withCall(request, canSend, beforeSubmit) { response ->
            if (!response.isSuccessful) throw apiFailure(response)
            val reply = response.body.source()
            require(!reply.request(36L * 1024 * 1024)) { "Image response too large" }
            val raw = reply.readUtf8()

            val json = JSONObject(raw)
            val encoded = json.getJSONArray("data")
                .getJSONObject(0)
                .getString("b64_json")
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()) {
                "Unexpected image format"
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192) { "Unreadable image dimensions" }
            val cost = calculateCostDetails(json, provider)
            return EditResult(
                jpegBytes = bytes,
                actualCostUsd = cost.actualCostUsd,
                outputSize = "${bounds.outWidth}x${bounds.outHeight}",
                quality = quality,
                model = if (provider == ImageProvider.OPENCODE) "opencode/${model}" else model,
                imageInputTokens = cost.imageInputTokens,
                textInputTokens = cost.textInputTokens,
                imageOutputTokens = cost.imageOutputTokens
            )
        }
    }

    private fun executeDomestic(
        upload: File, apiKey: String, prompt: String, outputSize: String, quality: PhotoQuality,
        provider: ImageProvider, model: String, workspace: String?, canSend: () -> Boolean,
        beforeSubmit: () -> Unit
    ): EditResult {
        require(upload.length() in 1..(8L * 1024 * 1024))
        val image = "data:image/jpeg;base64," + Base64.encodeToString(upload.readBytes(), Base64.NO_WRAP)
        val request = Request.Builder().url(provider.url(workspace))
            .header("Authorization", "Bearer $apiKey")
            .post(ChineseImageProtocol.body(provider, model, prompt, image, outputSize).toString()
                .toRequestBody("application/json".toMediaType()))
            .build()
        val result = withCall(request, canSend, beforeSubmit) { response ->
            if (!response.isSuccessful) throw apiFailure(response)
            val reply = response.body.source()
            require(!reply.request(36L * 1024 * 1024)) { "Image response too large" }
            val json = JSONObject(reply.readUtf8())
            if (json.optJSONObject("error") != null || json.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("error") != null)
                throw apiFailure(response.code, json)
            ChineseImageProtocol.firstResult(json)
        }
        val encoded = result.optString("b64_json").takeIf { it.isNotBlank() }
        val raw = if (encoded != null) Base64.decode(encoded.substringAfter(','), Base64.DEFAULT)
            else downloadDomesticImage(result.getString("url"), provider, canSend)
        val (jpeg, actualSize) = normalizeJpeg(raw)
        return EditResult(jpeg, null, actualSize, quality, model, null, null, null)
    }

    /** Signed result URLs are downloaded without provider credentials or redirects. */
    private fun downloadDomesticImage(value: String, provider: ImageProvider, canSend: () -> Boolean): ByteArray {
        val url = requireNotNull(value.toHttpUrlOrNull())
        require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty())
        val suffixes = when (provider) {
            ImageProvider.HUNYUAN -> listOf(".myqcloud.com", ".qcloudimg.com", ".tencentmaas.com")
            ImageProvider.BAIDU -> listOf(".bcebos.com", ".baidubce.com")
            ImageProvider.QWEN -> listOf(".aliyuncs.com")
            ImageProvider.SEEDREAM -> listOf(".volces.com", ".volcengine.com")
            else -> emptyList()
        }
        require(suffixes.any { url.host.endsWith(it) }) { "Unexpected image result host" }
        return withCall(Request.Builder().url(url).get().build(), canSend) { response ->
            if (!response.isSuccessful) throw ApiException(response.code, downloading = true)
            val source = response.body.source()
            require(!source.request(24L * 1024 * 1024))
            source.readByteArray()
        }
    }

    private fun normalizeJpeg(raw: ByteArray): Pair<ByteArray, String> {
        require(raw.size in 4..(24 * 1024 * 1024))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
        val size = "${bounds.outWidth}x${bounds.outHeight}"
        if (raw[0] == 0xff.toByte() && raw[1] == 0xd8.toByte()) return raw to size
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size))
        try {
            val output = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, output))
            return output.toByteArray() to size
        } finally { bitmap.recycle() }
    }

    private fun calculateCostDetails(response: JSONObject, provider: ImageProvider): CostDetails {
        val explicitCost = listOf("cost_usd", "total_cost", "cost")
            .firstNotNullOfOrNull { key ->
                response.optDouble(key, Double.NaN)
                    .takeIf { it.isFinite() && it >= 0.0 }
            }
        val usage = response.optJSONObject("usage")
        val inputDetails = usage?.optJSONObject("input_tokens_details")
        val outputDetails = usage?.optJSONObject("output_tokens_details")
        val imageInput = inputDetails?.optLong("image_tokens", -1)
            ?.takeIf { it >= 0 }
        val textInput = inputDetails?.optLong("text_tokens", -1)
            ?.takeIf { it >= 0 }
        val imageOutput = (
            outputDetails?.optLong("image_tokens", -1)
                ?: usage?.optLong("output_tokens", -1)
            )?.takeIf { it >= 0 }

        val imageInputRate = 8.0
        val textInputRate = if (provider == ImageProvider.OPENCODE) 8.0 else 5.0
        val imageOutputRate = 30.0
        val calculatedCost = if (
            imageInput != null || textInput != null || imageOutput != null
        ) {
            (if (provider == ImageProvider.OPENCODE) 1.0 else 0.0) +
                (imageInput ?: 0L) * imageInputRate / 1_000_000.0 +
                (textInput ?: 0L) * textInputRate / 1_000_000.0 +
                (imageOutput ?: 0L) * imageOutputRate / 1_000_000.0
        } else {
            null
        }
        return CostDetails(
            actualCostUsd = explicitCost ?: calculatedCost,
            imageInputTokens = imageInput,
            textInputTokens = textInput,
            imageOutputTokens = imageOutput
        )
    }

    private fun apiFailure(response: Response): ApiException {
        val json = runCatching { JSONObject(response.peekBody(8_192).string()) }.getOrNull()
        return apiFailure(response.code, json)
    }

    private fun apiFailure(status: Int, json: JSONObject?): ApiException {
        val error = json?.optJSONObject("error")
            ?: json?.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("error") ?: json
        return ApiException(status, error?.optString("code").orEmpty().ifBlank { error?.optString("type").orEmpty() },
            error?.optString("param").orEmpty())
    }

    private class ApiException(val statusCode: Int, val code: String = "", val parameter: String = "",
        val downloading: Boolean = false) : Exception() {
        fun localizedMessageFor(provider: ImageProvider): String =
            "${provider.displayName}：${GenerationFailureDetails.describe(statusCode, code, parameter, downloading)}"

        fun isRetryable(): Boolean = statusCode == 408 ||
            statusCode == 409 ||
            statusCode == 425 ||
            statusCode == 429 ||
            statusCode in 500..599
    }

}
