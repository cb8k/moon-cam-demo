package io.github.mooncam.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/** About page data: version, changelog and feedback channels. 更新检查见 MoonAppUpdate。 */
internal object MoonAbout {
    const val REPO_URL = "https://github.com/cb8k/moon-cam-demo"
    const val ISSUES_URL = "$REPO_URL/issues"
    const val NOTICES_URL = "$REPO_URL/blob/main/THIRD_PARTY_NOTICES.md"
    const val FEEDBACK_EMAIL = "kinggoer@gmail.com"
    /** 国内直下分享页（Otto 2026-12-28）：稳定链接，页面按钮直下最新版 APK，
     *  微信内打开也有引导，不随版本号变化。 */
    const val DOWNLOAD_URL = "https://moon.oblivia.cc/download"
    const val SHARE_TEXT =
        "Moon-Cam 月光相机：胶片的手感，AI 的暗房。拍照选配方，AI 冲洗成片。\n" +
        "安卓下载（国内直下）：$DOWNLOAD_URL"
    const val INTRO =
        "胶片的手感，AI 的暗房。\n\n" +
        "你的原片，永远是你的。离线胶片在本机完成，不联网；AI 冲洗可选，手动冲洗逐张确认，AI 直出在首次确认后按快门自动发送。\n\n" +
        "默认原片与处理版分开保存、不覆盖原图；只有你在设置 · 存储里主动开启「修图覆盖原图」后才会写回原文件。相册里可以切换原片、滤镜版和 AI 成片，逐张比较。\n\n" +
        "AI 冲洗两种方式：官方冲洗按点数计费、无需配置；也可以用你自己的 API 账号，配方、预算和用量都在本机管理。"

    const val CHANGELOG =
        "1.5.32\n· 设置新增「分享 App」：国内直下链接，一键分享或复制\n\n" +
        "1.5.13\n· 魅族等机型拍照修复：照片确认进系统相册\n· 冲洗方式改卡片选择，分辨率一目了然\n· 新增远程诊断日志开关（默认关，开启后异常自动上传定位）\n\n" +
        "1.5.10\n· App 内更新多段并行下载，断点续传\n\n" +
        "1.5.9\n· 机型兼容自动降级：任何手机都能拍，不再卡保存中\n· 广角不可用时明说原因\n\n" +
        "1.5.6\n· 拍照保存根治：原片先落盘，多帧合并改后台\n· 快门卡住 15 秒自动释放并明说，不再假保存\n· 设置里可导出拍摄链路日志定位问题\n\n" +
        "1.5.5\n· 全面基础排查修复：保存/覆盖失败不再损坏原图\n· 冲洗断网重试不再重复扣点，失败可重试\n· 分享相册彻底剥离位置信息，一批静默失败修复\n\n" +
        "1.5.4\n· 热修：拍照保存恢复，冲洗失败原图自动存回相册\n· App 内更新：设置里可检查并直接升级\n\n" +
        "1.5.3\n· 双档生图：快速档默认约25秒，精修档可选\n· 上传压缩，弱网也能传完原图\n· 保存方式双开关：AI直出可不留原图、修图可覆盖原图\n· 账号状态自动刷新，一批细节修复\n\n" +
        "1.5.2\n· 修复构图模式按快门无反应等一批静默失败问题\n· 扣点确认、购买核对与遥测修复\n\n" +
        "1.5.1\n· 取景页去文字：只留当前提示词标题，说明移到选择面板\n· 构图导演线按参考图贴合重描（64 模板）\n· 8 张构图参考图换新\n\n" +
        "1.5.0\n· 构图导演姿势线条（64 模板，面部线）\n· 拍照画质：人像/高动态/弱光多帧/Ultra HDR\n· 成片签名水印\n· 横屏图标旋转修复\n· 收藏同步与参考图补齐\n\n" +
        "1.4.1\n· 方案封面人物统一东亚审美\n\n" +
        "1.4.0\n· 首次介绍 AI 直出打头，全部人物示例图换新面孔\n\n" +
        "1.3.9\n· 首次介绍四页与帮助六组重梳，点数与账号问题专区\n\n" +
        "1.1.5\n· 官方冲洗补齐：额度页、用量筛选、重新取结果、登录失效重新注册\n· 新增隐私说明，界面细节打磨\n\n" +
        "1.1.2\n· 设置新增「关于」：版本号、检查更新、更新日志\n· 新增邮件反馈，自动带上版本与机型\n\n" +
        "1.1.1\n· 后台生图等待确认，逐张重试，防重复计费\n· 错误原因直接显示，不再只报失败\n\n" +
        "1.1.0\n· 源码公开（MIT），包名 io.github.noisystyle.nxtcam.cn.paralleltest"

    fun versionName(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName
    }.getOrNull() ?: "—"

    fun versionCode(c: Context): Long = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }
    }.getOrDefault(0L)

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
