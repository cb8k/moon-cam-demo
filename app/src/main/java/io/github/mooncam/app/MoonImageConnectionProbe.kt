package io.github.mooncam.app

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

/** Read-only, fixed-provider routes only. Never sends an image or prompt. Qwen uses its configured workspace host. */
internal object MoonImageConnectionProbe {
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    }

    private fun url(provider: ImageProvider, model: String, workspace: String?): String? = when (provider) {
        ImageProvider.OPENAI -> "https://api.openai.com/v1/models"
        ImageProvider.OPENCODE -> "https://opencode.ai/console/api/v1/models"
        ImageProvider.SEEDREAM -> "https://ark.cn-beijing.volces.com/api/v3/models"
        ImageProvider.QWEN -> workspace?.takeIf(ImageProvider.Companion::validWorkspaceId)?.let {
            "https://$it.cn-beijing.maas.aliyuncs.com/api/v1/models".toHttpUrl().newBuilder()
                .addQueryParameter("model", model).addQueryParameter("page_size", "1").build().toString()
        }
        ImageProvider.HUNYUAN -> "https://tokenhub.tencentmaas.com/v1/models"
        ImageProvider.BAIDU -> "https://qianfan.baidubce.com/v2/models"
        else -> null
    }

    fun supports(provider: ImageProvider) = provider.canEdit

    fun run(config: MoonApiRequest): MoonApiSignal = run(config, client)

    internal fun run(config: MoonApiRequest, calls: Call.Factory): MoonApiSignal {
        val url = url(config.ticket.provider, config.ticket.model, config.workspace) ?: return MoonApiSignal.NO_FREE_PROBE
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${config.secret.forUse()}")
            .header("Accept", "application/json")
            .get().build()
        return try {
            calls.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use MoonApiProbeSignals.http(response.code)
                val body = response.body.source()
                if (body.request(MAX_BODY + 1)) return@use MoonApiSignal.MALFORMED_RESPONSE
                parse(response.code, body.readUtf8(), config.ticket.provider, config.ticket.model)
            }
        } catch (_: InterruptedIOException) { MoonApiSignal.TIMEOUT }
        catch (_: IOException) { MoonApiSignal.NETWORK_UNAVAILABLE }
    }

    internal fun parse(status: Int, json: String, provider: ImageProvider, model: String): MoonApiSignal {
        if (status !in 200..299) return MoonApiProbeSignals.http(status)
        return try {
            val response = JSONObject(json)
            val ids: Set<String> = when (provider) {
                ImageProvider.OPENCODE -> {
                    // The mandatory-auth Console list, not the public inference catalog.
                    require(response.length() != 0)
                    val ids = linkedSetOf<String>()
                    response.keys().forEach { key ->
                        val entry = response.getJSONObject(key)
                        require(entry.getString("id") == key)
                        val models = entry.getJSONObject("models")
                        if (key == "opencode") models.keys().forEach(ids::add)
                    }
                    ids
                }
                ImageProvider.QWEN -> {
                    if (!response.getBoolean("success")) return MoonApiSignal.PROVIDER_ERROR
                    val items = response.getJSONObject("output").getJSONArray("models")
                    (0 until items.length()).map { items.getJSONObject(it).getString("model") }.toSet()
                }
                else -> {
                    val items = response.getJSONArray("data")
                    if (provider != ImageProvider.SEEDREAM) require(response.optString("object") == "list")
                    (0 until items.length()).map { items.getJSONObject(it).getString("id") }.toSet()
                }
            }
            // Catalog presence is not inference permission. Ark list may be paginated; Tencent's list
            // may omit non-language models. In both cases absence is merely auth/connection evidence.
            val available = ids.takeUnless { provider == ImageProvider.SEEDREAM || provider == ImageProvider.HUNYUAN }
            MoonApiProbeSignals.http(status, semanticAuthSuccess = true, listedModels = available, requestedModel = model)
        } catch (_: Exception) { MoonApiSignal.MALFORMED_RESPONSE }
    }

    private const val MAX_BODY = 512 * 1024L
}
