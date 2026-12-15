package io.github.mooncam.app

import org.json.JSONArray
import org.json.JSONObject

/** Only the documented, distinct wire formats. No service can inherit another provider's Key. */
internal object ChineseImageProtocol {
    fun body(provider: ImageProvider, model: String, prompt: String, image: String, size: String): JSONObject {
        require(provider.isDomestic && image.startsWith("data:image/jpeg;base64,"))
        val base = JSONObject().put("model", model).put("prompt", prompt)
        return when (provider) {
            ImageProvider.SEEDREAM -> base.put("image", image).put("response_format", "b64_json")
                .put("size", if (model.contains("5-5-")) "2K" else "1K").put("output_format", "jpeg")
            ImageProvider.QWEN -> base.put("image", image).put("response_format", "b64_json")
                .put("size", qwenSize(size)).put("n", 1).put("prompt_extend", false)
            ImageProvider.HUNYUAN -> base.put("images", JSONArray().put(image)).put("revise", false)
            ImageProvider.BAIDU -> base.put("image", image).put("n", 1)
                .put("size", qwenSize(size)).put("prompt_extend", false)
            else -> error("Not a domestic provider")
        }
    }

    fun qwenSize(size: String): String = when (size) {
        "1536x1024" -> "1216x832"
        "1024x1536" -> "832x1216"
        else -> "1024x1024"
    }

    fun firstResult(response: JSONObject): JSONObject =
        response.optJSONArray("data")?.optJSONObject(0)?.takeIf { it.optJSONObject("error") == null }
            ?: error("No image result")
}
