package io.github.mooncam.app

import java.util.Locale

/** Only expose recognized signals. Provider response bodies may contain prompts or credentials. */
internal object GenerationFailureDetails {
    private val imageSafety = setOf("input_image_sensitive_content", "image_safety_violation", "image_content_policy_violation")
    private val promptSafety = setOf("prompt_content_policy_violation", "input_text_sensitive_content", "text_safety_violation")
    private val generalSafety = setOf("content_policy_violation", "moderation_blocked", "safety_violation", "data_inspection_failed", "output_image_sensitive_content")
    private val imageParams = setOf("image", "image[]", "input_image", "input_image_url", "image_url")
    private val fileErrors = setOf("invalid_image", "invalid_image_format", "invalid_image_size", "image_too_large")
    fun describe(status: Int, code: String, parameter: String, downloading: Boolean = false): String {
        val key = code.trim().lowercase(Locale.ROOT)
        val param = parameter.trim().lowercase(Locale.ROOT)
        val cause = when {
            downloading -> "成片下载失败。先查服务商任务记录；重新生成可能再次计费"
            key in imageSafety || (key in generalSafety && param in imageParams) ->
                "服务商报告输入图片未通过内容审核。请核对平台规范或更换合规图片"
            key in promptSafety || (key in generalSafety && param == "prompt") ->
                "服务商报告提示词未通过内容审核。请按平台规范修改后再试"
            key in generalSafety -> "服务商报告内容审核拒绝，但未指明是原图、提示词还是成片。请核对平台记录"
            key in fileErrors || (status in setOf(400, 413, 415, 422) && param in imageParams) -> "服务商拒绝了图片文件。请检查格式、大小和尺寸"
            status in setOf(400, 422) && param == "prompt" -> "服务商拒绝了提示词参数。请检查长度和格式；未确认是内容审核"
            status == 401 -> "身份验证失败。请检查当前服务的 API Key"
            status == 403 -> "请求被拒绝。请核对模型权限、工作区及服务商记录；未确认是内容审核"
            key in setOf("insufficient_quota", "quota_exceeded", "insufficient_balance") || status == 402 ->
                "服务商额度或余额不足。核对账户额度和计费状态"
            key in setOf("rate_limit_exceeded", "too_many_requests", "throttling") -> "服务商明确报告限流。稍后只重试这张，或降低并发"
            status == 429 -> "服务商未细分限流和额度不足。先查额度；额度正常再稍后重试"
            status == 404 -> "接口或模型不可用。核对当前 API 配置"
            status in setOf(413, 415) -> "服务商不接受文件大小或格式。请检查原图"
            status in setOf(400, 422) -> "服务商拒绝了请求，但未指明是原图、提示词还是其他参数。未确认是内容审核"
            status in 500..599 -> "服务暂时异常。确认服务商记录及计费状态后再试"
            else -> "服务商未提供可确认的原因。请查看服务商任务记录"
        }
        return if (status in 400..599) "$cause（HTTP $status）" else cause
    }
}
