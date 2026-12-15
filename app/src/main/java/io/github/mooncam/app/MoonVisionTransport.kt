package io.github.mooncam.app

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Text-only reading through the Beijing workspace's official Qwen-VL Chat Completions API. */
internal object MoonVisionTransport {
    fun qwenCall(key: String, workspace: String?, jpeg: ByteArray, instruction: String, input: String,
                 tokenLimit: Int, needsJson: Boolean, factory: Call.Factory): Call =
        factory.newCall(qwenRequest(key, workspace, jpeg, instruction, input, tokenLimit, needsJson))

    fun qwenRequest(key: String, workspace: String?, jpeg: ByteArray, instruction: String, input: String,
                    tokenLimit: Int, needsJson: Boolean): Request {
        require(!workspace.isNullOrEmpty() && ImageProvider.validWorkspaceId(workspace))
        require(key.isNotBlank() && jpeg.size in 1..1_500_000 && tokenLimit in 1..900)
        val endpoint = "https://${workspace}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions"
        val pieces = JSONArray().put(JSONObject().put("type", "text").put("text", input))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put(
                "url", "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(jpeg)}")))
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", instruction))
            .put(JSONObject().put("role", "user").put("content", pieces))
        val body = JSONObject().put("model", requireNotNull(ImageProvider.QWEN.visionModel)).put("stream", false)
            .put("enable_thinking", false).put("max_tokens", tokenLimit).put("messages", messages)
        if (needsJson) body.put("response_format", JSONObject().put("type", "json_object"))
        return Request.Builder().url(endpoint).header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    /** Do not accept truncated answers, tool calls, ambiguous choices, or explicit refusals. */
    fun qwenAssistantText(raw: String): String? = runCatching {
        val envelope = JSONObject(raw)
        if (envelope.has("error") && !envelope.isNull("error")) return null
        val choices = envelope.getJSONArray("choices")
        if (choices.length() != 1) return null
        val choice = choices.getJSONObject(0)
        if (choice.optString("finish_reason") != "stop") return null
        val message = choice.getJSONObject("message")
        if (message.optString("role") != "assistant" ||
            (!message.isNull("refusal") && message.optString("refusal").isNotBlank()) ||
            (!message.isNull("tool_calls") && message.optJSONArray("tool_calls")?.length() != 0)) return null
        (message.opt("content") as? String)?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
