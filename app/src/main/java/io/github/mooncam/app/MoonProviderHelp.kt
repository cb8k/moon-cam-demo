package io.github.mooncam.app

/** User-facing console documentation; never derive a page from a credential or endpoint. */
internal data class MoonProviderHelp(
    val label: String,
    val url: String,
    val note: String,
    val billing: String? = null
)

internal fun officialProviderHelp(provider: ImageProvider): MoonProviderHelp? = when (provider) {
    ImageProvider.OPENAI -> MoonProviderHelp(
        "获取 OpenAI API 密钥", "https://platform.openai.com/api-keys",
        "ChatGPT Plus 不包含 API 用量。已有 API 额度可直接用；否则在 API 平台单独开通。",
        "https://platform.openai.com/settings/organization/billing/overview"
    )
    ImageProvider.OPENCODE -> MoonProviderHelp(
        "查看 OpenCode 官方兼容性", "https://opencode.ai/docs/console/models/",
        "Moon 的图生图接口尚未核实；不要为此购买 Go、Go Plus 或充值 Console。"
    )
    ImageProvider.SEEDREAM -> MoonProviderHelp(
        "获取火山方舟 API 密钥", "https://console.volcengine.com/ark/region%3Acn-beijing/docs/manage-api-keys",
        "使用北京项目的密钥，并在方舟开通 Seedream 图像服务。"
    )
    ImageProvider.QWEN -> MoonProviderHelp(
        "获取阿里云百炼 API 密钥", "https://help.aliyun.com/zh/model-studio/get-api-key/",
        "选择华北 2（北京），使用同一业务空间的 API 密钥和空间 ID。"
    )
    ImageProvider.HUNYUAN -> MoonProviderHelp(
        "获取腾讯云 TokenHub API 密钥", "https://cloud.tencent.com/document/product/1823/130090",
        "密钥需有混元图像模型的调用权限。"
    )
    ImageProvider.BAIDU -> MoonProviderHelp(
        "获取百度千帆 API 密钥", "https://cloud.baidu.com/doc/qianfan-api/s/vmwbl43ut",
        "在千帆控制台配置图像编辑资源；不要填其他百度产品的密钥。"
    )
    ImageProvider.LOCAL, ImageProvider.KLING, ImageProvider.MINIMAX -> null
}
