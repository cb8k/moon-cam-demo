package io.github.mooncam.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * 保存方式两开关（设置 · 存储）：
 * 1. AI 直出保留原图（默认开）：关掉后原图只作临时文件送冲洗，不进相册，
 *    任务结束即清理；冲洗没启动时仍会把原图存回相册，不让照片凭空消失。
 * 2. 修图覆盖原图（默认关）：对已有照片冲洗/本地滤镜时结果写回原文件。
 *    本 App 创建的 MediaStore 条目可直接写；他人的图先走
 *    MediaStore.createWriteRequest 系统授权，拒绝或不支持则另存。
 *    不申请 MANAGE_MEDIA 等特殊权限。
 */
internal object MoonSaveOptions {
    private const val PREFS = "moon_save_options"
    private const val KEY_KEEP_DIRECT_ORIGINAL = "keep_direct_original"
    private const val KEY_OVERWRITE_ON_EDIT = "overwrite_on_edit"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun keepDirectOriginal(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_DIRECT_ORIGINAL, true)

    fun setKeepDirectOriginal(context: Context, value: Boolean) {
        // commit：开关刚拨完就被强杀/重启也不能回退到旧值。
        prefs(context).edit().putBoolean(KEY_KEEP_DIRECT_ORIGINAL, value).commit()
    }

    fun overwriteOnEdit(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OVERWRITE_ON_EDIT, false)

    fun setOverwriteOnEdit(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERWRITE_ON_EDIT, value).commit()
    }

    /** 结果是 JPEG，只覆盖 JPEG 条目，避免把 JPEG 字节写进 PNG/HEIC 文件名里。 */
    fun isOverwritableType(context: Context, uri: Uri): Boolean =
        runCatching { context.contentResolver.getType(uri) }.getOrNull() == "image/jpeg"

    /** 本 App 创建的条目（OWNER_PACKAGE_NAME 为自己）写入无需系统授权。 */
    fun isOwnedByApp(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null
        )?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == context.packageName
        } == true
    }.getOrDefault(false)

    /** 需要先弹系统授权弹窗（Android 11+ 的 createWriteRequest）。 */
    fun needsWriteConsent(context: Context, uri: Uri): Boolean =
        Build.VERSION.SDK_INT >= 30 && isOverwritableType(context, uri) && !isOwnedByApp(context, uri)

    /** 无需授权即可覆盖（自有条目）；Android 10 的他人图片无授权通道，回退另存。 */
    fun canOverwriteWithoutConsent(context: Context, uri: Uri): Boolean =
        isOverwritableType(context, uri) && isOwnedByApp(context, uri)
}
