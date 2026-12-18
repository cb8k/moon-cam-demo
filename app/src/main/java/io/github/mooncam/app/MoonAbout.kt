package io.github.mooncam.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** About page data: version, update check, changelog and feedback channels. */
internal object MoonAbout {
    const val REPO_URL = "https://github.com/cb8k/moon-cam-demo"
    const val ISSUES_URL = "$REPO_URL/issues"
    const val NOTICES_URL = "$REPO_URL/blob/main/THIRD_PARTY_NOTICES.md"
    const val FEEDBACK_EMAIL = "kinggoer@gmail.com"
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/cb8k/moon-cam-demo/releases/latest"

    const val INTRO =
        "胶片的手感，AI 的暗房。\n\n" +
        "你的原片，永远是你的。Moon-Cam 不覆盖原图、不偷偷上传：离线胶片在本机完成，AI 冲洗可选且每张都经你确认后才发送。\n\n" +
        "离线胶片滤镜在本机完成，原片与处理版分开保存，永远不覆盖原图。相册里可以切换原片、滤镜版和 AI 成片，逐张比较。\n\n" +
        "AI 冲洗是可选功能：用你自己的 API 账号，手动模式下每张照片都经你确认后才发送。配方、预算和用量都在本机管理。"

    const val CHANGELOG =
        "1.5.4\n· 热修：拍照保存恢复，冲洗失败原图自动存回相册\n· App 内更新：设置里可检查并直接升级\n\n" +
        "1.5.3\n· 双档生图：快速档默认约25秒，精修档可选\n· 上传压缩，弱网也能传完原图\n· 保存方式双开关：AI直出可不留原图、修图可覆盖原图\n· 账号状态自动刷新，一批细节修复\n\n" +
        "1.5.2\n· 修复构图模式按快门无反应等一批静默失败问题\n· 扣点确认、购买核对与遥测修复\n\n" +
        "1.5.1\n· 取景页去文字：只留当前提示词标题，说明移到选择面板\n· 构图导演线按参考图贴合重描（64 模板）\n· 8 张构图参考图换新\n\n" +
        "1.5.0\n· 构图导演姿势线条（64 模板，面部线）\n· 拍照画质：人像/高动态/弱光多帧/Ultra HDR\n· 成片签名水印\n· 横屏图标旋转修复\n· 收藏同步与参考图补齐\n\n" +
        "1.4.1\n· 方案封面人物统一东亚审美\n\n" +
        "1.4.0\n· 首次介绍 AI 直出打头，全部人物示例图换新面孔\n\n" +
        "1.3.9\n· 首次介绍四页与帮助按任务分组重梳\n\n" +
        "1.2.3\n· 设置重构：拍摄、冲洗、配方、外观与语言分层清晰\n· 文案与帮助更新，新增隐私说明\n\n" +
        "1.1.2\n· 设置新增「关于」：版本号、检查更新、更新日志\n· 新增邮件反馈，自动带上版本与机型\n\n" +
        "1.1.1\n· 后台生图等待确认，逐张重试，防重复计费\n· 错误原因直接显示，不再只报失败\n\n" +
        "1.1.0\n· 源码公开（MIT），包名 io.github.kinggoer2088.mooncam"

    fun versionName(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName
    }.getOrNull() ?: "—"

    fun versionCode(c: Context): Long = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
    }.getOrDefault(0L)

    sealed interface UpdateResult {
        data class Latest(val tag: String) : UpdateResult
        data class Available(val tag: String, val notes: String, val url: String) : UpdateResult
        data class Failed(val reason: String) : UpdateResult
    }

    /** Blocking; call off the main thread. Only reads the public release list. */
    fun checkUpdate(c: Context): UpdateResult {
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Moon-Cam/${versionName(c)}")
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return UpdateResult.Failed("GitHub 返回 ${response.code}")
                }
                val json = JSONObject(response.body?.string().orEmpty())
                val tag = json.optString("tag_name").trim()
                if (tag.isEmpty()) return UpdateResult.Failed("没有读到版本号")
                if (isNewer(tag.removePrefix("v"), versionName(c))) {
                    UpdateResult.Available(
                        tag,
                        json.optString("body").trim(),
                        json.optString("html_url").ifBlank { "$REPO_URL/releases" },
                    )
                } else {
                    UpdateResult.Latest(tag)
                }
            }
        }.getOrElse { UpdateResult.Failed(it.message ?: "网络不可用") }
    }

    internal fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val r = parts(remote); val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Prefilled feedback mail; the user reviews and sends it themselves. */
    fun feedbackIntent(c: Context): Intent {
        val subject = "Moon-Cam 反馈 ${versionName(c)}"
        val body = "\n\n—\nMoon-Cam ${versionName(c)} (${versionCode(c)})\n" +
            "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}"
        return Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$FEEDBACK_EMAIL")).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
    }
}
