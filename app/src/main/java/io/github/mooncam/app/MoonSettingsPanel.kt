package io.github.mooncam.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** A single settings overlay with real subpages; the camera stays suspended between them. */
internal class MoonSettingsPanel(private val c: Context, private val host: FrameLayout) {
    // 三级层级（Otto 2026-12-23）：HOME 首页；SHOOTING/DEVELOP/ACCOUNT/
    // STORAGE/APPEARANCE/SUPPORT 为六大类二级页；其余为三级页，
    // parentPage 指向所属大类，返回逐级回退。SHOOT/VIDEO/USAGE 为旧页
    // 保留（状态恢复/深链），内容已并入所属大类。
    enum class Page(val title: Int, val parentPage: String? = null) {
        HOME(R.string.moon_nav_settings),
        SHOOTING(R.string.moon_nav_shooting, "HOME"), DEVELOP(R.string.moon_nav_develop, "HOME"),
        ACCOUNT(R.string.moon_nav_account, "HOME"), STORAGE(R.string.moon_nav_storage, "HOME"),
        APPEARANCE(R.string.moon_nav_appearance, "HOME"), SUPPORT(R.string.moon_nav_support, "HOME"),
        SHOOT(R.string.moon_nav_shoot, "SHOOTING"), VIDEO(R.string.moon_nav_video, "SHOOTING"),
        CATEGORIES(R.string.moon_nav_categories, "DEVELOP"),
        SERVICE(R.string.moon_nav_connection, "ACCOUNT"), CLOUD(R.string.moon_nav_cloud, "ACCOUNT"),
        USAGE(R.string.moon_nav_usage, "ACCOUNT"),
        PHOTO_DESTINATION(R.string.moon_nav_destination, "STORAGE"),
        HELP(R.string.moon_nav_help, "SUPPORT"), HELP_ANSWER(R.string.moon_nav_help_topic, "HELP"),
        ABOUT(R.string.moon_nav_about, "SUPPORT"),
        AGREEMENT(R.string.moon_nav_terms, "SUPPORT"), PRIVACY(R.string.moon_nav_privacy, "SUPPORT"),
        RETRO_BODY(R.string.moon_nav_retro, "HOME");
    }

    private val optical = MoonOpticalChrome(c)
    private val fg = optical.ink
    private val muted = optical.quiet
    private val edge = optical.edge
    // Unified visual tokens (dashboard + all subpages): monochrome
    // black/white/grey only, for a restrained premium feel. Dark theme
    // accent is pure white (white fill, black ink when selected); light
    // theme inverts. Accent is used sparingly: selection, heading ticks,
    // primary buttons — never large fills.
    private val accent = if (optical.day) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
    private val accentInk = if (optical.day) 0xFFFFFFFF.toInt() else 0xFF0A0A0A.toInt()
    private val violet = if (optical.day) 0xFF111111.toInt() else 0xFF3A3A3A.toInt()
    private val accentSoft = if (optical.day) 0x14000000 else 0x1FFFFFFF
    private val cardStroke = if (optical.day) 0x1F000000 else 0x26FFFFFF
    private fun rounded(fill: Int, radius: Int, stroke: Int? = null) =
        GradientDrawable().apply {
            cornerRadius = n(radius).toFloat(); setColor(fill)
            if (stroke != null) setStroke(n(1).coerceAtLeast(1), stroke)
        }
    private fun n(v: Int) = (v * c.resources.displayMetrics.density).roundToInt()
    private fun line(icon: String, ink: Int = fg) = MoonLineIcon(icon, ink)
    private fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    private fun text(value: String, size: Float = 14f, secondary: Boolean = false) = TextView(c).apply {
        text = MoonI18n.tr(c, value); textSize = size; typeface = optical.type; setTextColor(if (secondary) muted else fg)
    }
    private fun panel() = optical.surface(optical.surface, 18, cardStroke)

    /** 可点击元素统一按压反馈：底色之上叠波纹，与纯展示信息区分。 */
    private fun pressable(base: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(edge), base, GradientDrawable().apply { setColor(Color.WHITE) })
    
    private inner class Segments(labels: List<String>, private val onSelect: (Int) -> Unit) : FrameLayout(c) {
        private val thumb = View(c).apply {
            background = rounded(accent, 14)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private var index = 0
        private val row = LinearLayout(c)
        private val buttons = labels.mapIndexed { i, label ->
            text(label, 14f).apply {
                gravity = Gravity.CENTER
                minHeight = n(48)
                setPadding(n(4), n(7), n(4), n(7))
                isFocusable = true
                foreground = RippleDrawable(ColorStateList.valueOf(edge), null,
                    GradientDrawable().apply { setColor(Color.WHITE) })
                setOnClickListener { onSelect(i) }
            }
        }
        init {
            background = optical.surface(optical.track, 14, cardStroke)
            addView(thumb, LayoutParams(0, n(48), Gravity.TOP or Gravity.START))
            addView(row, LayoutParams(-1, -2))
            buttons.forEach { row.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
            row.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r-l != or-ol || b-t != ob-ot) render(false)
            }
            select(0, false)
        }
        fun select(value: Int, animated: Boolean) {
            val next = value.coerceIn(buttons.indices)
            val changed = next != index
            index = next
            buttons.forEachIndexed { i, option ->
                option.isSelected = i == index
                option.setTextColor(if (i == index) accentInk else fg)
                androidx.core.view.ViewCompat.setStateDescription(option, if (i == index) "已选" else "未选")
            }
            render(changed && animated)
        }
        private fun render(animated: Boolean) {
            val option = buttons[index]
            if (option.width <= 0 || row.height <= 0) return
            val params = thumb.layoutParams
            if (params.width != option.width || params.height != row.height) {
                params.width = option.width
                params.height = row.height
                thumb.layoutParams = params
            }
            thumb.animate().cancel()
            if (animated && isShown && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                thumb.animate().translationX(option.left.toFloat()).setDuration(170L).start()
            } else thumb.translationX = option.left.toFloat()
        }
    }

    inner class Row(name: String, private val icon: String, trailing: String? = "next", secondary: String? = null) : LinearLayout(c) {
        private val value = text("", 12.5f, true)
        private val note = text(secondary.orEmpty(), 12f, true)
        private val endIcon = ImageView(c)
        private val nameLabel = text(name, 14f).apply { typeface = optical.heading }
        private val leading = ImageView(c).apply { setImageDrawable(line(icon)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = n(54)
            setPadding(n(12), n(9), n(11), n(9))
            leading.setPadding(n(5), n(5), n(5), n(5))
            leading.background = rounded(accentSoft, 9)
            addView(leading, LayoutParams(n(30), n(30)).also { it.marginEnd = n(11) })
            val words = column()
            words.addView(nameLabel)
            words.addView(note)
            note.visibility = if (secondary.isNullOrBlank()) GONE else VISIBLE
            addView(words, LayoutParams(0, -2, 1f))
            value.gravity = Gravity.END
            value.maxWidth = n(120)
            addView(value, LayoutParams(-2, -2).also { it.marginStart = n(6) })
            value.visibility = GONE
            addView(endIcon, LayoutParams(n(18), n(18)).also { it.marginStart = n(7) })
            endIcon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            mark(trailing)
            if (trailing != null) {
                background = RippleDrawable(ColorStateList.valueOf(edge), null, GradientDrawable().apply { setColor(Color.WHITE) })
                isFocusable = true
                ViewCompatRowGroup(this)
            } else {
                // 纯状态行：无箭头、无波纹、不可点，和可跳转行一眼分开。
                background = null
                isClickable = false
                isFocusable = false
            }
        }
        override fun setOnClickListener(listener: OnClickListener?) {
            super.setOnClickListener(listener)
            // 没监听就没有波纹和焦点，避免看着能点其实是死按钮。
            if (listener == null) {
                background = null
                isClickable = false
                isFocusable = false
            } else {
                background = RippleDrawable(ColorStateList.valueOf(edge), null, GradientDrawable().apply { setColor(Color.WHITE) })
                isFocusable = true
                ViewCompatRowGroup(this)
            }
        }
        fun label(s: String) { nameLabel.text = MoonI18n.tr(c, s) }
        fun value(s: String) { value.text = MoonI18n.tr(c, s); value.visibility = if (s.isBlank()) GONE else VISIBLE }
        fun note(s: String) { note.text = MoonI18n.tr(c, s); note.visibility = if (s.isBlank()) GONE else VISIBLE }
        fun mark(s: String?) {
            endIcon.visibility = if (s == null) GONE else VISIBLE
            endIcon.setImageDrawable(s?.let { line(it, if (it == "radio_on") accent else muted) })
        }
        fun selectionState(active: Boolean, missing: Boolean = false) {
            isSelected = active
            foreground = if (active) rounded(accentSoft, 0) else null
            nameLabel.setTextColor(if (active) accent else fg)
            androidx.core.view.ViewCompat.setStateDescription(
                this, when {
                    missing -> MoonI18n.tr(c, "需要重新授权")
                    active -> MoonI18n.tr(c, "已选")
                    else -> MoonI18n.tr(c, "未选")
                }
            )
        }
        fun attachBodyBadge(body: RetroCameraBody) {
            leading.visibility = GONE
            nameLabel.setCompoundDrawablesRelativeWithIntrinsicBounds(MoonRetroBadge(body, n(15), muted), null, null, null)
            nameLabel.compoundDrawablePadding = n(7)
        }

    }

    private fun ViewCompatRowGroup(v: View) = androidx.core.view.ViewCompat.setScreenReaderFocusable(v, true)
    private val root = column().apply { isFocusableInTouchMode = true }
    val back = ImageView(c).apply {
        setImageDrawable(line("back")); setPadding(n(13), n(13), n(13), n(13))
        contentDescription = MoonI18n.tr(c, "返回"); isFocusable = true
    }
    private val title = text(MoonI18n.tr(c, "设置"), 22f).apply { typeface = optical.heading }
    private val header = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
    private val scroll = ScrollView(c).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER }
    private val body = column().apply { setPadding(n(21), n(5), n(21), n(24)) }

    val recoverOriginals = Row("重试保存原片", "save_retry", secondary = "只保存到本机，不会上传")
    val state = Row("当前拍摄", "viewfinder", null)
    val director = Row("摄影智能", "compass", secondary = "构图模板与站姿辅助")
    val shoot = Row(c.getString(R.string.moon_shoot_settings), "camera", secondary = c.getString(R.string.moon_camera_defaults))
    val launchMode = Row(c.getString(R.string.moon_launch_mode), "rocket")
    val videoPage = Row(c.getString(R.string.moon_video_audio), "clapper")
    val retroBodyPage = Row(c.getString(R.string.moon_nav_retro), "retro_camera", secondary = c.getString(R.string.moon_retro_summary))
    val privacyShortcut = Row(c.getString(R.string.moon_nav_storage), "shield")
    val retroSound = Row("复古快门音", "sound", secondary = "系统强制快门音不受此开关影响")
    val videoQuality = Row(c.getString(R.string.moon_video_configuration), "video")
    val videoMic = Row("麦克风权限", "mic", secondary = "录制默认有声")
    val retroBodyRows = RetroCameraBody.releaseBodies
        .associateWith { body ->
            Row("${body.nameZh}  ·  ${body.plate}", "retro_body", "radio", body.stillRecipe.label)
                .apply { attachBodyBadge(body) }
        }
    var onCameraStyleSelected: ((Boolean) -> Unit)? = null
    var onReplayIntro: (() -> Unit)? = null
    val develop = Row(c.getString(R.string.moon_settings_ai), "drop", secondary = "配方与生成方式")
    private val language = Row(c.getString(R.string.moon_language), "globe")
        .apply { setOnClickListener { MoonLanguage.choose(c) } }
    val appearance = Row(c.getString(R.string.moon_nav_appearance), "contrast")
    val usage = Row(c.getString(R.string.moon_nav_usage), "gauge")
    val help = Row(c.getString(R.string.moon_nav_help), "help")
    private val agreement = Row(c.getString(R.string.moon_nav_terms), "doc", secondary = c.getString(R.string.moon_terms_summary))
        .apply { setOnClickListener { agreementBackPage = page; show(Page.AGREEMENT) } }
    private val privacyPage = Row(c.getString(R.string.moon_nav_privacy), "eye", secondary = "照片的去向与保留期限")
        .apply { setOnClickListener { privacyBackPage = page; show(Page.PRIVACY) } }

    // 设置三级重构（Otto 2026-12-23）：首页只留账号卡+日夜切换+六大类，
    // 二级为大类分组列表，原二级页降三级。图标与首页其它元素不重复。
    private val catShooting = Row("拍摄与录像", "camera", secondary = "画质、构图线、导演、录像")
        .apply { setOnClickListener { show(Page.SHOOTING) } }
    private val catDevelop = Row("冲洗与配方", "drop", secondary = "官方冲洗、方案库、分类、签名")
        .apply { setOnClickListener { show(Page.DEVELOP) } }
    private val catAccount = Row("账号与点数", "wallet", secondary = "套餐、用量记录、自备 API")
        .apply { setOnClickListener { show(Page.ACCOUNT) } }
    private val catStorage = Row("相册与存储", "folder", secondary = "保存位置、原片保留、恢复")
        .apply { setOnClickListener { show(Page.STORAGE) } }
    private val catAppearance = Row("外观与语言", "contrast", secondary = "主题、语言")
        .apply { setOnClickListener { show(Page.APPEARANCE) } }
    private val catSupport = Row("帮助与关于", "help", secondary = "帮助、反馈、更新、协议")
        .apply { setOnClickListener { show(Page.SUPPORT) } }
    /** 从存储/关于等页进入隐私/协议时，返回上一页而不是固定父级。 */
    private var privacyBackPage: Page = Page.SUPPORT
    private var agreementBackPage: Page = Page.SUPPORT
    /** 进入账号/用量相关页时通知 MainActivity 刷新用量数字。 */
    var onUsagePageShown: (() -> Unit)? = null

    fun backPage(): Page = when (page) {
        Page.HELP_ANSWER -> Page.HELP
        Page.SERVICE -> serviceBackPage
        Page.PRIVACY -> privacyBackPage
        Page.AGREEMENT -> agreementBackPage
        else -> page.parentPage?.let(Page::valueOf) ?: Page.HOME
    }

    /** 额度页「重新注册」：确认与执行在 MainActivity（要弹确认框）。 */
    var onCloudReregister: (() -> Unit)? = null
    /** 查余额遇到 401 时通知 MainActivity 弹重新注册确认。 */
    var onCloudAuthExpired: (() -> Unit)? = null
    val github = Row(c.getString(R.string.moon_github), "branch", "external", "@cb8k")
    val about = Row(c.getString(R.string.moon_nav_about), "info", secondary = "Moon-Cam ${MoonAbout.versionName(c)}")
    val checkUpdate = Row("检查更新", "update", secondary = "在 App 内下载并覆盖安装，原片与设置保留")
    // 分享 App（Otto 2026-12-28）：国内直下稳定链接；Play 包不展示站外下载。
    val shareApp = Row("分享 App", "share", "external", secondary = "国内直下链接，发给朋友直接装")
    val copyDownloadLink = Row("复制下载链接", "link", secondary = MoonAbout.DOWNLOAD_URL)
    val feedback = Row("邮件反馈", "mail", "external", MoonAbout.FEEDBACK_EMAIL)
    val issues = Row("GitHub Issues", "issue", "external", "公开反馈与问题跟踪")
    val notices = Row("开源许可证", "seal", "external", "MIT 与第三方署名")
    val errorReport = Row("发送错误报告", "bug", "external", "本地错误日志，发送前可查看")
    val remoteReport = Row("匿名错误与用量上报", "signal", secondary = "默认开启，可关闭。只报错误类型与方案使用计数，不含照片、提示词、账号与设备标识")
    val diagReport = Row("远程诊断日志", "pulse", secondary = "默认关闭。开启后拍摄异常时自动上传拍摄打点与错误日志帮定位，14 天后自动关闭；不含照片、提示词与账号")

    val look = Row("默认影调", "gradient")
    val quality = Row("原片画质", "lens")
    /** RAW 双存开关（默认关）：JPEG 原片照常先存，DNG 只是额外存档。 */
    var onRawDualChanged: (() -> Unit)? = null
    /** 夜景扩展强度变更：MainActivity 把新值下发给已绑定的夜景扩展。 */
    var onNightStrengthChanged: ((Int) -> Unit)? = null
    val rawDual = Row("RAW 双存", "detail",
        secondary = "默认关。开启后单张拍摄同时存一份 DNG 原始文件供后期，原片 JPEG 不受影响；机型不支持时自动只存 JPEG")
        .apply { setOnClickListener {
            MoonCaptureQuality.setRawDualEnabled(c, !MoonCaptureQuality.rawDualEnabled(c))
            refreshCaptureQualityRows()
            onRawDualChanged?.invoke()
        } }
    val nightStrength = Row("夜景强度", "moon",
        secondary = "弱光与自动夜景的系统夜景效果强度，点击切换弱/中/强；机型不支持调节时不生效")
        .apply { setOnClickListener {
            val next = MoonCaptureQuality.cycleNightStrength(c)
            refreshCaptureQualityRows()
            onNightStrengthChanged?.invoke(next)
        } }

    private fun refreshCaptureQualityRows() {
        rawDual.value(if (MoonCaptureQuality.rawDualEnabled(c)) "开启" else "关闭")
        val strength = MoonCaptureQuality.nightStrength(c)
        nightStrength.value(MoonCaptureQuality.nightStrengthLabel(strength))
    }
    val grid = Row(c.getString(R.string.moon_composition_grid), "grid")
    val film = Row("本地滤镜", "film")
    val device = Row("机型适配", "device")
    val ultra = Row("2 亿像素", "detail").apply { visibility = View.GONE }

    val aiDirectResolution = Row(c.getString(R.string.moon_ai_direct_resolution_title), "resize", "down",
        secondary = c.getString(R.string.moon_ai_direct_resolution_note))
    val presets = Row(c.getString(R.string.moon_settings_ai_recipes), "layers")
    val categorySwitches = Row(c.recipeCopy("方案分类"), "tags", secondary = c.recipeCopy("选择要显示的冲洗分类，关掉的不再出现"))
        .apply { setOnClickListener { show(Page.CATEGORIES) } }
    // 双格默认呈现（Otto 2026-12-24）：设置里常驻可见，不必点开双格条目找。
    // 与详情内双格/单格开关共用同一持久化（MoonDiptych.mode），任一处改
    // 全局生效；仅影响双格条目，单格条目永不受影响，不支持切分的双格
    // 条目自动按双格原样冲洗并在详情里提示。
    val diptychDefault = Row(c.recipeCopy("双格提示词默认呈现"), "diptych",
        secondary = c.recipeCopy("仅适用于双格照片的提示词：双格原样，或只取重构那一半做成单幅。单格方案不受影响"))
        .apply { setOnClickListener {
            MoonDiptych.load(c)
            MoonDiptych.save(c, if (MoonDiptych.mode == MoonDiptych.Mode.SINGLE)
                MoonDiptych.Mode.BOTH else MoonDiptych.Mode.SINGLE)
            refreshDiptychRow()
        } }

    private fun refreshDiptychRow() {
        MoonDiptych.load(c)
        diptychDefault.value(c.recipeCopy(if (MoonDiptych.mode == MoonDiptych.Mode.SINGLE) "单格" else "双格"))
    }
    val watermark = Row("成片签名", "signature", secondary = "开启后 AI 成片提示词自动带签名，融入画面风格；本地滤镜与原片不动")
        .apply { setOnClickListener {
            MoonWatermark.setEnabled(c, !MoonWatermark.enabled(c))
            refreshWatermarkRows()
        } }
    val watermarkText = Row("签名文字", "text", secondary = "月牙旁的固定落款，逐字呈现，留空只留月牙")
        .apply { setOnClickListener { editWatermarkText() } }
    val watermarkCorner = Row("签名位置", "corner", secondary = "固定角落，小签名与画面风格融合")
        .apply { setOnClickListener { chooseWatermarkCorner() } }
    val watermarkLocal = Row("本机叠加兜底", "overlay", secondary = "默认关；开启后另叠本机签名，可能与模型签名并存")
        .apply { setOnClickListener {
            MoonWatermark.setLocalOverlayEnabled(c, !MoonWatermark.localOverlayEnabled(c))
            refreshWatermarkRows()
        } }

    private fun refreshWatermarkRows() {
        val on = MoonWatermark.enabled(c)
        val label = MoonWatermark.text(c)
        watermark.value(if (on) "开启" else "关闭")
        watermark.note(if (on) "提示词签名「${label.ifEmpty { "仅月牙" }}」· ${MoonWatermark.corner(c).label} · 融入风格 · 原片不动"
            else "开启后 AI 成片提示词自动带签名，融入画面风格；本地滤镜与原片不动")
        watermarkText.value(label.ifEmpty { "仅月牙" })
        watermarkCorner.value(MoonWatermark.corner(c).label)
        watermarkLocal.value(if (MoonWatermark.localOverlayEnabled(c)) "开启" else "关闭")
        // 主开关关时本机叠加不生效：子项置灰不可点，避免半死开关。
        watermarkLocal.isEnabled = on
        watermarkLocal.alpha = if (on) 1f else .45f
    }


    /** 分类开关页图标：整组与每个细分类各不相同，未知新分类用 tag。 */
    // 图标映射跟新场景大类走（QA UI-08），不再整页落默认 tag。
    private fun categoryHeadIcon(top: String): String = when (top) {
        "人像写真" -> "people"; "美食餐饮" -> "food"; "夜景城市" -> "moon"
        "舞台演出" -> "clapper"; "旅行风光" -> "scenery"; "产品与静物" -> "product"
        "宠物" -> "paw"; "节日庆典" -> "lantern"; "汽车与机能" -> "compass"
        "双格" -> "split"; "风格实验" -> "flask"; else -> "tags_head"
    }

    private fun categoryIcon(child: String): String = when (child) {
        "人像写真" -> "person"; "人物" -> "user_spark"; "证件照与职业形象" -> "id_card"
        "儿童家庭" -> "balloon"; "儿童" -> "balloon"
        "美食餐饮" -> "food"; "美食" -> "food"; "夜景城市" -> "moon"
        "舞台演出" -> "clapper"; "街头与旅行" -> "compass"; "风光自然" -> "mountain"
        "近景" -> "flower"; "远景" -> "scenery"
        "建筑空间" -> "building"; "产品与静物" -> "product"; "宠物" -> "paw"
        "封面海报" -> "poster"; "产品广告" -> "poster"
        "节日庆典" -> "lantern"; "节日" -> "lantern"; "汽车与机能" -> "rocket"
        "双格" -> "diptych"
        "DIY发散" -> "wand"; "冲击风格" -> "bolt"; "修复" -> "bandage"; "待复核" -> "eye"
        else -> "tag"
    }

    /** 设置分类页计数口径：入口行与分类页行数同一分母（QA UI-08）。 */
    private fun categoryCounts(): Pair<Int, Int> {
        MoonRecipeSubjects.load(c)
        val eligible = MoonRecipeSubjects.topGroups.flatMap { (top, _) ->
            MoonRecipeSubjects.allChildrenOf(top)
        }.filter { child ->
            !MoonRecipeSubjects.isAuthorCode(child) ||
                MoonAuthorPacks.info(child)?.available == true
        }
        return eligible.count { MoonRecipeSubjects.isGroupEnabled(it) } to eligible.size
    }

    /** 下载回调只在仍停在分类页时刷新，不把用户从别的页拽回来。 */
    private fun refreshCategoriesIfCurrent() {
        if (page == Page.CATEGORIES) show(Page.CATEGORIES)
    }

    private val authorDownloadAttempted = mutableSetOf<String>()

    /** 帮助页每个主题自己的图标，同页不重复。 */
    private fun helpTopicIcon(id: String): String = when (id) {
        "first_shot" -> "shutter_button"; "director" -> "director_lines"
        "gesture" -> "swipe"; "filters" -> "filter_film"; "video" -> "video_help"
        "shutter" -> "shutter_blades"; "develop" -> "develop_tray"; "vs_api" -> "vs"
        "results" -> "results_stack"; "edit" -> "edit_pen"; "share" -> "share_nodes"
        "points_when" -> "coin_clock"; "points_buy" -> "qr"
        "points_missing" -> "receipt_search"; "points_refund" -> "refund_arrow"
        "points_ledger" -> "ledger_book"; "library_find" -> "search_book"
        "import_prompt" -> "import_arrow"; "personal" -> "personal_note"
        "favorites" -> "star"; "account_create" -> "user_plus"
        "account_code" -> "code_mail"; "account_restore" -> "restore_phone"
        "api_config" -> "gear"; "privacy" -> "eye_off"; "telemetry" -> "telemetry_chart"
        "crash" -> "crash_bolt"; "local_photo" -> "local_import"; "update" -> "version_tag"
        else -> "help_topic"
    }

    private fun refreshCategoryRow() {
        val (on, total) = categoryCounts()
        categorySwitches.value(c.getString(R.string.moon_category_on_count, on, total))
    }

    /**
     * 方案分类开关（Otto 2026-12-22）：按一级大类分组，每个细分类一个开关，
     * 整组可一键全开/全关。关掉的分类不再出现在方案库、AI 直出上滑面板和
     * 选方案面板，「全部」里也不混入只属于这些分类的方案；收藏、我的提示词
     * 和当前正在用的方案不受影响。至少保留一个分类开启。
     */
    private fun renderCategories() {
        MoonRecipeSubjects.load(c)
        MoonAuthorPacks.ensureLoaded(c)
        // 已开启但未下载（下载中断后重启等）：进分类页自动补下载一次，
        // 不让用户先关再开（QA UI-08）；失败后靠点按行重试，不循环。
        MoonAuthorPacks.catalog()
            .filter { !it.bundled && it.available &&
                MoonRecipeSubjects.isGroupEnabled(it.code) &&
                !MoonAuthorPacks.isLoaded(it.code) &&
                MoonAuthorPacks.state(c, it.code) != MoonAuthorPacks.State.DOWNLOADING &&
                authorDownloadAttempted.add(it.code) }
            .forEach { MoonAuthorPacks.download(c, it.code) { refreshCategoriesIfCurrent() } }
        add(text(c.recipeCopy("关掉不需要的分类，方案库和选方案时就不再出现，「全部」里也不会混进来。收藏和我的提示词不受影响，正在用的方案也不会被换掉。新分类默认开启；双格作者默认全部关闭，开启后才下载他的提示词包，不开不占流量和空间。"), 13f, true), 10)
        val (onTotal, eligibleTotal) = categoryCounts()
        if (onTotal < eligibleTotal) {
            group(null, Row(c.recipeCopy("全部开启"), "check_all", secondary = c.recipeCopy("恢复显示所有分类")).apply {
                setOnClickListener {
                    MoonRecipeSubjects.enableAllGroups(c)
                    // 全部开启含作者：未下载的作者包随即下载。
                    MoonAuthorPacks.catalog()
                        .filter { !it.bundled && it.available && !MoonAuthorPacks.isLoaded(it.code) }
                        .forEach { MoonAuthorPacks.download(c, it.code) { refreshCategoriesIfCurrent() } }
                    show(Page.CATEGORIES)
                }
            })
        }
        MoonRecipeSubjects.topGroups.forEach { (top, _) ->
            val children = MoonRecipeSubjects.allChildrenOf(top)
            if (children.isEmpty()) return@forEach
            // 整组分母只算可开启项（未上线作者不算），否则整组永远
            // 判定未全开、点不出全关（QA UI-08）。
            val eligible = children.filter { child ->
                !MoonRecipeSubjects.isAuthorCode(child) ||
                    MoonAuthorPacks.info(child)?.available == true
            }
            val onCount = eligible.count { MoonRecipeSubjects.isGroupEnabled(it) }
            val allOn = eligible.isNotEmpty() && onCount == eligible.size
            val head = Row("${c.recipeCopy(top)} · ${c.recipeCopy("整组")}", categoryHeadIcon(top), "radio",
                secondary = c.recipeCopy("一键全开或全关这一组")).apply {
                value(when {
                    allOn -> c.recipeCopy("全开")
                    onCount == 0 -> c.recipeCopy("全关")
                    else -> c.getString(R.string.moon_category_on_count, onCount, eligible.size)
                })
                mark(if (allOn) "radio_on" else "radio")
                selectionState(allOn)
                setOnClickListener {
                    val target = !allOn
                    val targets = if (target) eligible else children
                    if (!MoonRecipeSubjects.setGroupsEnabled(c, targets, target))
                        Toast.makeText(c, c.recipeCopy("至少保留一个分类，不然方案库就空了"), Toast.LENGTH_SHORT).show()
                    else if (target) targets
                        .filter { MoonRecipeSubjects.isAuthorCode(it) &&
                            MoonAuthorPacks.info(it)?.bundled != true &&
                            !MoonAuthorPacks.isLoaded(it) }
                        .forEach { MoonAuthorPacks.download(c, it) { refreshCategoriesIfCurrent() } }
                    show(Page.CATEGORIES)
                }
            }
            val rows = children.map { child ->
                if (MoonRecipeSubjects.isAuthorCode(child)) authorRow(child)
                else {
                    val on = MoonRecipeSubjects.isGroupEnabled(child)
                    Row(c.recipeCopy(child), categoryIcon(child), "radio").apply {
                        value(c.recipeCopy(if (on) "开启" else "关闭"))
                        mark(if (on) "radio_on" else "radio")
                        selectionState(on)
                        alpha = if (on) 1f else .55f
                        setOnClickListener {
                            if (!MoonRecipeSubjects.setGroupEnabled(c, child, !on))
                                Toast.makeText(c, c.recipeCopy("至少保留一个分类，不然方案库就空了"), Toast.LENGTH_SHORT).show()
                            show(Page.CATEGORIES)
                        }
                    }
                }
            }
            group(c.recipeCopy(top), head, *rows.toTypedArray())
        }
        if (MoonAuthorPacks.hasDisabledCache(c)) {
            group(null, Row(c.recipeCopy("清理作者包缓存"), "trash",
                secondary = c.recipeCopy("删掉已关闭作者下载的提示词包，再开需重新下载")).apply {
                setOnClickListener {
                    val cleared = MoonAuthorPacks.clearDisabledCache(c)
                    Toast.makeText(c, c.getString(R.string.moon_author_cache_cleared, cleared), Toast.LENGTH_SHORT).show()
                    show(Page.CATEGORIES)
                }
            })
        }
    }

    /**
     * 双格作者开关行（Otto 2026-12-23）：作者名+代码+条数+下载状态。
     * 开启未下载作者即下载作者包；已开启未下载点按补下载；下载中
     * 再点可关闭；失败可重试；未上线标注待上线、零下载。
     */
    private fun authorRow(code: String): Row {
        val author = MoonAuthorPacks.info(code)
        val on = MoonRecipeSubjects.isGroupEnabled(code)
        val state = MoonAuthorPacks.state(c, code)
        val countText = when {
            author == null || author.count <= 0 -> ""
            else -> c.getString(R.string.moon_author_count, author.count)
        }
        val stateText = c.recipeCopy(when (state) {
            MoonAuthorPacks.State.READY -> if (author?.bundled == true) "随主包" else "已下载"
            MoonAuthorPacks.State.DOWNLOADING -> "下载中…"
            MoonAuthorPacks.State.FAILED -> "下载失败，点按重试"
            MoonAuthorPacks.State.NOT_DOWNLOADED ->
                if (on) "已开启，未下载，点按下载" else "未下载，开启后下载"
            MoonAuthorPacks.State.UNAVAILABLE -> "待上线"
        })
        fun retryDownload() {
            authorDownloadAttempted.remove(code)
            MoonAuthorPacks.download(c, code) { ok ->
                if (!ok) Toast.makeText(c, c.recipeCopy("下载失败，检查网络后重试"),
                    Toast.LENGTH_SHORT).show()
                refreshCategoriesIfCurrent()
            }
            show(Page.CATEGORIES)
        }
        return Row("${author?.name ?: code} $code", "person", "radio",
            secondary = c.getString(R.string.moon_author_secondary, countText, stateText)).apply {
            value(c.recipeCopy(if (on) "开启" else "关闭"))
            mark(if (on) "radio_on" else "radio")
            selectionState(on)
            alpha = if (on) 1f else .55f
            setOnClickListener {
                when {
                    state == MoonAuthorPacks.State.UNAVAILABLE ->
                        Toast.makeText(c, c.recipeCopy("这个作者的提示词包还没上线"), Toast.LENGTH_SHORT).show()
                    state == MoonAuthorPacks.State.DOWNLOADING && on -> {
                        // 下载中可关闭：选择先关掉，下载完也不露面。
                        if (!MoonRecipeSubjects.setGroupEnabled(c, code, false))
                            Toast.makeText(c, c.recipeCopy("至少保留一个分类，不然方案库就空了"),
                                Toast.LENGTH_SHORT).show()
                        else Toast.makeText(c, c.recipeCopy("已关闭这个作者，下载完也不会出现"),
                            Toast.LENGTH_SHORT).show()
                        show(Page.CATEGORIES)
                    }
                    on && !MoonAuthorPacks.isLoaded(code) &&
                        author?.bundled != true -> retryDownload()
                    else -> {
                        val target = !on
                        if (!MoonRecipeSubjects.setGroupEnabled(c, code, target)) {
                            Toast.makeText(c, c.recipeCopy("至少保留一个分类，不然方案库就空了"),
                                Toast.LENGTH_SHORT).show()
                            show(Page.CATEGORIES)
                        } else if (target && author?.bundled != true &&
                            !MoonAuthorPacks.isLoaded(code)) {
                            retryDownload()
                        } else show(Page.CATEGORIES)
                    }
                }
            }
        }
    }

    private fun editWatermarkText() {
        val input = EditText(c).apply {
            setSingleLine(true)
            setText(MoonWatermark.text(c))
            setSelection(text.length)
            hint = MoonI18n.tr(c, "如 Moon-Cam，留空只留月牙")
            filters = arrayOf(android.text.InputFilter.LengthFilter(MoonWatermark.MAX_TEXT))
            contentDescription = MoonI18n.tr(c, "签名文字")
            setTextColor(0xfff2f2f2.toInt()); setHintTextColor(0xff8a8a92.toInt()) // 弹窗统一深色面
            isSaveEnabled = false
        }
        android.app.AlertDialog.Builder(c)
            .setTitle(MoonI18n.tr(c, "签名文字"))
            .setMessage(MoonI18n.tr(c, "最多 ${MoonWatermark.MAX_TEXT} 个字，提示词里逐字原样落款。"))
            .setView(input)
            .setPositiveButton(MoonI18n.tr(c, "保存")) { _, _ ->
                MoonWatermark.setText(c, input.text.toString())
                refreshWatermarkRows()
            }
            .setNegativeButton(MoonI18n.tr(c, "取消"), null)
            .show()
    }

    private fun chooseWatermarkCorner() {
        val corners = MoonWatermark.Corner.entries
        android.app.AlertDialog.Builder(c)
            .setTitle(MoonI18n.tr(c, "签名位置"))
            .setItems(corners.map { it.label }.toTypedArray()) { _, which ->
                MoonWatermark.setCorner(c, corners[which])
                refreshWatermarkRows()
            }
            .show()
    }
    val service = Row("自备 API", "code", secondary = "高级 · 使用自己的密钥，不消耗点数")
    val provider = Row(c.getString(R.string.moon_profile_saved), "server")
    val visionProfile = Row(c.getString(R.string.moon_vision_profile_title), "scan", "next")
    val newProfile = Row(c.getString(R.string.moon_profile_add), "plus")
    val verifyProfile = Row(c.getString(R.string.moon_profile_verify), "shield_check")
    val activateProfile = Row(c.getString(R.string.moon_profile_use), "play")
    val useLocal = Row(c.getString(R.string.moon_profile_local), "phone_off")
    val cloudMode = Row("官方冲洗", "cloud", secondary = "无需配置 API，按点数计费")
    val cloudBalance = Row("点数余额", "wallet", secondary = "套餐与用量记录")
    val cloudModel = Row("冲洗方式", "sliders")
    val cloudRecharge = Row("购买点数", "cart", secondary = "支付宝支付")
    val model = Row(c.getString(R.string.moon_profile_model), "cpu")
    val profileAlias = EditText(c).apply {
        setSingleLine(true)
        setHint(R.string.moon_profile_alias)
        contentDescription = c.getString(R.string.moon_profile_alias)
        setTextColor(fg); setHintTextColor(muted)
        isSaveEnabled = false
        setPadding(n(12), n(3), n(12), n(3))
    }
    private val providerConnection = Row(c.getString(R.string.moon_service_connection_status), "wifi", null)
    private val providerVision = Row(c.getString(R.string.moon_service_vision_status), "eye_scan", null)
    private val providerImageEdit = Row(c.getString(R.string.moon_service_image_edit_status), "image_spark", null)

    fun showServiceCapabilityStatus(status: MoonServiceCapabilityStatus,
                                    signal: MoonApiSignal? = null, verifying: Boolean = false) {
        fun label(value: MoonServiceCapabilityStatus.Status) = c.getString(when (value) {
            MoonServiceCapabilityStatus.Status.NOT_APPLICABLE -> R.string.moon_service_status_not_applicable
            MoonServiceCapabilityStatus.Status.NOT_INTEGRATED -> R.string.moon_service_status_not_integrated
            MoonServiceCapabilityStatus.Status.NOT_CONFIGURED -> R.string.moon_service_status_not_configured
            MoonServiceCapabilityStatus.Status.MISSING_WORKSPACE -> R.string.moon_service_status_missing_workspace
            MoonServiceCapabilityStatus.Status.CONNECTION_UNTESTED -> R.string.moon_service_status_connection_untested
            MoonServiceCapabilityStatus.Status.OUTPUT_UNVERIFIED -> R.string.moon_service_status_output_unverified
            MoonServiceCapabilityStatus.Status.CURRENT_CONFIG_SUCCEEDED -> R.string.moon_service_status_current_succeeded
            MoonServiceCapabilityStatus.Status.PAST_CONFIG_SUCCEEDED -> R.string.moon_service_status_past_succeeded
        })
        fun connectionLabel() = when (signal) {
            null, MoonApiSignal.SAVED_ONLY, MoonApiSignal.NOT_TESTED -> label(status.connection)
            MoonApiSignal.NO_FREE_PROBE -> c.getString(R.string.moon_profile_no_probe)
            MoonApiSignal.NETWORK_UNAVAILABLE, MoonApiSignal.TIMEOUT -> c.getString(R.string.moon_profile_network)
            MoonApiSignal.CREDENTIAL_REJECTED -> c.getString(R.string.moon_profile_auth)
            MoonApiSignal.ACCESS_DENIED -> c.getString(R.string.moon_profile_denied)
            MoonApiSignal.MODEL_UNAVAILABLE -> c.getString(R.string.moon_profile_model_unlisted)
            MoonApiSignal.QUOTA_OR_RATE_LIMIT -> c.getString(R.string.moon_profile_quota)
            MoonApiSignal.AUTHENTICATED -> c.getString(R.string.moon_profile_connected)
            MoonApiSignal.REQUESTED_MODEL_LISTED -> c.getString(R.string.moon_profile_model_listed)
            else -> c.getString(R.string.moon_profile_probe_error)
        }
        providerConnection.value(if (verifying) c.getString(R.string.moon_profile_verifying) else connectionLabel())
        verifyProfile.isEnabled = !verifying
        verifyProfile.alpha = if (verifying) .62f else 1f
        verifyProfile.note(if (verifying) "核对中，稍候" else "")
        providerVision.value(label(status.vision))
        providerImageEdit.value(label(status.imageEdit))
        providerImageEdit.note(if (status.imageEdit == MoonServiceCapabilityStatus.Status.PAST_CONFIG_SUCCEEDED)
            c.getString(R.string.moon_service_status_current_not_verified) else "")
    }
    val modern = Row(c.getString(R.string.moon_style_modern), "modern_phone", "radio")
    val retro = Row(c.getString(R.string.moon_style_retro), "retro_style", "radio")
    val day = Row(c.getString(R.string.moon_settings_theme_light), "sun", "radio")
    val night = Row(c.getString(R.string.moon_settings_theme_dark), "moon", "radio")
    val system = Row(c.getString(R.string.moon_settings_theme_system), "auto_theme", "radio")
    val count = Row("生成张数", "stack_images", null)
    val cost = Row("预估费用", "calculator", null)
    val photoDestination = Row(c.getString(R.string.moon_nav_destination), "folder")
    val keepDirectOriginal = Row(c.getString(R.string.moon_save_keep_direct_original), "keep_original",
        secondary = c.getString(R.string.moon_save_keep_direct_original_note))
        .apply { setOnClickListener {
            MoonSaveOptions.setKeepDirectOriginal(c, !MoonSaveOptions.keepDirectOriginal(c))
            refreshSaveOptions()
        } }
    val overwriteOnEdit = Row(c.getString(R.string.moon_save_overwrite_on_edit), "overwrite",
        secondary = c.getString(R.string.moon_save_overwrite_on_edit_note))
        .apply { setOnClickListener {
            MoonSaveOptions.setOverwriteOnEdit(c, !MoonSaveOptions.overwriteOnEdit(c))
            refreshSaveOptions()
        } }

    fun refreshSaveOptions() {
        keepDirectOriginal.value(c.getString(
            if (MoonSaveOptions.keepDirectOriginal(c)) R.string.moon_save_on else R.string.moon_save_off))
        overwriteOnEdit.value(c.getString(
            if (MoonSaveOptions.overwriteOnEdit(c)) R.string.moon_save_on else R.string.moon_save_off))
    }
    private val originalFolder = Row("原片", "raw", trailing = null)
    private val localFolder = Row("本地滤镜成片", "frames", trailing = null)
    private val aiFolder = Row("AI 成片", "ai_photo", trailing = null)
    private val moonPhotoFolder = Row("Moon 独立相册", "moon_album", "radio", "原片、本地滤镜和 AI 成片分开保存")
    private val systemPhotoFolder = Row("系统相机相册", "gallery", "radio", MoonPhotoDestination.SYSTEM_PATH)
    private val customPhotoFolder = Row("自定义文件夹", "folder_plus", "next")
    private var requestCustomPhotoFolder: (() -> Unit)? = null

    fun showPhotoDestinationOptions(onChooseCustom: () -> Unit) {
        requestCustomPhotoFolder = onChooseCustom
        show(Page.PHOTO_DESTINATION)
    }

    fun refreshPhotoDestination() {
        val active = MoonPhotoDestination.choice(c)
        val missingGrant = MoonPhotoDestination.activeGrantMissing(c)
        photoDestination.note(if (missingGrant) "自定义文件夹需要重新授权" else active.label)
        listOf(
            originalFolder to GalleryPaths.Kind.ORIGINAL,
            localFolder to GalleryPaths.Kind.LOCAL,
            aiFolder to GalleryPaths.Kind.AI
        ).forEach { (row, kind) -> row.note(MoonPhotoDestination.shownPath(c, kind)) }
        moonPhotoFolder.mark(if (active == MoonPhotoDestination.Choice.MOON) "radio_on" else "radio")
        systemPhotoFolder.mark(if (active == MoonPhotoDestination.Choice.SYSTEM) "radio_on" else "radio")
        moonPhotoFolder.selectionState(active == MoonPhotoDestination.Choice.MOON)
        systemPhotoFolder.selectionState(active == MoonPhotoDestination.Choice.SYSTEM)
        customPhotoFolder.selectionState(active == MoonPhotoDestination.Choice.CUSTOM, missingGrant)
        customPhotoFolder.mark(if (active == MoonPhotoDestination.Choice.CUSTOM && !missingGrant) "radio_on" else "next")
        customPhotoFolder.note(
            when {
                missingGrant -> "授权失效，点此重新选择"
                active == MoonPhotoDestination.Choice.CUSTOM -> MoonPhotoDestination.shownPath(c, GalleryPaths.Kind.ORIGINAL)
                else -> "打开文件夹选择器，可选 DCIM 或 Pictures 下的子文件夹"
            }
        )
    }
    val apiKey = EditText(c).apply {
        setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        setTextColor(fg); setHintTextColor(muted); textSize = 13f
        background = null
        contentDescription = MoonI18n.tr(c, "API 密钥")
        setPadding(n(12), n(3), n(3), n(3))
    }
    private val eye = ImageView(c).apply {
        contentDescription = MoonI18n.tr(c, "显示密钥"); setImageDrawable(line("eye")); setPadding(n(13), n(13), n(13), n(13))
        isFocusable = true
        setOnClickListener {
            val wasHidden = apiKey.transformationMethod is PasswordTransformationMethod
            apiKey.transformationMethod = if (wasHidden) null else PasswordTransformationMethod.getInstance()
            apiKey.setSelection(apiKey.length())
            contentDescription = MoonI18n.tr(c, if (wasHidden) "隐藏密钥" else "显示密钥")
        }
    }
    val workspaceId = EditText(c).apply {
        setSingleLine(true)
        hint = MoonI18n.tr(c, "百炼业务空间 ID（北京）")
        contentDescription = MoonI18n.tr(c, "阿里云北京业务空间 ID")
        setTextColor(fg)
        setHintTextColor(muted)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        isSaveEnabled = false
        visibility = View.GONE
    }
    private val credentialsTitle = text(MoonI18n.tr(c, "凭据"), 13f, true)
    private val credentialsLabel = Row("API 密钥", "key", null)
    private val officialProviderLink = Row("", "globe_link")
    private val officialBillingLink = Row("开通或管理 API 额度", "card", secondary = "在服务商官网操作")
    private val credentialCard = column().apply {
        background = panel()
        addView(profileAlias, LinearLayout.LayoutParams(-1, n(54)))
        addView(model)
        addView(credentialsLabel)
        addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(apiKey, LinearLayout.LayoutParams(0, n(48), 1f))
            addView(eye, LinearLayout.LayoutParams(n(48), n(48)))
        })
        addView(workspaceId, LinearLayout.LayoutParams(-1, n(52)))
        addView(officialProviderLink)
        addView(officialBillingLink)
    }
    val credentialBlock = column().apply {
        addView(credentialsTitle, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = n(8) })
        addView(credentialCard)
    }
    fun showOfficialProviderHelp(help: MoonProviderHelp?, onOpen: (String) -> Unit) {
        officialProviderLink.visibility = if (help != null) View.VISIBLE else View.GONE
        officialProviderLink.label(help?.label.orEmpty())
        officialProviderLink.note(help?.note.orEmpty())
        officialProviderLink.setOnClickListener(if (help == null) null else View.OnClickListener { onOpen(help.url) })
        val billing = help?.billing
        officialBillingLink.visibility = if (billing != null) View.VISIBLE else View.GONE
        officialBillingLink.setOnClickListener(if (billing == null) null else View.OnClickListener { onOpen(billing) })
    }
    val save = Row(c.getString(R.string.moon_profile_save), "save", "next")
    val clear = Row(c.getString(R.string.moon_profile_remove), "trash", "next")

    var page = Page.HOME
        private set

    // The initial HOME render runs inside the constructor, so every field
    // renderAccount() touches must be initialized before the init block.
    private val offsets = mutableMapOf<Page, Int>()
    private var accountBusy = false
    private var showResetPassword = false
    // 重发验证码冷却截止时间（毫秒），服务器限频 60 秒，按钮同步倒计时。
    private var resendCooldownUntil = 0L
    private val accountDrafts = mutableMapOf<String, String>()
    private val opticalArt = optical.art()
    private val styleSwitch = Segments(listOf(c.getString(R.string.moon_style_modern), c.getString(R.string.moon_style_retro))) { if (it == 0) modern.performClick() else retro.performClick() }
    private val themeSwitch = Segments(listOf(c.getString(R.string.moon_settings_theme_system), c.getString(R.string.moon_settings_theme_light), c.getString(R.string.moon_settings_theme_dark))) {
        listOf(system, day, night)[it].performClick()
    }
    private fun settingSection(label: String, control: View, narrow: Boolean) {
        // The cached control stays inside its old wrapper after the page is cleared.
        (control.parent as? ViewGroup)?.removeView(control)
        heading(label)
        add(LinearLayout(c).apply {
            addView(control, LinearLayout.LayoutParams(0, -2, if (narrow) 2f else 3f))
            if (narrow) addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        }, 10)
    }
    private fun opticalRows(vararg rows: Row, gap: Int = 8) {
        val frame = column().apply { background = panel(); clipToOutline = true }
        rows.forEachIndexed { index, row ->
            (row.parent as? ViewGroup)?.removeView(row)
            if (index > 0) frame.addView(View(c).apply { setBackgroundColor(cardStroke) },
                LinearLayout.LayoutParams(-1, 1).also { it.marginStart = n(53); it.marginEnd = n(12) })
            frame.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        add(frame, gap)
    }
    var serviceBackPage: Page = Page.HOME
        private set

    init {
        header.apply {
            setPadding(n(10), 0, n(18), 0)
            addView(back, LinearLayout.LayoutParams(n(48), n(48)))
            addView(title, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = n(8) })
        }
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true)
        root.addView(header, LinearLayout.LayoutParams(-1, n(62)))
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        host.setBackgroundColor(optical.base)
        host.addView(opticalArt, FrameLayout.LayoutParams(-1, -1))
        host.addView(root, FrameLayout.LayoutParams(-1, -1))
        // 沉浸式顶部（Otto 2026-12-22）：背景图铺到物理顶边，不在「设置」
        // 上方留一条纯色带；标题与内容靠 root 的 insets 内边距避开
        // 状态栏/挖孔/手势条。host 本身不再被 MainActivity 加 padding。
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(host)
        show(Page.HOME)
    }

    private fun add(v: View, gap: Int = 0) {
        (v.parent as? LinearLayout)?.removeView(v)
        body.addView(v, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(gap) })
    }

    private fun heading(s: String) {
        val label = text(s, 12f, true).apply {
            typeface = optical.heading; letterSpacing = .14f
        }
        androidx.core.view.ViewCompat.setAccessibilityHeading(label, true)
        val rowLayout = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        rowLayout.addView(View(c).apply { background = rounded(accent, 1) },
            LinearLayout.LayoutParams(n(2), n(12)).also { it.marginEnd = n(8) })
        rowLayout.addView(label)
        add(rowLayout, 24)
    }

    private fun group(caption: String?, vararg rows: Row, gap: Int = 8) {
        if (caption != null) heading(caption)
        val frame = column().apply {
            background = panel(); clipToOutline = true
        }
        rows.forEachIndexed { index, row ->
            (row.parent as? LinearLayout)?.removeView(row)
            if (index > 0 && row !== ultra) frame.addView(View(c).apply { setBackgroundColor(cardStroke) },
                LinearLayout.LayoutParams(-1, 1).also { it.marginStart = n(53); it.marginEnd = n(12) })
            frame.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        add(frame, gap)
    }

    fun captureState(title: String, detail: String) {
        state.value("")
        // The dynamic status stays readable even on narrow screens.
        state.note(detail)
        state.getChildAt(1).let { ((it as LinearLayout).getChildAt(0) as TextView).text = title }
    }

    fun theme(choice: MoonAppearance.Choice) {
        appearance.value(choice.label)
        themeSwitch.select(listOf(MoonAppearance.Choice.SYSTEM, MoonAppearance.Choice.DAY, MoonAppearance.Choice.NIGHT).indexOf(choice), true)
        listOf(day, night, system).zip(MoonAppearance.Choice.entries).forEach { (row, option) ->
            row.mark(if (choice == option) "radio_on" else "radio")
            row.isSelected = choice == option
        }
    }

    fun scrollPosition() = scroll.scrollY
    fun restoreScroll(y: Int) { scroll.post { scroll.scrollTo(0, y) } }
    fun cameraStyle(isRetro: Boolean) {
        styleSwitch.select(if (isRetro) 1 else 0, true)
        modern.mark(if (isRetro) "radio" else "radio_on")
        retro.mark(if (isRetro) "radio_on" else "radio")
        modern.isSelected = !isRetro
        retro.isSelected = isRetro
    }

    fun settingsInk(secondary: Boolean = false) = if (secondary) muted else fg

    fun selectedRetroBody(body: RetroCameraBody) {
        retroBodyPage.value(body.plate)
        retroBodyRows.forEach { (model, row) ->
            row.mark(if (model == body) "radio_on" else "radio")
            row.isSelected = model == body
        }
    }

    private data class Topic(
        val id: String, val section: Int, val title: Int, val answer: Int,
        val words: String, val tags: Set<String>, val guide: String? = null,
        val deepLink: Page? = null
    )
    // One topic per question, grouped by task. Variant differences live in this
    // list itself, so no entry can link to a page the build does not have.
    private val topicsAll = listOf(
        Topic("first_shot", R.string.moon_help2_group_shoot, R.string.moon_help2_first_shot_q, R.string.moon_help2_first_shot_a, "先拍一张 离线 快门 原片存哪 first photo offline", setOf("原片", "拍摄")),
        Topic("director", R.string.moon_help2_group_shoot, R.string.moon_help2_director_q, R.string.moon_help2_director_a, "导演 构图 参考图 站姿 模板 实用线 director composition", setOf("拍摄", "导演"), guide = "director"),
        Topic("gesture", R.string.moon_help2_group_shoot, R.string.moon_help2_gesture_q, R.string.moon_help2_gesture_a, "箭头 手势 滤镜 上滑 下滑 横滑 横拍 抓拍 gesture swipe", setOf("拍摄", "滤镜"), guide = "gestures"),
        Topic("filters", R.string.moon_help2_group_shoot, R.string.moon_help2_filters_q, R.string.moon_help2_filters_a, "离线 滤镜 联网 上传 offline filter", setOf("滤镜", "原片", "隐私")),
        Topic("video", R.string.moon_help2_group_shoot, R.string.moon_help2_video_q, R.string.moon_help2_video_a, "录像 视频 帧率 清晰度 防抖 麦克风 没声音 无声 video sound", setOf("拍摄", "录像")),
        Topic("shutter", R.string.moon_help2_group_shoot, R.string.moon_help2_shutter_q, R.string.moon_help2_shutter_a, "快门 黑屏 镜头 权限 存储 倍率 变焦 分辨率 shutter zoom", setOf("拍摄", "故障")),
        Topic("develop", R.string.moon_help2_group_develop, R.string.moon_help2_develop_q, R.string.moon_help2_develop_a, "冲洗 官方 账号 点数 发送 确认 Agent 回传 归档 外部 develop", setOf("冲洗", "点数", "原片"), deepLink = Page.DEVELOP),
        Topic("vs_api", R.string.moon_help2_group_develop, R.string.moon_help2_vs_api_q, R.string.moon_help2_vs_api_a, "官方 自备 API 区别 密钥 official api", setOf("冲洗", "API", "点数"), deepLink = Page.SERVICE),
        Topic("results", R.string.moon_help2_group_develop, R.string.moon_help2_results_q, R.string.moon_help2_results_a, "成片 结果 找不到 排队 暂停 对比 results compare", setOf("成片", "原片")),
        Topic("edit", R.string.moon_help2_group_develop, R.string.moon_help2_edit_q, R.string.moon_help2_edit_a, "继续改 二次生成 原图换方案 改当前成片 edit result", setOf("成片", "原片", "方案")),
        Topic("library_find", R.string.moon_help2_group_library, R.string.moon_help2_library_find_q, R.string.moon_help2_library_find_a, "方案库 分类 搜索 刷新 提示词库 library search refresh", setOf("方案")),
        Topic("import_prompt", R.string.moon_help2_group_library, R.string.moon_help2_import_q, R.string.moon_help2_import_a, "导入 提示词 自定义 桌面 快捷 粘贴 参考图 反推 import prompt", setOf("方案", "提示词")),
        Topic("personal", R.string.moon_help2_group_library, R.string.moon_help2_personal_q, R.string.moon_help2_personal_a, "我的提示词 存哪 换机 同步 导出 personal prompts", setOf("方案", "提示词", "账号")),
        Topic("favorites", R.string.moon_help2_group_library, R.string.moon_help2_favorites_q, R.string.moon_help2_favorites_a, "收藏 星标 封面 favorites cover", setOf("方案", "成片")),
        Topic("account_create", R.string.moon_help2_group_account, R.string.moon_help2_account_create_q, R.string.moon_help2_account_create_a, "创建账号 登录 注册 邮箱 密码 account sign in", setOf("账号", "点数"), deepLink = Page.ACCOUNT),
        Topic("account_code", R.string.moon_help2_group_account, R.string.moon_help2_account_code_q, R.string.moon_help2_account_code_a, "验证码 收不到 垃圾箱 重发 code email", setOf("账号", "故障"), deepLink = Page.ACCOUNT),
        Topic("account_restore", R.string.moon_help2_group_account, R.string.moon_help2_account_restore_q, R.string.moon_help2_account_restore_a, "换设备 重装 恢复 同步 restore new phone", setOf("账号", "点数", "方案"), deepLink = Page.ACCOUNT),
        Topic("api_config", R.string.moon_help2_group_account, R.string.moon_help2_api_config_q, R.string.moon_help2_api_config_a, "自备 API 配置 密钥 阿里云 百炼 工作空间 服务商 api key", setOf("API", "冲洗"), deepLink = Page.SERVICE),
        Topic("privacy", R.string.moon_help2_group_trouble, R.string.moon_help2_privacy_q, R.string.moon_help2_privacy_a, "隐私 上传 定位 保留 72小时 privacy upload", setOf("隐私", "原片", "冲洗"), deepLink = Page.PRIVACY),
        Topic("telemetry", R.string.moon_help2_group_trouble, R.string.moon_help2_telemetry_q, R.string.moon_help2_telemetry_a, "匿名 上报 关闭 错误日志 用量计数 telemetry reporting", setOf("隐私", "故障"), deepLink = Page.ABOUT),
        Topic("crash", R.string.moon_help2_group_trouble, R.string.moon_help2_crash_q, R.string.moon_help2_crash_a, "闪退 卡住 报错 错误报告 重试 crash stuck", setOf("故障", "冲洗")),
        Topic("local_photo", R.string.moon_help2_group_trouble, R.string.moon_help2_local_photo_q, R.string.moon_help2_local_photo_a, "本机照片 导入 系统照片 权限 local photo permission", setOf("原片", "隐私")),
        Topic("update", R.string.moon_help2_group_trouble, R.string.moon_help2_update_q, R.string.moon_help2_update_a, "更新 版本 反馈 邮件 报错 update feedback", setOf("故障")),
    )
    // Play channel: no off-Play payment help (Alipay buy / paid-missing).
    private val topics get() = if (BuildConfig.PLAY_BUILD)
        topicsAll.filter { it.id !in setOf("points_buy", "points_missing") } else topicsAll
    private var helpQuery = ""
    private val helpHaystacks = HashMap<Int, String>()
    private var helpRenderRunnable: Runnable? = null
    private companion object { val WHITESPACE_REGEX = Regex("\\s+") }
    private var helpTopic = topics.first()
    private var helpOffset = 0
    private var helpDeepLinkReturn = false
    internal data class HelpNavigation(val query: String, val topicTitle: String, val listOffset: Int, val viaApiIntro: Boolean)

    fun currentHelpNavigation() = HelpNavigation(helpQuery, helpTopic.id, helpOffset, false)

    fun restoreHelpNavigation(query: String?, topicTitle: String?, listOffset: Int, viaApiIntro: Boolean) {
        helpQuery = query.orEmpty()
        helpTopic = topics.firstOrNull { it.id == topicTitle || c.getString(it.title) == topicTitle } ?: topics.first()
        helpOffset = listOffset.coerceAtLeast(0)
    }
    fun answerBackPage() = Page.HELP

    /** True once after a help deep link, so back returns to the answer. */
    fun consumeHelpDeepLinkReturn(): Boolean {
        val value = helpDeepLinkReturn
        helpDeepLinkReturn = false
        return value
    }

    private fun helpLink(topic: Topic, showSection: Boolean): Row = Row(
        c.getString(topic.title), helpTopicIcon(topic.id),
        secondary = if (showSection) c.getString(topic.section) else null
    ).apply {
        setOnClickListener { openHelpTopic(topic) }
    }

    private fun openHelpTopic(topic: Topic) {
        helpTopic = topic
        helpOffset = scroll.scrollY
        show(Page.HELP_ANSWER)
    }

    private fun helpStatusRow(): Row = if (MoonAccount.isLoggedIn(c)) {
        Row(c.getString(R.string.moon_help2_status_points), "points_status",
            secondary = c.getString(R.string.moon_help2_status_points_sub)).apply {
            setOnClickListener { show(Page.CLOUD) }
        }
    } else {
        Row(c.getString(R.string.moon_help2_status_create), "user_spark",
            secondary = c.getString(R.string.moon_help2_status_create_sub)).apply {
            setOnClickListener { show(Page.ACCOUNT) }
        }
    }

    private fun renderHelp() {
        val input = android.widget.EditText(c).apply {
            setSingleLine(true)
            textSize = 14f
            setTextColor(fg)
            setHintTextColor(muted)
            hint = c.getString(R.string.moon_help2_hint)
            contentDescription = c.getString(R.string.moon_help_search)
            background = panel()
            setPadding(n(14), 0, n(14), 0)
            minimumHeight = n(52)
            setText(helpQuery)
        }
        add(input, 12)
        val results = column()
        add(results, 8)
        fun divider() = View(c).apply { setBackgroundColor(edge) }
        fun insert(caption: String, rows: List<Topic>, showSection: Boolean) {
            val label = text(caption, 13f, true)
            label.letterSpacing = .08f
            androidx.core.view.ViewCompat.setAccessibilityHeading(label, true)
            results.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = n(16); bottomMargin = n(4) })
            rows.forEach {
                results.addView(helpLink(it, showSection))
                results.addView(divider(), LinearLayout.LayoutParams(-1, 1))
            }
        }
        fun render(query: String) {
            results.removeAllViews()
            if (query.isBlank()) {
                results.addView(helpStatusRow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = n(6) })
                results.addView(divider(), LinearLayout.LayoutParams(-1, 1))
                results.addView(Row(c.getString(R.string.moon_help2_replay), "play_circle",
                    secondary = c.getString(R.string.moon_help2_replay_sub)).apply {
                    setOnClickListener { onReplayIntro?.invoke() }
                }, LinearLayout.LayoutParams(-1, -2))
                results.addView(divider(), LinearLayout.LayoutParams(-1, 1))
                topics.groupBy { it.section }.forEach { (section, entries) ->
                    insert(c.getString(section), entries, showSection = false)
                }
            } else {
                val terms = query.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                val matches = topics.filter { q ->
                    val haystack = helpHaystacks.getOrPut(q.title) {
                        "${c.getString(q.title)} ${c.getString(q.section)} ${q.words} ${c.getString(q.answer)}"
                    }
                    terms.all { haystack.contains(it, true) }
                }
                if (matches.isEmpty()) results.addView(text(c.getString(R.string.moon_help2_no_results), 14f, true))
                else insert(c.getString(R.string.moon_help2_results_header), matches, showSection = true)
            }
        }
        render(helpQuery)
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                helpQuery = s?.toString().orEmpty()
                input.removeCallbacks(helpRenderRunnable)
                helpRenderRunnable = Runnable { render(helpQuery) }
                input.postDelayed(helpRenderRunnable, 150)
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
    }

    private fun renderHelpAnswer() {
        heading(c.getString(helpTopic.section))
        add(text(c.getString(helpTopic.title), 24f).apply { typeface = optical.heading }, 8)
        add(text(c.getString(helpTopic.answer), 16f).apply { setLineSpacing(n(5).toFloat(), 1f) }, 14)
        helpTopic.guide?.let(::renderCaptureCards)
        helpTopic.deepLink?.let { target ->
            group(null, Row(c.getString(R.string.moon_help2_goto), "link_arrow").apply {
                setOnClickListener {
                    helpDeepLinkReturn = true
                    show(target)
                }
            })
        }
        val related = (topics.filter { it.section == helpTopic.section && it != helpTopic } +
            topics.filter { it.section != helpTopic.section && it.tags.intersect(helpTopic.tags).isNotEmpty() })
            .distinct().take(3)
        if (related.isNotEmpty()) {
            group(c.getString(R.string.moon_help2_related), *related.map { topic ->
                Row(c.getString(topic.title), helpTopicIcon(topic.id)).apply {
                    setOnClickListener { openHelpTopic(topic); restoreScroll(0) }
                }
            }.toTypedArray())
        }
    }

    private fun renderCaptureCards(groupKey: String): Int {
        val base = "help-captures/$groupKey"
        val shots = runCatching { c.assets.list(base).orEmpty() }.getOrDefault(emptyArray())
            .filter { it.matches(Regex("""[0-9]{2}-[a-z0-9-]+[.]jpg""")) }.sorted()
        var count = 0
        shots.forEach { shot ->
            val meta = runCatching {
                c.assets.open("$base/${shot.removeSuffix(".jpg")}.json").bufferedReader().use {
                    org.json.JSONObject(it.readText())
                }
            }.getOrNull() ?: return@forEach
            val idx = meta.optInt("index", 0)
            val title = meta.optString("title").trim()
            val detail = meta.optString("detail").trim()
            val focus = meta.optJSONArray("focus") ?: return@forEach
            val crop = meta.optJSONArray("crop") ?: return@forEach
            if (idx !in 1..20 || title.isBlank() || detail.isBlank() || focus.length() != 4 || crop.length() != 2) return@forEach
            val (left, top, right, bottom) = List(4) { focus.optDouble(it).toFloat() }
            val y0 = crop.optDouble(0).toFloat()
            val y1 = crop.optDouble(1).toFloat()
            if (!((left in 0f..1f) && (right in 0f..1f) && left < right &&
                        (y0 in 0f..1f) && (y1 in 0f..1f) && y0 <= top && top < bottom && bottom <= y1)) return@forEach
            val image = runCatching {
                c.assets.open("$base/$shot").use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull() ?: return@forEach
            val trimmedTop = (y0 * image.height).roundToInt().coerceIn(0, image.height - 1)
            val trimmedBottom = (y1 * image.height).roundToInt().coerceIn(trimmedTop + 1, image.height)
            val imageHeight = trimmedBottom - trimmedTop
            val excerpt = android.graphics.Bitmap.createBitmap(image, 0, trimmedTop, image.width, imageHeight)
            val target = android.graphics.RectF(left, (top * image.height - trimmedTop) / imageHeight,
                right, (bottom * image.height - trimmedTop) / imageHeight)
            if (excerpt !== image) image.recycle()
            if (count++ == 0) heading(MoonI18n.tr(c, "实际操作"))
            val guideCard = column().apply {
                background = GradientDrawable().apply {
                    cornerRadius = n(16).toFloat()
                    setColor(optical.surface)
                }
                clipToOutline = true
            }
            guideCard.addView(MoonGuideImage(c, target).apply {
                setImageBitmap(excerpt)
                contentDescription = c.getString(R.string.moon_help_image_description, idx, title)
            }, LinearLayout.LayoutParams(-1, -2))
            guideCard.addView(View(c).apply { setBackgroundColor(edge) },
                LinearLayout.LayoutParams(-1, n(1)))
            val instruction = column().apply { setPadding(n(17), n(15), n(17), n(17)) }
            val eyebrow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
            eyebrow.addView(text(idx.toString().padStart(2, '0'), 11f).apply {
                setPadding(n(6), n(3), n(6), n(3))
                setTextColor(optical.selectedInk)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = n(4).toFloat()
                    setColor(violet)
                }
            })
            eyebrow.addView(text(c.getString(R.string.moon_help_instructions), 12f).apply {
                setTextColor(muted)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                letterSpacing = .08f
            }, LinearLayout.LayoutParams(-2, -2).also { it.marginStart = n(8) })
            instruction.addView(eyebrow)
            instruction.addView(text(title, 21f).apply {
                setTextColor(fg)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(7) })
            instruction.addView(text(detail, 14f).apply {
                setTextColor(muted)
                setLineSpacing(n(4).toFloat(), 1f)
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(5) })
            guideCard.addView(instruction, LinearLayout.LayoutParams(-1, -2))
            add(guideCard, 13)
        }
        return count
    }

    private var selectedPack = 1
    private var cloudRefreshing = false
    private var cloudLedgerFilter = 0 // 0 全部 1 扣点 2 退点 3 赠送
    private var rechargeOrders: List<MoonAccount.Order>? = null
    private var rechargeError: String? = null

    private var lastAccountRefreshAt = 0L

    private fun refreshCloudPage(quiet: Boolean = false) {
        if (cloudRefreshing) return
        cloudRefreshing = true
        lastAccountRefreshAt = System.currentTimeMillis()
        val accountAtStart = MoonAccount.email(c)
        Thread {
            // 已登录走账号接口：同时刷新 email_verified 与点数缓存，
            // 后台手动通过验证后进设置页即可同步，不再停留在验证码 UI。
            val result = runCatching {
                if (MoonAccount.isLoggedIn(c)) MoonAccount.fetchBalance(c)
                else MoonCloud.fetchBalance(c)
            }
            // A refresh started under account A must not land its orders or
            // balance cache on account B after a logout/login in between.
            if (MoonAccount.isLoggedIn(c) && MoonAccount.email(c) == accountAtStart) {
                runCatching { MoonAccount.orders(c) }
                    .onSuccess {
                        if (MoonAccount.email(c) == accountAtStart) {
                            rechargeOrders = it; rechargeError = null
                        }
                    }
                    .onFailure {
                        if (MoonAccount.email(c) == accountAtStart)
                            rechargeError = it.message ?: "没查到充值记录。"
                    }
            }
            root.post {
                cloudRefreshing = false
                // Stamp completion too: a slow (>10s) refresh re-rendering the
                // page must not immediately trigger the next refresh forever.
                lastAccountRefreshAt = System.currentTimeMillis()
                val sessionDead = result.exceptionOrNull() is MoonCloud.AuthExpiredException &&
                    MoonAccount.isLoggedIn(c) && MoonAccount.email(c) == accountAtStart
                if (sessionDead) {
                    MoonAccount.logout(c)
                    rechargeOrders = null; rechargeError = null
                }
                show(page)
                result.onFailure {
                    when {
                        sessionDead -> Toast.makeText(c,
                            MoonI18n.tr(c, "登录过期了，已退出。重新登录后点数还在账号里。"), Toast.LENGTH_LONG).show()
                        it is MoonCloud.AuthExpiredException -> onCloudAuthExpired?.invoke()
                        !quiet -> Toast.makeText(c, MoonI18n.tr(c, it.message ?: "未能查询点数，请检查网络。"), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }


    private fun accountButton(label: String, action: () -> Unit) =
        text(if (accountBusy) "$label…" else label, 14f).apply {
        setTextColor(accentInk)
        gravity = Gravity.CENTER
        minHeight = n(50)
        alpha = if (accountBusy) .55f else 1f
        isEnabled = !accountBusy
        contentDescription = if (accountBusy) MoonI18n.tr(c, "$label，处理中，稍候") else MoonI18n.tr(c, label)
        background = pressable(rounded(accent, 14))
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun accountField(hint: String, password: Boolean, numeric: Boolean = false) = EditText(c).apply {
        accountDrafts[hint]?.let { setText(it); setSelection(it.length) }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {
                accountDrafts[hint] = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        setSingleLine(true)
        setHint(hint)
        contentDescription = hint
        setTextColor(fg); setHintTextColor(muted)
        isSaveEnabled = false
        inputType = when {
            numeric -> InputType.TYPE_CLASS_NUMBER
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        if (password) transformationMethod = PasswordTransformationMethod.getInstance()
        setPadding(n(14), n(10), n(14), n(10))
        background = panel()
    }

    private fun runAccount(onSuccess: (String) -> Unit = {}, task: () -> String) {
        if (accountBusy) return
        accountBusy = true
        show(page)
        Thread {
            val result = runCatching(task)
            root.post {
                accountBusy = false
                if (result.isSuccess) onSuccess(result.getOrThrow())
                show(page)
                Toast.makeText(c, MoonI18n.tr(c, result.getOrElse { it.message ?: "未完成，请稍后再试。" }), Toast.LENGTH_LONG).show()
                if (result.isSuccess) refreshCloudPage()
            }
        }.start()
    }

    private fun renderAccount() {
        heading(MoonI18n.t(c, "登录 Moon-Cam", "Sign in to Moon-Cam"))
        val card = column().apply {
            background = panel(); clipToOutline = true
            setPadding(n(20), n(18), n(20), n(18))
        }
        val email = MoonAccount.email(c)
        if (!MoonAccount.isLoggedIn(c) || email == null) {
            card.addView(text(MoonI18n.t(c, "本地胶片无需登录。登录后配方与点数随账号保留；新账号邮箱确认后发 10 点体验额度，同一设备只发一次。", "Local film needs no account. Sign in to keep recipes and credits with your account; new accounts get 10 welcome credits after email confirmation, once per device."), 14f, true)
                .apply { setLineSpacing(n(3).toFloat(), 1f) })
            val emailField = accountField(MoonI18n.t(c, "邮箱", "Email"), false)
            val passwordField = accountField(MoonI18n.t(c, "密码（至少 6 位）", "Password (6+ characters)"), true)
            card.addView(emailField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
            card.addView(passwordField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
            val buttons = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            buttons.addView(accountButton(if (accountBusy) MoonI18n.t(c, "处理中", "Working…") else MoonI18n.t(c, "登录", "Sign in")) {
                runAccount {
                    val points = MoonAccount.login(c, emailField.text.toString(), passwordField.text.toString())
                    MoonPromptSync.syncNow(c)
                    "已登录。余额 $points 点。"
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginEnd = n(8) })
            buttons.addView(accountButton(MoonI18n.t(c, "创建账号", "Create account")) {
                runAccount(onSuccess = { message ->
                    if (!MoonAccount.emailVerified(c) && message.contains("验证码已发"))
                        resendCooldownUntil = System.currentTimeMillis() + 60_000
                }) {
                    val message = MoonAccount.register(c, emailField.text.toString(), passwordField.text.toString())
                    MoonPromptSync.syncNow(c)
                    message
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = n(8) })
            card.addView(buttons, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
            card.addView(accountButton(if (showResetPassword) MoonI18n.t(c, "收起找回密码", "Hide password reset") else MoonI18n.t(c, "忘记密码", "Forgot password")) {
                showResetPassword = !showResetPassword; show(page)
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
            if (showResetPassword) {
                val resetCodeField = accountField("邮箱验证码（6 位）", false, numeric = true)
                val newPasswordField = accountField("新密码（至少 6 位）", true)
                card.addView(text(MoonI18n.tr(c, "验证码发到上面填的邮箱，10 分钟内有效。"), 13f, true),
                    LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                card.addView(accountButton(MoonI18n.tr(c, "发送验证码")) {
                    runAccount { MoonAccount.sendResetCode(emailField.text.toString()) }
                }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                card.addView(resetCodeField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                card.addView(newPasswordField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                card.addView(accountButton(MoonI18n.tr(c, "重设密码")) {
                    runAccount {
                        val message = MoonAccount.resetPassword(emailField.text.toString(),
                            resetCodeField.text.toString(), newPasswordField.text.toString())
                        showResetPassword = false
                        message
                    }
                }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
            }
        } else {
            card.addView(text(email, 17f))
            card.addView(text(MoonCloud.cachedPoints(c)?.let { "剩余 $it 点" } ?: "点数未查询", 15f, true)
                .apply { typeface = android.graphics.Typeface.MONOSPACE },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(4) })
            card.addView(text(MoonI18n.t(c, "点数与提示词方案随账号保存。登录、启动与配方变更后自动同步；两边改了同一套时两份都保留，不覆盖。", "Credits and recipes are saved with your account and sync automatically. If both sides changed the same recipe, both copies are kept."),
                13f, true).apply { setLineSpacing(n(3).toFloat(), 1f) },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
            card.addView(text(MoonPromptSync.statusText(c), 13f, true),
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
            if (!MoonAccount.emailVerified(c)) {
                card.addView(text(MoonI18n.tr(c, "验证码已发到 $email，请去邮箱查看，填到下面确认。没收到看一下垃圾箱。确认后 10 点到账，验证码 10 分钟内有效。"),
                    13f, true).apply { setLineSpacing(n(3).toFloat(), 1f) },
                    LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                val codeField = accountField("邮箱验证码（6 位）", false, numeric = true)
                card.addView(codeField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
                val verifyButtons = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                verifyButtons.addView(accountButton(MoonI18n.tr(c, "确认邮箱")) {
                    runAccount { MoonAccount.verifyEmail(c, codeField.text.toString()) }
                }, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginEnd = n(8) })
                val cooldownLeft = ((resendCooldownUntil - System.currentTimeMillis() + 999) / 1000).toInt()
                val resendButton = accountButton(
                    if (cooldownLeft > 0) "重发验证码（${cooldownLeft} 秒）" else "重发验证码") {
                    if (System.currentTimeMillis() >= resendCooldownUntil) {
                        runAccount(onSuccess = { message ->
                            if (message.contains("验证码已发"))
                                resendCooldownUntil = System.currentTimeMillis() + 60_000
                        }) {
                            MoonAccount.sendVerifyCode(c)
                        }
                    }
                }
                if (cooldownLeft > 0) {
                    resendButton.isEnabled = false
                    resendButton.alpha = .55f
                    // 倒计时每秒刷新按钮文案，到 0 恢复可点；按钮已离屏则停。
                    lateinit var tick: Runnable
                    tick = Runnable {
                        if (resendButton.parent == null) return@Runnable
                        val left = ((resendCooldownUntil - System.currentTimeMillis() + 999) / 1000).toInt()
                        if (left > 0) {
                            resendButton.text = MoonI18n.tr(c, "重发验证码（${left} 秒）")
                            resendButton.postDelayed(tick, 1000)
                        } else {
                            resendButton.text = MoonI18n.tr(c, "重发验证码")
                            resendButton.isEnabled = !accountBusy
                            resendButton.alpha = if (accountBusy) .55f else 1f
                        }
                    }
                    resendButton.postDelayed(tick, 1000)
                }
                verifyButtons.addView(resendButton,
                    LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = n(8) })
                card.addView(verifyButtons, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
            }
            card.addView(accountButton(if (accountBusy) MoonI18n.t(c, "同步中", "Syncing…") else MoonI18n.t(c, "立即同步配方", "Sync recipes now")) {
                runAccount {
                    val result = MoonPromptSync.syncBlocking(c)
                    "同步完成。账号与本机共 ${result.mergedCount} 套，新合并 ${result.addedFromAccount} 套。"
                }
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
            card.addView(accountButton(MoonI18n.t(c, "退出登录", "Sign out")) {
                MoonAccount.logout(c)
                rechargeOrders = null; rechargeError = null
                accountDrafts.clear()
                Toast.makeText(c, MoonI18n.tr(c, "已退出。点数与方案仍保存在账号中。"), Toast.LENGTH_LONG).show()
                show(page)
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
            card.addView(accountButton(MoonI18n.t(c, "删除账号", "Delete account")) {
                val pwField = accountField(MoonI18n.t(c, "输入密码确认删除", "Enter password to confirm"), true)
                val box = column().apply { setPadding(n(20), n(8), n(20), n(4)) }
                box.addView(text(MoonI18n.t(c,
                    "删除后账号、剩余点数、冲洗任务、服务器成片与同步配方全部删除，不可恢复。本机已保存的照片不受影响。",
                    "Your account, remaining credits, developing tasks, server results and synced recipes will be permanently deleted. Photos saved on this device are not touched."), 13f, true))
                box.addView(pwField, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
                android.app.AlertDialog.Builder(c)
                    .setTitle(MoonI18n.t(c, "删除账号？", "Delete account?"))
                    .setView(box)
                    .setNegativeButton(MoonI18n.t(c, "取消", "Cancel"), null)
                    .setPositiveButton(MoonI18n.t(c, "永久删除", "Delete permanently")) { _, _ ->
                        runAccount {
                            MoonAccount.deleteAccount(c, pwField.text.toString())
                            rechargeOrders = null; rechargeError = null; accountDrafts.clear()
                            MoonI18n.t(c, "账号已删除。", "Your account has been deleted.")
                        }
                    }.show()
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
        }
        add(card, 12)
    }


    private var rechargeCreating = false

    private fun startRecharge(packPoints: Int) {
        if (rechargeCreating) {
            Toast.makeText(c, MoonI18n.tr(c, "订单正在创建，稍候。"), Toast.LENGTH_SHORT).show()
            return
        }
        if (!MoonAccount.isLoggedIn(c)) {
            Toast.makeText(c, MoonI18n.tr(c, "请先在账号与点数里登录，点数将计入账号。"), Toast.LENGTH_LONG).show()
            return
        }
        rechargeCreating = true
        Toast.makeText(c, MoonI18n.tr(c, "正在创建订单…"), Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching { MoonAccount.createOrder(c, packPoints) }
            root.post {
                rechargeCreating = false
                result.onSuccess { showPayDialog(it) }
                    .onFailure { Toast.makeText(c, MoonI18n.tr(c, it.message ?: "订单创建失败，请稍后再试。"), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun showPayDialog(order: MoonAccount.Order) {
        val content = column().apply { setPadding(n(24), n(18), n(24), n(8)) }
        content.addView(text(MoonI18n.tr(c, "应付 ¥${order.amountYuan}"), 19f).apply {
            gravity = Gravity.CENTER; typeface = android.graphics.Typeface.MONOSPACE
        })
        content.addView(text(MoonI18n.tr(c, "支付宝扫码付款"), 13f, true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(4) })
        content.addView(text(MoonI18n.tr(c, "${order.points} 点 · 订单 ${order.id}\n金额须一分不差，尾数用于对账，勿改金额。"), 13f, true)
            .apply { gravity = Gravity.CENTER; setLineSpacing(n(3).toFloat(), 1f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
        val qr = runCatching {
            c.assets.open("alipay-qr.png").use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        if (qr != null) {
            content.addView(ImageView(c).apply {
                setImageBitmap(qr)
                adjustViewBounds = true
                contentDescription = MoonI18n.tr(c, "支付宝收款码")
            }, LinearLayout.LayoutParams(n(240), n(240)).also {
                it.gravity = Gravity.CENTER_HORIZONTAL; it.topMargin = n(12)
            })
        }
        content.addView(text(
            MoonI18n.tr(c, "1. 用支付宝扫码，按应付金额付款，金额一分不差，勿改尾数。\n") +
                MoonI18n.tr(c, "2. 付完点下面「我已付款」，进入核对。\n") +
                MoonI18n.tr(c, "3. 核对中勿重复付款。到账后点数自动计入，通常 1–3 分钟。"),
            13f, true).apply { setLineSpacing(n(4).toFloat(), 1f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
        content.addView(text(MoonI18n.tr(c, "超过 30 分钟未到账，附订单号 ${order.id} 邮件联系 kinggoer@gmail.com。"),
            12f, true).apply { setLineSpacing(n(3).toFloat(), 1f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(8) })
        android.app.AlertDialog.Builder(c)
            .setView(content)
            .setNegativeButton(MoonI18n.tr(c, "先不付了"), null)
            .setNeutralButton(MoonI18n.tr(c, "复制订单号")) { _, _ -> copyOrderId(order) }
            .setPositiveButton(MoonI18n.tr(c, "我已付款")) { _, _ -> checkOrderPaid(order) }
            .show()
    }

    private fun copyOrderId(order: MoonAccount.Order) {
        val clipboard = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("订单号", order.id))
        Toast.makeText(c, MoonI18n.tr(c, "订单号已复制。"), Toast.LENGTH_SHORT).show()
    }

    private fun checkOrderPaid(order: MoonAccount.Order) {
        val statusText = text(MoonI18n.tr(c, "核对中，勿重复付款。\n订单 ${order.id} · ¥${order.amountYuan} · ${order.points} 点\n到账后自动加点。"),
            14f, true).apply { setLineSpacing(n(4).toFloat(), 1f) }
        var closedByUser = false
        val waiting = android.app.AlertDialog.Builder(c)
            .setTitle(MoonI18n.tr(c, "等待到账确认"))
            .setView(statusText.apply { setPadding(n(24), n(16), n(24), n(8)) })
            .setNegativeButton(MoonI18n.tr(c, "先关掉，稍后刷新余额")) { _, _ -> closedByUser = true }
            .setCancelable(false)
            .show()
        Thread {
            var paid = false
            var everReachedServer = false
            // Hard 3-minute deadline, not 36 attempts: one slow request can
            // take the full 60s read timeout, so attempt-counting could keep
            // this dialog polling for half an hour.
            val deadline = System.currentTimeMillis() + 180_000
            var attempt = 0
            while (!closedByUser && System.currentTimeMillis() < deadline) {
                attempt++
                val status = runCatching { MoonAccount.orderStatus(c, order.id).status }.getOrNull()
                if (status != null) everReachedServer = true
                if (status == "paid") { paid = true; break }
                root.post {
                    if (waiting.isShowing) statusText.text =
                        MoonI18n.tr(c, "核对中，勿重复付款。（第 $attempt 次）\n订单 ${order.id} · ¥${order.amountYuan} · ${order.points} 点\n到账后自动加点。")
                }
                Thread.sleep(5_000)
            }
            root.post {
                if (waiting.isShowing) waiting.dismiss()
                if (paid) {
                    Toast.makeText(c, MoonI18n.tr(c, "到账确认，${order.points} 点已计入账号。"), Toast.LENGTH_LONG).show()
                    refreshCloudPage()
                } else if (!closedByUser) {
                    android.app.AlertDialog.Builder(c)
                        .setTitle(MoonI18n.tr(c, "超时未匹配"))
                        .setMessage(
                            if (!everReachedServer)
                                MoonI18n.tr(c, "订单 ${order.id} · ¥${order.amountYuan}。\n\n这 3 分钟一直连不上服务器，没法确认到账，不代表没到账。勿重复付款，检查网络后再核对一次，或稍后在点数页刷新余额。")
                            else
                                MoonI18n.tr(c, "订单 ${order.id} · ¥${order.amountYuan}，还没匹配到到账记录。\n\n到账确认可能延迟，勿重复付款。可以再核对一次，或稍后在点数页刷新余额。\n\n超过 30 分钟未到账，附订单号邮件联系 kinggoer@gmail.com。")
                        )
                        .setNegativeButton(MoonI18n.tr(c, "关闭"), null)
                        .setNeutralButton(MoonI18n.tr(c, "复制订单号")) { _, _ -> copyOrderId(order) }
                        .setPositiveButton(MoonI18n.tr(c, "再核对一次")) { _, _ -> checkOrderPaid(order) }
                        .show()
                }
            }
        }.start()
    }

    private fun renderCloud() {
        val points = MoonCloud.cachedPoints(c)
        val perShot = MoonCloud.pointsFor(c)
        val card = column().apply {
            background = panel(); clipToOutline = true
            setPadding(n(20), n(18), n(20), n(18))
        }
        card.addView(text(MoonI18n.t(c, "剩余点数", "Credits left"), 13f, true).apply { letterSpacing = .06f })
        card.addView(text(if (points != null) MoonI18n.t(c, "$points 点", "$points credits") else MoonI18n.t(c, "未查询", "Not checked"), 34f).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            includeFontPadding = false
        }, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = n(6) })
        card.addView(text(
            when {
                !MoonCloud.enabled(c) -> "官方冲洗未开启。创建账号并确认邮箱后发 10 点体验额度（同一设备一次），无需配置 API。"
                points != null -> "约值 ¥${"%.2f".format(points * 0.398)}（按 50 点套餐价折算）。按当前 ${MoonCloud.model(c).label} · ${MoonCloud.resolution(c)}（$perShot 点/张，约 ¥${"%.2f".format(perShot * 0.398)}/张），约可冲 ${points / perShot} 张。点数不过期，失败自动退点。"
                else -> "刷新以查询余额。"
            }, 13f, true
        ).apply { setLineSpacing(n(3).toFloat(), 1f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
        card.addView(text(if (cloudRefreshing) MoonI18n.t(c, "查询中…", "Checking…") else MoonI18n.t(c, "刷新余额", "Refresh balance"), 14f).apply {
            setTextColor(accentInk)
            gravity = Gravity.CENTER
            minHeight = n(50)
            alpha = if (cloudRefreshing) .55f else 1f
            isEnabled = !cloudRefreshing
            background = pressable(rounded(accent, 14))
            isFocusable = true
            setOnClickListener { refreshCloudPage() }
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(14) })
        add(card, 12)

        val monthStart = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.DAY_OF_MONTH, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val monthEntries = MoonCloudLedger.entries(c).filter { it.atMillis >= monthStart }
        group("本月", Row("本月点数变动", "chart", null, "记录保存在本机，点按看明细").apply {
            value("${monthEntries.size} 条 · ${monthEntries.sumOf { it.delta }} 点")
            setOnClickListener {
                val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                val lines = monthEntries.take(30).map {
                    "${fmt.format(java.util.Date(it.atMillis))}  ${it.modelLabel} ${it.resolution}  " +
                        "${if (it.delta > 0) "+" else ""}${it.delta} 点 · ${it.status}"
                }
                android.app.AlertDialog.Builder(c).setTitle(MoonI18n.tr(c, "本月点数变动"))
                    .setMessage(if (lines.isEmpty()) MoonI18n.tr(c, "本月还没有点数变动记录。") else lines.joinToString("\n"))
                    .setPositiveButton(MoonI18n.tr(c, "知道了"), null).show()
            }
        })
        if (BuildConfig.PLAY_BUILD) {
            // Purchasable cards appear only when Play returns real
            // localized prices (products configured + merchant live);
            // until then balance/welcome-credit note only, no dead buttons
            // and no hardcoded dollar prices.
            heading(MoonI18n.t(c, "点数套餐", "Credit packs"))
            val prices = MoonPlayBilling.cachedPrices
            if (prices.isNullOrEmpty()) {
                add(text(MoonI18n.t(c,
                    "点数长期有效，冲洗失败自动退回。Google Play 内购即将开放；现在可用新账号体验额度冲洗。",
                    "Credits never expire and failed develops are refunded automatically. Google Play purchases are coming soon; new accounts can develop with the welcome credits."), 13f, true), 10)
                MoonPlayBilling.queryPrices(c) { found ->
                    if (found.isNotEmpty() && page == Page.CLOUD) show(Page.CLOUD)
                }
            } else {
                MoonPlayBilling.PRODUCTS.forEach { (_, packPoints) ->
                    val price = prices[packPoints] ?: return@forEach
                    val packCard = LinearLayout(c).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(n(18), n(14), n(18), n(14))
                        background = pressable(panel()); clipToOutline = true; isFocusable = true
                        setOnClickListener {
                            (c as? android.app.Activity)?.let { MoonPlayBilling.buy(it, packPoints) }
                        }
                    }
                    val words = column()
                    words.addView(text(MoonI18n.t(c, "$packPoints 点", "$packPoints credits"), 16.5f).apply { typeface = optical.heading })
                    words.addView(text(MoonI18n.t(c, "通过 Google Play 购买", "Buy via Google Play"), 13f, true))
                    packCard.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                    packCard.addView(text(price, 16.5f).apply { typeface = optical.heading })
                    add(packCard, 12)
                }
                add(text(MoonI18n.t(c, "点数长期有效，冲洗失败自动退回。", "Credits never expire. Failed develops are refunded automatically."), 13f, true), 10)
            }
        } else {
        heading(MoonI18n.tr(c, "点数套餐"))
        val packs = listOf(Triple(10, "¥4.9", "5 张高清或 10 张极速"), Triple(50, "¥19.9", "25 张高清或 50 张极速"), Triple(200, "¥59", "100 张高清或 200 张极速"))
        packs.forEachIndexed { index, (packPoints, price, tag) ->
            val selected = index == selectedPack
            val packCard = LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(n(18), n(14), n(18), n(14))
                background = pressable(if (selected) rounded(accentSoft, 18, accent) else panel())
                clipToOutline = true
                isFocusable = true
                isSelected = selected
                androidx.core.view.ViewCompat.setStateDescription(this, if (selected) "已选" else "未选")
                setOnClickListener {
                    selectedPack = index
                    show(Page.CLOUD)
                    startRecharge(packPoints)
                }
            }
            val words = column()
            words.addView(text(MoonI18n.tr(c, "$packPoints 点"), 16.5f).apply {
                typeface = optical.heading
                if (selected) setTextColor(accent)
            })
            words.addView(text(
                "$tag · 约 ¥${"%.2f".format(price.removePrefix("¥").toDouble() / packPoints)}/点",
                13f, !selected
            ).apply {
                if (selected) setTextColor(accent)
            })
            packCard.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            packCard.addView(text(price, 16.5f).apply {
                typeface = optical.heading
                if (selected) setTextColor(accent)
            })
            add(packCard, 12)
        }
        add(text(MoonI18n.tr(c, "支付宝扫码支付，金额尾数用于对账。到账后点数自动计入。点数长期有效，冲洗失败自动退回。"), 13f, true), 10)
        }

        if (!BuildConfig.PLAY_BUILD) {
        heading(MoonI18n.tr(c, "充值记录"))
        when {
            !MoonAccount.isLoggedIn(c) -> {
                val emptyCard = column().apply {
                    background = panel(); clipToOutline = true
                    setPadding(n(18), n(16), n(18), n(16))
                }
                emptyCard.addView(text(MoonI18n.tr(c, "登录账号后，这里显示每笔充值的金额、点数和到账状态。"), 14f, true)
                    .apply { setLineSpacing(n(3).toFloat(), 1f) })
                add(emptyCard, 10)
            }
            rechargeOrders == null && rechargeError == null -> {
                val emptyCard = column().apply {
                    background = panel(); clipToOutline = true
                    setPadding(n(18), n(16), n(18), n(16))
                }
                emptyCard.addView(text(MoonI18n.tr(c, "正在查询充值记录…"), 14f, true))
                add(emptyCard, 10)
            }
            rechargeOrders.isNullOrEmpty() -> {
                val emptyCard = column().apply {
                    background = panel(); clipToOutline = true
                    setPadding(n(18), n(16), n(18), n(16))
                }
                emptyCard.addView(text(
                    rechargeError ?: "暂无充值记录。购买点数后，每笔订单会记在这里。",
                    14f, true).apply { setLineSpacing(n(3).toFloat(), 1f) })
                add(emptyCard, 10)
            }
            else -> {
                val format = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
                group(null, *rechargeOrders!!.map { order ->
                    val at = if (order.status == "paid" && order.paidAt > 0) order.paidAt else order.createdAt
                    Row(
                        "${order.points} 点 · ¥${order.amountYuan}",
                        "order_receipt", null,
                        (if (at > 0) "${format.format(java.util.Date(at))} · " else "") + "订单 ${order.id}"
                    ).apply {
                        value(when (order.status) {
                            "paid" -> "已到账"
                            "pending" -> "待确认"
                            else -> order.status
                        })
                    }
                }.toTypedArray())
            }
        }

        }
        if (!BuildConfig.PLAY_BUILD && MoonAccount.autoConfirmOwner(c) != false) {
        heading(MoonI18n.tr(c, "到账自动确认（收款方）"))
        val autoCard = column().apply {
            background = panel(); clipToOutline = true
            setPadding(n(20), n(18), n(20), n(18))
        }
        val listenerOk = MoonAutoConfirm.listenerGranted(c)
        autoCard.addView(text(
            MoonI18n.tr(c, "仅收款方本人手机开启。开启后监听支付宝到账通知、只取金额，按尾数自动确认订单加点；其他通知内容不上传。\n") +
                MoonI18n.tr(c, "状态：") + MoonI18n.tr(c, when {
                    !MoonAutoConfirm.enabled(c) -> "未开启"
                    listenerOk && MoonAutoConfirm.hasSecret(c) -> "已开启"
                    else -> "已开启（待齐，未生效）"
                }) + " · " +
                MoonI18n.tr(c, "通知授权") + MoonI18n.tr(c, if (listenerOk) "已给" else "未给") + " · " +
                MoonI18n.tr(c, "设备密钥") + MoonI18n.tr(c, if (MoonAutoConfirm.hasSecret(c)) "已绑定" else "未绑定"),
            13f, true).apply { setLineSpacing(n(3).toFloat(), 1f) })
        autoCard.addView(accountButton(MoonI18n.tr(c, "生成并绑定设备密钥")) {
            runAccount { MoonAutoConfirm.generateAndBind(c) }
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
        autoCard.addView(accountButton(MoonI18n.tr(c, "打开通知监听授权")) {
            runCatching {
                c.startActivity(android.content.Intent(
                    android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }.onFailure {
                Toast.makeText(c, MoonI18n.tr(c, "打不开系统授权页，去系统设置里搜「通知使用权」。"), Toast.LENGTH_LONG).show()
            }
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
        autoCard.addView(accountButton(
            if (MoonAutoConfirm.enabled(c)) "停用到账自动确认" else "启用到账自动确认") {
            val next = !MoonAutoConfirm.enabled(c)
            MoonAutoConfirm.setEnabled(c, next)
            Toast.makeText(c,
                if (next) "已启用。密钥绑定和通知授权都齐了才会自动确认。"
                else "已停用。到账订单回到人工核对。",
                Toast.LENGTH_LONG).show()
            show(Page.CLOUD)
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(10) })
        add(autoCard, 12)
        }

        group("扣点规则",
            Row("快速冲洗（默认）", "timer", null, "约 25 秒出图").apply { value("1 点/张") },
            Row("精修冲洗", "gem", null, "约 1 分钟 · 1K/2K/4K").apply { value("1–3 点/张") },
            Row("备用冲洗", "backup", null, "约 25 秒").apply { value("2 点/张") }
        )

        heading(MoonI18n.tr(c, "分享相册"))
        val albumRow = Row("我的分享相册", "album_share", secondary = "成片成册，链接交付。相册保留 30 天。")
        albumRow.setOnClickListener {
            if (!MoonAccount.isLoggedIn(c)) {
                Toast.makeText(c, MoonI18n.tr(c, "先在账号与点数里登录。"), Toast.LENGTH_LONG).show(); return@setOnClickListener
            }
            if (!albumRow.isEnabled) return@setOnClickListener
            albumRow.isEnabled = false
            albumRow.alpha = .55f
            Thread {
                val result = runCatching { MoonAccount.albums(c) }
                root.post {
                    albumRow.isEnabled = true
                    albumRow.alpha = 1f
                    result.onSuccess { albums ->
                        if (albums.isEmpty()) Toast.makeText(c, MoonI18n.tr(c, "还没有相册。在照片菜单里选「分享到相册」创建。"), Toast.LENGTH_LONG).show()
                        else android.app.AlertDialog.Builder(c).setTitle(MoonI18n.tr(c, "我的分享相册"))
                            .setItems(albums.map { "${it.title} · ${it.photos} 张" }.toTypedArray()) { _, i ->
                                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Moon-Cam 相册", albums[i].url))
                                Toast.makeText(c, MoonI18n.tr(c, "链接已复制。"), Toast.LENGTH_SHORT).show()
                            }.setNegativeButton(MoonI18n.tr(c, "关闭"), null).show()
                    }.onFailure { Toast.makeText(c, MoonI18n.tr(c, it.message ?: "没查到相册。"), Toast.LENGTH_LONG).show() }
                }
            }.start()
        }
        group(null, albumRow)

        heading(MoonI18n.tr(c, "用量记录"))
        val allEntries = MoonCloudLedger.entries(c)
        val filterSwitch = Segments(listOf("全部", "扣点", "退点", "赠送")) { index ->
            cloudLedgerFilter = index
            show(Page.CLOUD)
        }
        filterSwitch.select(cloudLedgerFilter, false)
        add(filterSwitch, 4)
        val entries = allEntries.filter { entry ->
            when (cloudLedgerFilter) {
                1 -> entry.delta < 0
                2 -> entry.delta > 0 && entry.status.contains("退")
                3 -> entry.delta > 0 && !entry.status.contains("退")
                else -> true
            }
        }
        if (entries.isEmpty()) {
            val emptyCard = column().apply {
                background = panel(); clipToOutline = true
                setPadding(n(18), n(16), n(18), n(16))
            }
            emptyCard.addView(text(
                if (allEntries.isEmpty()) "暂无记录。完成冲洗后，此处记录点数变动。"
                else "该分类暂无记录。",
                14f, true
            ).apply { setLineSpacing(n(3).toFloat(), 1f) })
            add(emptyCard, 10)
        } else {
            val format = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
            group(null, *entries.map { entry ->
                Row(
                    if (entry.resolution.isBlank()) entry.modelLabel else "${entry.modelLabel} · ${entry.resolution}",
                    when {
                        entry.delta < 0 -> "points_out"
                        entry.status.contains("退") -> "points_refund"
                        entry.delta > 0 -> "points_in"
                        else -> "points_zero"
                    }, null,
                    "${format.format(java.util.Date(entry.atMillis))} · ${entry.status}"
                ).apply {
                    value(when {
                        entry.delta < 0 -> "${entry.delta} 点"
                        entry.delta > 0 -> "+${entry.delta} 点"
                        else -> "未扣"
                    })
                }
            }.toTypedArray())
            add(text(MoonI18n.tr(c, "记录保存在本机，余额以服务器为准。"), 13f, true), 10)
        }

        group("支持",
            feedback,
            Row("重置设备登录", "reset_key", secondary = "仅影响设备余额，账号点数不受影响").apply {
                setOnClickListener { onCloudReregister?.invoke() }
            }
        )
    }

    private fun renderPrivacy() {
        add(text(MoonI18n.tr(c, "照片的去向与保留期限。"), 14f).apply {
            setLineSpacing(n(4).toFloat(), 1f)
        }, 10)
        fun section(title: String, body: String) {
            heading(title)
            val card = column().apply {
                background = panel(); clipToOutline = true
                setPadding(n(16), n(13), n(16), n(13))
            }
            card.addView(text(body, 14.5f).apply { setLineSpacing(n(5).toFloat(), 1f) })
            add(card, 6)
        }
        section("原片在本机",
            "拍照和本地胶片滤镜都在手机上完成，不联网。默认原片和处理版分开保存、处理结果另存新版本；只有你在设置 · 存储里主动开启「修图覆盖原图」后，冲洗与本地滤镜才会写回原文件，关闭「AI 直出保留原图」后直出成功只留成片（冲洗失败时原图会自动存回相册）。")
        section("官方冲洗",
            "打开官方冲洗后，手动冲洗逐张确认，AI 直出在首次确认扣点后按快门自动发送。照片副本发到 moon.oblivia.cc，由服务器转发给上游生图服务商处理；成片在服务器保留 7 天，方便取回，过期自动删除。账号邮箱、点数与订单记录保存在服务器，用于登录与对账；不收集姓名、手机号。")
        section("自己的 API",
            "用自己的 API 时，照片副本直连所选服务商（火山方舟、阿里百炼、OpenAI 等），不经过 moon.oblivia.cc。密钥加密存在本机，发送与计费按服务商规则。")
        section("权限",
            "App 只申请相机、麦克风（录像收音）、相册读写、通知和前台服务权限。不申请定位，不读通讯录。照片副本发送前会去掉定位信息。")
        section("匿名上报",
            "匿名错误与用量上报默认开启，可在设置 · 反馈里关闭。上报的只有：错误类型与脱敏摘要、方案使用计数（自定义方案只记为 custom）、App 版本与时间。不上报照片、提示词内容、账号标识、设备 id 与密钥。关闭后不再发送，未发送的累积会一并清掉，关闭期间的错误也不会在重新开启时补报；本机错误日志仍会记录（只存在本机，供你发错误报告邮件前查看）。")
    }



    /** 首页压缩账号卡：邮箱+点数+购买+同步状态；登录表单/退出在账号与点数二级页。 */
    private fun renderAccountSummary() {
        // Open edition card: bring-your-own API, no account or credits.
        val card = column().apply {
            background = panel(); clipToOutline = true
            setPadding(n(20), n(18), n(20), n(18))
        }
        card.addView(text(MoonI18n.tr(c, "开源版 · 自己的 API"), 17f).apply { typeface = optical.heading })
        card.addView(text(MoonI18n.tr(c, "本地胶片无需登录。AI 冲洗使用你自己的服务商 API 密钥，费用按服务商规则计算。"),
            13f, true).apply { setLineSpacing(n(3).toFloat(), 1f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
        card.addView(accountButton(MoonI18n.tr(c, "配置 API 服务")) { show(Page.SERVICE) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(12) })
        add(card, 4)
    }

    /** 冲洗方式分段（Otto 2026-12-23 撤下首页，归入冲洗与配方二级页）。 */
    private fun renderWashMode() {
        heading(MoonI18n.tr(c, "冲洗方式"))
        fun roundedSeg(bg: Int, stroke: Int, radius: Int) =
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = n(radius).toFloat(); setColor(bg); setStroke(n(1), stroke)
            }
        val current = MoonCloud.model(c)
        // 快速/精修两张卡（1.5.24 UI）：写清时间与质量差异，选中白底黑字，
        // 选择经 MoonCloud.select 持久化，记住上次档位。
        val cards = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        MoonCloud.MODELS.filter { it.id != "grok-4.7" }.forEach { model ->
            val active = model.id == current.id
            val fast = model.id == "nano-banana-2-lite"
            val card = column().apply {
                background = roundedSeg(if (active) 0xffffffff.toInt() else 0x00000000,
                    if (active) 0xffffffff.toInt() else muted, 16)
                setPadding(n(14), n(12), n(14), n(12))
                isClickable = true
                setOnClickListener {
                    val res = if (MoonCloud.resolution(c) in model.resolutions)
                        MoonCloud.resolution(c) else "1K"
                    MoonCloud.select(c, model, res)
                    show(Page.DEVELOP)
                }
            }
            val titleInk = if (active) 0xff000000.toInt() else fg
            val subInk = if (active) 0xff444444.toInt() else muted
            card.addView(text(if (fast) "快速" else "精修", 16f).apply {
                setTextColor(titleInk); typeface = optical.heading
            })
            card.addView(text(if (fast) "约 25 秒 · 1K · 1 点/张\n日常出图，速度优先"
                else "约 1 分钟 · 1K/2K/4K · 1–3 点/张\n细节更好，适合放大保存", 12f, true).apply {
                setTextColor(subInk); setLineSpacing(n(3).toFloat(), 1f)
            }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = n(6) })
            cards.addView(card, LinearLayout.LayoutParams(0, -2, 1f).also {
                if (fast) it.marginEnd = n(8) else it.marginStart = n(8)
            })
        }
        add(cards, 4)
        if (current.resolutions.size > 1) {
            val chips = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            current.resolutions.forEach { res ->
                val active = res == MoonCloud.resolution(c)
                chips.addView(text(res + " · " + current.points[res] + " 点", 11.5f).apply {
                    gravity = Gravity.CENTER
                    setTextColor(if (active) 0xff000000.toInt() else fg)
                    background = roundedSeg(if (active) 0xffffffff.toInt() else 0x00000000,
                        if (active) 0xffffffff.toInt() else muted, 999)
                    setPadding(n(13), n(5), n(13), n(5))
                    isClickable = true
                    setOnClickListener {
                        MoonCloud.select(c, current, res)
                        show(Page.DEVELOP)
                    }
                }, LinearLayout.LayoutParams(-2, -2).also { it.marginEnd = n(7) })
            }
            add(chips, 8)
        }
        MoonCloud.MODELS.firstOrNull { it.id == "grok-4.7" }?.let { backup ->
            val active = backup.id == current.id
            add(text(if (active) "备用冲洗 · 使用中（2 点/张）" else "备用冲洗 ›（2 点/张，上游异常时手动切换）", 12.5f, true).apply {
                gravity = Gravity.CENTER; minHeight = n(44)
                setOnClickListener {
                    MoonCloud.select(c, backup, "1K")
                    show(Page.DEVELOP)
                }
            }, 6)
        }
    }

    fun show(requested: Page) {
        // Open edition: the credits page does not exist; route to API service.
        val next = when {
            requested == Page.CLOUD -> Page.ACCOUNT
            requested == Page.RETRO_BODY && !RetroCameraBody.available -> Page.HOME
            else -> requested
        }
        if (page == Page.SERVICE && next != Page.SERVICE) {
            apiKey.clearFocus()
            (c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(apiKey.windowToken, 0)
        }
        val previous = page
        if (next == Page.SERVICE && previous != Page.SERVICE)
            serviceBackPage = if (previous == Page.ACCOUNT || previous == Page.HELP_ANSWER)
                previous else Page.ACCOUNT
        optical.reveal(opticalArt, next != Page.HOME, previous != next)
        if (previous == Page.HELP && next != Page.HELP) {
            (c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        }
        offsets[page] = scroll.scrollY
        val enteringCloud = (next == Page.CLOUD || next == Page.ACCOUNT) && previous != next
        page = next
        // 账号卡在设置首页：进入首页/账号页/额度页都主动拉账号状态（验证标记+点数），
        // 不依赖官方冲洗开关；10 秒节流避免 show() 重入刷接口，失败静默不打扰。
        if ((next == Page.HOME || enteringCloud) &&
            (MoonAccount.isLoggedIn(c) || MoonCloud.enabled(c)) &&
            System.currentTimeMillis() - lastAccountRefreshAt > 10_000
        ) refreshCloudPage(quiet = true)
        if (next == Page.ACCOUNT || next == Page.USAGE) onUsagePageShown?.invoke()
        title.setText(next.title)
        refreshWatermarkRows()
        refreshCaptureQualityRows()
        refreshCategoryRow()
        refreshDiptychRow()
        body.removeAllViews()
        when (next) {
            Page.HOME -> {
                // 首页（Otto 2026-12-23）：账号卡顶部 + 日夜切换 + 六大类，一屏看完。
                renderAccountSummary()
                settingSection(c.getString(R.string.moon_settings_theme), themeSwitch, false)
                group(null, catShooting, catDevelop, catAccount, catStorage, catAppearance, catSupport)
            }
            Page.SHOOTING -> {
                group("拍照默认", look, quality, rawDual, nightStrength, film)
                group("设备", device, ultra)
                heading(MoonI18n.tr(c, "取景"))
                launchMode.mark("down"); grid.mark("down")
                opticalRows(launchMode, grid, director)
                heading(MoonI18n.tr(c, "录像"))
                videoQuality.mark("down")
                opticalRows(videoQuality, videoMic)
            }
            Page.ACCOUNT -> {
                // Open edition: no account/credits; API service + usage only.
                group("用量", count, cost)
                add(text(MoonI18n.tr(c, "实际费用以服务商账单为准。"), 13f, true), 12)
                group("高级", service)
            }
            Page.SUPPORT -> {
                group("帮助", help)
                if (BuildConfig.PLAY_BUILD) group("关于", about, checkUpdate)
                else group("关于", about, checkUpdate, shareApp, copyDownloadLink)
                group("协议与隐私", privacyPage, agreement)
                group("其他", github, notices)
            }
            Page.CATEGORIES -> renderCategories()
            Page.VIDEO -> {
                group("录像与声音", videoMic)
            }
            Page.RETRO_BODY -> { group("预设",*retroBodyRows.values.toTypedArray()) }
            Page.SHOOT -> {
                group("拍照默认", look, quality, rawDual, nightStrength, film)
                group("设备", device, ultra)
            }
            Page.DEVELOP -> {
                group("配方", presets, categorySwitches, diptychDefault)
                group("成片签名", watermark, watermarkText, watermarkCorner, watermarkLocal)
            }
            Page.APPEARANCE -> {
                group("明暗主题", day, night, system)
                add(text(c.getString(R.string.moon_settings_appearance_note), 13f, true), 12)
                heading(MoonI18n.tr(c, "语言"))
                language.value(MoonLanguage.label(c))
                opticalRows(language)
            }
            Page.USAGE -> {
                group("本月", count, cost)
                add(text(MoonI18n.tr(c, "实际费用以服务商账单为准。"), 13f, true), 12)
            }
            Page.SERVICE -> {
                add(text(MoonI18n.tr(c, "在此配置自己的服务商 API 密钥。开源版不提供官方冲洗与账号点数。"), 13f, true), 10)
                group("API 配置", provider, newProfile, visionProfile, useLocal, aiDirectResolution)
                credentialsTitle.setTextColor(muted)
                credentialCard.background = panel()
                add(credentialBlock, 16)
                group("操作", save, verifyProfile, activateProfile, clear, gap = 14)
                add(text(MoonI18n.tr(c, "连接状态在验证后于上方配置行反馈。"), 13f, true), 10)
            }
            Page.CLOUD -> renderCloud()
            Page.PRIVACY -> renderPrivacy()
            Page.HELP -> renderHelp()
            Page.HELP_ANSWER -> renderHelpAnswer()
            Page.AGREEMENT -> {
                add(text(MoonUsageTerms.edition, 12f, true), 2)
                add(text(MoonUsageTerms.summary, 14f).apply {
                    setLineSpacing(n(4).toFloat(), 1f)
                }, 9)
                MoonUsageTerms.sections().forEach { section ->
                    heading(section.heading)
                    add(text(section.body, 12f).apply { setLineSpacing(n(4).toFloat(), 1f) }, 3)
                }
            }
            Page.ABOUT -> {
                group(null, Row("Moon-Cam", "moon_logo", null, "版本 ${MoonAbout.versionName(c)} (${MoonAbout.versionCode(c)})"))
                group("冲洗方式",
                    Row("当前模式", "mode_current", null,
                        if (MoonCloud.enabled(c)) "官方冲洗 · ${MoonCloud.model(c).label} · ${MoonCloud.resolution(c)}，按点数扣"
                        else "自己的 API / 本地（开源版）"),
                    privacyPage
                )
                add(text(MoonAbout.INTRO.split("\n\n").joinToString("\n\n") { p -> MoonI18n.tr(c, p).takeIf { it != p } ?: MoonI18n.tr(c, p + "\n\n").removeSuffix("\n\n") }, 12f).apply { setLineSpacing(n(4).toFloat(), 1f) }, 10)
                val pendingUpdate = MoonAppUpdate.cachedAvailable(c)
                if (pendingUpdate != null) {
                    checkUpdate.value("● 新版 ${pendingUpdate.versionName}")
                    checkUpdate.note("有新版本 ${pendingUpdate.versionName}，点按在 App 内更新")
                } else {
                    // 已更新/缓存过期时清掉旧红点文案，别让行还挂着「新版」。
                    checkUpdate.value("")
                    checkUpdate.note("在 App 内下载并覆盖安装，原片与设置保留")
                }
                if (BuildConfig.PLAY_BUILD) group("更新", checkUpdate)
                else group("更新", checkUpdate, shareApp, copyDownloadLink)
                heading(MoonI18n.tr(c, "更新日志"))
                add(text(MoonAbout.CHANGELOG.split("\n\n").joinToString("\n\n") { p -> MoonI18n.tr(c, p).takeIf { it != p } ?: MoonI18n.tr(c, p + "\n\n").removeSuffix("\n\n") }, 12f).apply { setLineSpacing(n(4).toFloat(), 1f) }, 3)
                remoteReport.value(if (MoonErrorLog.remoteOptIn(c)) "开启" else "关闭")
                diagReport.value(if (MoonDiagUpload.enabled(c)) "开启" else "关闭")
                group("反馈", feedback, issues, errorReport, remoteReport, diagReport)
                group("其他", notices, agreement)
            }
            Page.PHOTO_DESTINATION -> {
                refreshPhotoDestination()
                moonPhotoFolder.setOnClickListener {
                    MoonPhotoDestination.chooseBuiltIn(c, MoonPhotoDestination.Choice.MOON)
                    refreshPhotoDestination()
                }
                systemPhotoFolder.setOnClickListener {
                    MoonPhotoDestination.chooseBuiltIn(c, MoonPhotoDestination.Choice.SYSTEM)
                    refreshPhotoDestination()
                }
                customPhotoFolder.setOnClickListener { requestCustomPhotoFolder?.invoke() }
                group("新照片保存到", moonPhotoFolder, systemPhotoFolder, customPhotoFolder)
                add(text(MoonI18n.tr(c, "只影响之后保存的照片，不搬动旧照片。录像位置不变。"), 13f, true), 10)
            }
            Page.STORAGE -> {
                refreshPhotoDestination()
                group("保存位置", photoDestination)
                when {
                    MoonPhotoDestination.activeGrantMissing(c) -> Unit
                    MoonPhotoDestination.choice(c) == MoonPhotoDestination.Choice.MOON ->
                        group("当前目录", originalFolder, localFolder, aiFolder)
                    else -> add(text(MoonI18n.tr(c, "当前目录：${MoonPhotoDestination.shownPath(c, GalleryPaths.Kind.ORIGINAL)}"), 13f, true), 8)
                }
                refreshSaveOptions()
                group(c.getString(R.string.moon_save_options_group), keepDirectOriginal, overwriteOnEdit)
                group("原片恢复", recoverOriginals)
                group("隐私", privacyPage)
                add(text(MoonI18n.tr(c, "拍照和本地滤镜不会上传。只有确认在线冲洗后，所选服务才会收到照片副本。"), 12f), 8)
                add(text(if (MoonSaveOptions.overwriteOnEdit(c))
                    "修图覆盖原图已开启：对已有照片冲洗或用本地滤镜会写回原文件。升级前的照片保留在原位置。"
                    else "处理结果另存，不覆盖原片。升级前的照片保留在原位置。", 13f, true), 12)
            }
        }
        root.requestFocus()
        restoreScroll(if (next == Page.HELP && previous == Page.HELP_ANSWER) helpOffset else if (next == Page.HELP_ANSWER) 0 else offsets[next] ?: 0)
    }
}

/** One glyph weight and twenty-four unit grid for all settings icons. */
internal class MoonLineIcon(private val type: String, color: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.65f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun path(vararg xy: Int) {
            val v = Path(); v.moveTo(xy[0].toFloat(), xy[1].toFloat())
            for (i in 2 until xy.size step 2) v.lineTo(xy[i].toFloat(), xy[i + 1].toFloat())
            canvas.drawPath(v, p)
        }
        fun circle(x: Int, y: Int, r: Int) = canvas.drawCircle(x.toFloat(), y.toFloat(), r.toFloat(), p)
        fun rect(a: Int, b: Int, c: Int, d: Int, r: Int = 1) =
            canvas.drawRoundRect(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat(), r.toFloat(), r.toFloat(), p)
        fun ellipse(a: Int, b: Int, c: Int, d: Int) =
            canvas.drawOval(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat(), p)
        fun arc(a: Int, b: Int, c: Int, d: Int, start: Float, sweep: Float) =
            canvas.drawArc(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat(), start, sweep, false, p)
        fun moon() {
            canvas.drawPath(Path().apply { moveTo(14f, 3f); cubicTo(3f, 3f, 0f, 17f, 10f, 21f); cubicTo(15f, 23f, 19f, 20f, 21f, 16f); cubicTo(13f, 18f, 8f, 10f, 14f, 3f) }, p)
        }
        when (type) {
            "back" -> path(13, 4, 5, 12, 13, 20).also { path(5, 12, 21, 12) }
            "next" -> path(9, 5, 16, 12, 9, 19)
            "down" -> path(5, 9, 12, 16, 19, 9)
            "video" -> { rect(3, 5, 16, 19, 2); path(16, 10, 22, 6, 22, 18, 16, 14) }
            "external" -> { path(13, 4, 20, 4, 20, 11); path(20, 4, 10, 14); path(17, 13, 17, 20, 4, 20, 4, 7, 11, 7) }
            "camera" -> { path(3, 7, 7, 7, 9, 4, 15, 4, 17, 7, 21, 7, 21, 20, 3, 20, 3, 7); circle(12, 13, 3) }
            "drop" -> canvas.drawPath(Path().apply { moveTo(12f, 2f); cubicTo(10f, 7f, 5f, 10f, 5f, 15f); cubicTo(5f, 24f, 19f, 24f, 19f, 15f); cubicTo(19f, 10f, 14f, 7f, 12f, 2f) }, p)
            "moon" -> moon()
            "sun" -> { circle(12, 12, 4); path(12, 2, 12, 5); path(12, 19, 12, 22); path(2, 12, 5, 12); path(19, 12, 22, 12); path(5, 5, 7, 7); path(17, 17, 19, 19); path(19, 5, 17, 7); path(7, 17, 5, 19) }
            "chart" -> { path(4, 20, 4, 14); path(12, 20, 12, 9); path(20, 20, 20, 4) }
            "help" -> { circle(12, 12, 9); canvas.drawPath(Path().apply { moveTo(9f, 9f); quadTo(12f, 5f, 15f, 9f); quadTo(16f, 11f, 12f, 13f); lineTo(12f, 14f) }, p); circle(12, 17, 1) }
            "branch" -> { circle(7, 5, 2); circle(7, 19, 2); circle(18, 5, 2); path(7, 7, 7, 17); canvas.drawPath(Path().apply { moveTo(18f, 7f); quadTo(18f, 12f, 12f, 12f); quadTo(7f, 12f, 7f, 16f) }, p) }
            "tones" -> { circle(9, 14, 6); circle(15, 10, 6) }
            "lens" -> { circle(12, 12, 9); circle(12, 12, 4) }
            "grid" -> { rect(3, 3, 21, 21); path(9, 3, 9, 21); path(15, 3, 15, 21); path(3, 9, 21, 9); path(3, 15, 21, 15) }
            "film" -> { rect(3, 6, 12, 20); rect(5, 3, 10, 6); path(12, 8, 21, 8, 21, 17, 12, 17); path(17, 11, 18, 11); path(17, 14, 18, 14) }
            "device" -> { rect(6, 2, 18, 22, 2); path(10, 19, 14, 19) }
            "detail" -> { path(2, 9, 7, 4, 17, 4, 22, 9, 12, 21, 2, 9, 22, 9); path(7, 4, 12, 21, 17, 4) }
            "folder" -> path(3, 6, 9, 6, 11, 8, 21, 8, 21, 19, 3, 19, 3, 6)
            "clock" -> { circle(12, 12, 9); path(12, 6, 12, 12, 16, 15) }
            "layers" -> { path(2, 8, 12, 3, 22, 8, 12, 13, 2, 8); path(2, 12, 12, 17, 22, 12); path(2, 16, 12, 21, 22, 16) }
            "link" -> { canvas.rotate(-43f, 12f, 12f); rect(2, 8, 13, 16, 3); rect(11, 8, 22, 16, 3) }
            "radio", "radio_on" -> { circle(12, 12, 7); if (type == "radio_on") circle(12, 12, 3) }
            "image" -> { rect(3, 4, 21, 20, 2); circle(16, 9, 2); path(3, 17, 9, 12, 13, 16, 16, 14, 21, 18) }
            "receipt" -> { path(5, 3, 19, 3, 19, 21, 15, 18, 12, 21, 9, 18, 5, 21, 5, 3); path(8, 8, 16, 8); path(8, 12, 16, 12) }
            "spark" -> path(12, 2, 15, 9, 22, 12, 15, 15, 12, 22, 9, 15, 2, 12, 9, 9, 12, 2)
            "lock" -> { rect(5, 10, 19, 21, 2); canvas.drawArc(8f, 2f, 16f, 12f, 180f, 180f, false, p); path(8, 7, 8, 10); path(16, 7, 16, 10); path(12, 14, 12, 17) }
            "eye" -> { canvas.drawPath(Path().apply { moveTo(2f, 12f); quadTo(12f, 1f, 22f, 12f); quadTo(12f, 23f, 2f, 12f) }, p); circle(12, 12, 3) }
            "check" -> path(4, 12, 9, 17, 20, 6)
            "share" -> { path(12, 15, 12, 3); path(8, 7, 12, 3, 16, 7); path(5, 12, 5, 21, 19, 21, 19, 12) }
            "trash" -> { path(4, 6, 20, 6); path(9, 6, 9, 3, 15, 3, 15, 6); path(6, 6, 7, 21, 17, 21, 18, 6); path(10, 9, 10, 17); path(14, 9, 14, 17) }
            "more" -> { circle(5, 12, 1); circle(12, 12, 1); circle(19, 12, 1) }

            // 以下为设置各行专属图标（Otto 2026-12-22：同页不重复、无空图标）。
            // 24 单位网格、同一线宽，与上方基础图标同一套语言。
            "plus" -> path(12, 5, 12, 19).also { path(5, 12, 19, 12) }
            "cart" -> { path(3, 4, 6, 4, 8, 16, 19, 16, 21, 7, 7, 7); circle(9, 20, 1); circle(18, 20, 1) }
            "wallet" -> { rect(3, 6, 21, 18, 2); path(3, 10, 21, 10); circle(17, 14, 1) }
            "coin_stack" -> { ellipse(5, 4, 19, 10); path(5, 7, 5, 13); path(19, 7, 19, 13); arc(5, 10, 19, 16, 0f, 180f); arc(5, 14, 19, 20, 0f, 180f) }
            "calculator" -> { rect(6, 3, 18, 21, 2); path(9, 7, 15, 7); circle(9, 12, 0); circle(12, 12, 0); circle(15, 12, 0); circle(9, 16, 0); circle(12, 16, 0); circle(15, 16, 0) }
            "gauge" -> { arc(4, 6, 20, 22, 180f, 180f); path(12, 14, 16, 9); circle(12, 14, 1) }
            "compass" -> { circle(12, 12, 9); path(15, 9, 13, 13, 9, 15, 11, 11, 15, 9) }
            "clapper" -> { rect(3, 9, 21, 20, 2); path(3, 9, 5, 4, 21, 6, 21, 9); path(8, 5, 10, 9); path(14, 6, 16, 9) }
            "rocket" -> { canvas.drawPath(Path().apply { moveTo(12f, 3f); cubicTo(16f, 6f, 17f, 11f, 16f, 16f); lineTo(8f, 16f); cubicTo(7f, 11f, 8f, 6f, 12f, 3f) }, p); circle(12, 10, 2); path(8, 13, 5, 18, 8, 17); path(16, 13, 19, 18, 16, 17); path(10, 19, 12, 22, 14, 19) }
            "sound" -> { path(4, 10, 8, 10, 13, 6, 13, 18, 8, 14, 4, 14, 4, 10); arc(14, 8, 20, 16, -60f, 120f); arc(16, 5, 23, 19, -60f, 120f) }
            "mic" -> { rect(9, 3, 15, 14, 3); arc(6, 8, 18, 19, 0f, 180f); path(12, 19, 12, 22); path(8, 22, 16, 22) }
            "shield" -> canvas.drawPath(Path().apply { moveTo(12f, 3f); lineTo(19f, 5f); lineTo(19f, 11f); cubicTo(19f, 17f, 16f, 20f, 12f, 22f); cubicTo(8f, 20f, 5f, 17f, 5f, 11f); lineTo(5f, 5f); close() }, p)
            "shield_check" -> { canvas.drawPath(Path().apply { moveTo(12f, 3f); lineTo(19f, 5f); lineTo(19f, 11f); cubicTo(19f, 17f, 16f, 20f, 12f, 22f); cubicTo(8f, 20f, 5f, 17f, 5f, 11f); lineTo(5f, 5f); close() }, p); path(8, 12, 11, 15, 16, 9) }
            "retro_camera" -> { rect(3, 8, 21, 20, 2); path(3, 12, 21, 12); circle(12, 16, 3); circle(6, 10, 1); path(8, 8, 9, 5, 15, 5, 16, 8) }
            "retro_body" -> { rect(4, 7, 20, 19, 2); circle(12, 13, 4); path(4, 10, 20, 10); circle(17, 8, 0) }
            "retro_style" -> { rect(3, 9, 21, 19, 2); circle(9, 14, 3); path(15, 12, 19, 12); path(15, 16, 18, 16) }
            "modern_phone" -> { rect(7, 3, 17, 21, 2); circle(12, 8, 2); path(10, 18, 14, 18) }
            "viewfinder" -> { path(4, 8, 4, 4, 8, 4); path(16, 4, 20, 4, 20, 8); path(20, 16, 20, 20, 16, 20); path(8, 20, 4, 20, 4, 16); circle(12, 12, 2) }
            "globe" -> { circle(12, 12, 9); ellipse(8, 3, 16, 21); path(3, 12, 21, 12) }
            "globe_link" -> { circle(10, 14, 7); ellipse(7, 7, 13, 21); path(14, 10, 21, 3); path(16, 3, 21, 3, 21, 8) }
            "contrast" -> { circle(12, 12, 9); canvas.drawPath(Path().apply { moveTo(12f, 3f); arcTo(3f, 3f, 21f, 21f, -90f, 180f, false); close() }, Paint(p).apply { style = Paint.Style.FILL }) }
            "gradient" -> { rect(4, 4, 20, 20, 2); path(4, 9, 20, 9); path(4, 13, 20, 13); path(4, 17, 20, 17) }
            "auto_theme" -> { circle(12, 12, 7); path(12, 5, 12, 19); path(19, 5, 20, 3); path(21, 12, 23, 12); path(19, 19, 20, 21) }
            "doc" -> { path(7, 3, 15, 3, 19, 7, 19, 21, 7, 21, 7, 3); path(15, 3, 15, 7, 19, 7); path(10, 12, 16, 12); path(10, 16, 16, 16) }
            "info" -> { circle(12, 12, 9); path(12, 11, 12, 16); circle(12, 8, 0) }
            "update" -> { arc(5, 5, 19, 19, -60f, 270f); path(19, 4, 19, 9, 14, 8) }
            "seal" -> { circle(12, 10, 6); path(9, 15, 7, 21, 12, 18, 17, 21, 15, 15); circle(12, 10, 2) }
            "issue" -> { circle(12, 12, 9); path(12, 7, 12, 13); circle(12, 16, 0) }
            "mail" -> { rect(3, 6, 21, 18, 2); path(3, 7, 12, 13, 21, 7) }
            "bug" -> { ellipse(8, 8, 16, 20); circle(12, 6, 2); path(8, 12, 4, 10); path(8, 16, 4, 18); path(16, 12, 20, 10); path(16, 16, 20, 18); path(12, 10, 12, 19) }
            "signal" -> { path(5, 20, 5, 15); path(10, 20, 10, 11); path(15, 20, 15, 7); path(20, 20, 20, 4) }
            "pulse" -> path(3, 12, 8, 12, 10, 6, 14, 18, 16, 12, 21, 12)
            "tags" -> { path(4, 4, 12, 4, 20, 12, 12, 20, 4, 12, 4, 4); circle(8, 8, 1); path(14, 14, 20, 20) }
            "tags_head" -> { path(5, 5, 13, 5, 19, 11, 11, 19, 5, 13, 5, 5); circle(9, 9, 1) }
            "tag" -> { path(4, 4, 13, 4, 20, 11, 11, 20, 4, 13, 4, 4); circle(8, 8, 1) }
            "filter" -> path(4, 5, 20, 5, 14, 13, 14, 20, 10, 18, 10, 13, 4, 5)
            "sliders" -> { path(4, 8, 20, 8); circle(9, 8, 2); path(4, 16, 20, 16); circle(15, 16, 2) }
            "server" -> { rect(4, 4, 20, 10, 2); rect(4, 14, 20, 20, 2); circle(8, 7, 0); circle(8, 17, 0) }
            "cpu" -> { rect(7, 7, 17, 17, 1); rect(10, 10, 14, 14, 0); path(9, 7, 9, 4); path(15, 7, 15, 4); path(9, 20, 9, 17); path(15, 20, 15, 17); path(7, 9, 4, 9); path(7, 15, 4, 15); path(20, 9, 17, 9); path(20, 15, 17, 15) }
            "signature" -> { canvas.drawPath(Path().apply { moveTo(4f, 17f); cubicTo(7f, 8f, 10f, 8f, 11f, 13f); cubicTo(12f, 17f, 14f, 10f, 17f, 11f); cubicTo(19f, 12f, 19f, 15f, 21f, 15f) }, p); path(4, 21, 20, 21) }
            "text" -> { path(5, 6, 19, 6); path(12, 6, 12, 19); path(9, 19, 15, 19) }
            "corner" -> { path(4, 9, 4, 4, 9, 4); path(15, 20, 20, 20, 20, 15); circle(17, 7, 2) }
            "overlay" -> { rect(4, 8, 16, 20, 2); path(8, 8, 8, 5, 20, 5, 20, 16, 16, 16) }
            "key" -> { circle(8, 15, 5); path(12, 11, 20, 3); path(16, 7, 19, 10); path(13, 10, 16, 13) }
            "code" -> { path(8, 7, 4, 12, 8, 17); path(16, 7, 20, 12, 16, 17); path(14, 5, 10, 19) }
            "cloud" -> canvas.drawPath(Path().apply { moveTo(7f, 19f); cubicTo(4f, 19f, 3f, 16f, 4f, 14f); cubicTo(5f, 11f, 8f, 10f, 10f, 11f); cubicTo(11f, 7f, 15f, 5f, 18f, 7f); cubicTo(21f, 9f, 21f, 13f, 20f, 15f); cubicTo(21f, 18f, 19f, 19f, 17f, 19f); close() }, p)
            "wifi" -> { arc(4, 6, 20, 20, 210f, 120f); arc(7, 9, 17, 19, 210f, 120f); circle(12, 17, 1) }
            "eye_scan" -> { canvas.drawPath(Path().apply { moveTo(3f, 12f); quadTo(12f, 4f, 21f, 12f); quadTo(12f, 20f, 3f, 12f) }, p); circle(12, 12, 3); path(3, 4, 3, 7); path(21, 4, 21, 7) }
            "image_spark" -> { rect(3, 6, 17, 20, 2); path(3, 16, 8, 11, 12, 15, 14, 13, 17, 16); path(19, 3, 20, 6, 23, 7, 20, 8, 19, 11, 18, 8, 15, 7, 18, 6, 19, 3) }
            "scan" -> { path(4, 8, 4, 4, 8, 4); path(16, 4, 20, 4, 20, 8); path(20, 16, 20, 20, 16, 20); path(8, 20, 4, 20, 4, 16); path(4, 12, 20, 12) }
            "play" -> { circle(12, 12, 9); path(10, 8, 16, 12, 10, 16, 10, 8) }
            "play_circle" -> { circle(12, 12, 9); path(10, 9, 15, 12, 10, 15) }
            "phone_off" -> { rect(7, 3, 17, 21, 2); path(5, 5, 19, 19) }
            "save" -> { path(5, 4, 16, 4, 20, 8, 20, 20, 5, 20, 5, 4); rect(8, 4, 15, 10, 0); rect(8, 14, 16, 20, 0) }
            "save_retry" -> { arc(6, 6, 18, 18, -90f, 270f); path(18, 5, 18, 10, 13, 9); path(8, 21, 16, 21) }
            "folder_plus" -> { path(3, 7, 9, 7, 11, 9, 21, 9, 21, 19, 3, 19, 3, 7); path(12, 12, 12, 17); path(10, 15, 15, 15) }
            "raw" -> { rect(4, 5, 20, 19, 2); circle(16, 9, 1); path(7, 16, 10, 12, 13, 15, 15, 13, 17, 16) }
            "frames" -> { rect(7, 4, 20, 17, 2); path(4, 8, 4, 20, 17, 20) }
            "ai_photo" -> { rect(4, 5, 20, 19, 2); path(12, 8, 13, 11, 16, 12, 13, 13, 12, 16, 11, 13, 8, 12, 11, 11, 12, 8) }
            "moon_album" -> { rect(4, 5, 20, 19, 2); canvas.drawPath(Path().apply { moveTo(15f, 8f); cubicTo(11f, 8f, 10f, 12f, 13f, 15f); cubicTo(11f, 16f, 9f, 14f, 9f, 11f); cubicTo(9f, 9f, 11f, 8f, 15f, 8f) }, p) }
            "moon_logo" -> moon()
            "gallery" -> { rect(5, 5, 19, 19, 2); circle(15, 9, 1); path(5, 16, 10, 11, 14, 15, 16, 13, 19, 16) }
            "album_view" -> { rect(4, 6, 20, 18, 2); path(4, 10, 20, 10); circle(8, 8, 0); path(8, 16, 11, 13, 14, 15, 16, 14) }
            "album_share" -> { rect(4, 5, 17, 19, 2); circle(18, 6, 2); circle(21, 12, 2); path(19, 8, 20, 10) }
            "keep_original" -> { rect(4, 5, 17, 19, 2); path(7, 16, 11, 12, 14, 15); canvas.drawPath(Path().apply { moveTo(18f, 14f); lineTo(21f, 15f); lineTo(21f, 18f); cubicTo(21f, 20f, 20f, 21f, 18f, 22f); cubicTo(16f, 21f, 15f, 20f, 15f, 18f); lineTo(15f, 15f); close() }, p) }
            "overwrite" -> { rect(4, 5, 18, 19, 2); path(14, 18, 20, 12, 22, 14, 16, 20, 13, 21, 14, 18) }
            "card" -> { rect(3, 6, 21, 18, 2); path(3, 10, 21, 10); path(6, 15, 10, 15) }
            "reset_key" -> { arc(6, 6, 18, 18, -90f, 270f); path(18, 5, 18, 10, 13, 9); circle(12, 13, 2) }
            "timer" -> { circle(12, 14, 7); path(12, 14, 12, 10); path(9, 3, 15, 3); path(12, 3, 12, 7) }
            "gem" -> { path(7, 4, 17, 4, 21, 9, 12, 20, 3, 9, 7, 4); path(3, 9, 21, 9); path(12, 20, 8, 9, 12, 4, 16, 9, 12, 20) }
            "backup" -> { circle(12, 12, 9); circle(12, 12, 4); path(6, 6, 9, 9); path(18, 6, 15, 9); path(6, 18, 9, 15); path(18, 18, 15, 15) }
            "check_all" -> { path(3, 13, 7, 17, 14, 7); path(10, 17, 18, 7) }
            "resize" -> { rect(4, 4, 15, 15, 2); path(15, 20, 20, 20, 20, 15); path(20, 20, 14, 14) }
            "stack_images" -> { rect(7, 7, 20, 20, 2); path(4, 16, 4, 4, 16, 4) }
            "mode_current" -> { rect(3, 8, 21, 16, 4); circle(16, 12, 3) }
            "points_status" -> { circle(11, 11, 7); path(8, 11, 10, 13, 14, 9); path(16, 17, 21, 22) }
            "user_spark" -> { circle(10, 9, 4); path(4, 20, 5, 15, 10, 13, 15, 15, 16, 20); path(19, 4, 20, 7, 23, 8, 20, 9, 19, 12, 18, 9, 15, 8, 18, 7, 19, 4) }
            "api_status" -> { rect(4, 6, 20, 18, 2); path(8, 10, 6, 12, 8, 14); path(16, 10, 18, 12, 16, 14) }
            "people" -> { circle(9, 9, 3); path(4, 20, 5, 15, 9, 13, 13, 15, 14, 20); circle(17, 10, 2); path(16, 14, 20, 15, 21, 20) }
            "person" -> { circle(12, 8, 4); path(5, 21, 6, 15, 12, 13, 18, 15, 19, 21) }
            "scenery" -> { circle(7, 7, 2); path(3, 20, 9, 12, 13, 17, 16, 13, 21, 20, 3, 20) }
            "layout" -> { rect(4, 4, 20, 20, 2); path(4, 10, 20, 10); path(11, 10, 11, 20) }
            "split" -> { rect(5, 4, 19, 20, 2); path(12, 4, 12, 20) }
            "flask" -> { path(10, 3, 14, 3); path(11, 3, 11, 9, 6, 19, 18, 19, 13, 9, 13, 3); path(8, 15, 16, 15) }
            "id_card" -> { rect(3, 6, 21, 18, 2); circle(8, 11, 2); path(5, 17, 6, 14, 8, 13, 10, 14, 11, 17); path(14, 10, 19, 10); path(14, 14, 19, 14) }
            "balloon" -> { ellipse(7, 3, 17, 14); path(12, 14, 11, 17, 13, 19, 12, 22) }
            "food" -> { path(4, 13, 20, 13); arc(4, 8, 20, 20, 0f, 180f); path(9, 9, 9, 6); path(13, 9, 13, 5); path(17, 9, 17, 6) }
            "flower" -> { circle(12, 12, 2); circle(12, 6, 3); circle(17, 10, 3); circle(15, 16, 3); circle(9, 16, 3); circle(7, 10, 3) }
            "mountain" -> { path(3, 20, 9, 8, 13, 15, 16, 10, 21, 20, 3, 20); path(9, 8, 11, 11, 9, 12, 7, 11, 9, 8) }
            "building" -> { rect(5, 8, 13, 21, 0); rect(13, 4, 20, 21, 0); circle(8, 12, 0); circle(8, 16, 0); circle(16, 9, 0); circle(16, 13, 0); circle(16, 17, 0) }
            "paw" -> { ellipse(8, 13, 16, 20); ellipse(4, 9, 8, 14); ellipse(9, 5, 13, 11); ellipse(14, 6, 18, 12); ellipse(17, 11, 21, 16) }
            "poster" -> { rect(6, 3, 18, 21, 1); circle(12, 10, 3); path(9, 17, 15, 17); path(10, 20, 14, 20) }
            "product" -> { path(12, 3, 20, 7, 20, 16, 12, 21, 4, 16, 4, 7, 12, 3); path(4, 7, 12, 12, 20, 7); path(12, 12, 12, 21) }
            "lantern" -> { ellipse(7, 6, 17, 18); path(9, 4, 15, 4); path(9, 20, 15, 20); path(12, 20, 12, 23); ellipse(10, 6, 14, 18) }
            "diptych" -> { rect(6, 3, 18, 21, 1); path(6, 12, 18, 12); circle(12, 8, 1); path(9, 17, 15, 17) }
            "wand" -> { path(5, 19, 15, 9); path(17, 3, 18, 6, 21, 7, 18, 8, 17, 11, 16, 8, 13, 7, 16, 6, 17, 3); circle(6, 6, 1); circle(20, 15, 1) }
            "bolt" -> path(13, 3, 6, 13, 11, 13, 10, 21, 18, 10, 13, 10, 13, 3)
            "bandage" -> { canvas.save(); canvas.rotate(-35f, 12f, 12f); rect(4, 9, 20, 15, 3); circle(10, 12, 0); circle(14, 12, 0); canvas.restore() }
            "shutter_button" -> { circle(12, 12, 8); circle(12, 12, 4) }
            "director_lines" -> { rect(4, 4, 20, 20, 2); circle(12, 10, 3); path(8, 20, 9, 15, 12, 14, 15, 15, 16, 20) }
            "swipe" -> { path(8, 20, 8, 10); arc(8, 6, 16, 14, 180f, 180f); path(16, 10, 16, 15); path(5, 6, 8, 3, 11, 6) }
            "filter_film" -> { path(4, 5, 20, 5, 14, 12, 14, 19, 10, 17, 10, 12, 4, 5); circle(18, 18, 1) }
            "video_help" -> { rect(4, 6, 20, 18, 2); path(10, 9, 15, 12, 10, 15, 10, 9) }
            "shutter_blades" -> { circle(12, 12, 9); path(12, 3, 12, 10); path(20, 8, 14, 12); path(19, 17, 12, 14); path(12, 21, 12, 14); path(5, 16, 10, 12); path(5, 7, 11, 10) }
            "develop_tray" -> { path(3, 15, 21, 15, 19, 20, 5, 20, 3, 15); rect(8, 4, 16, 13, 1); circle(12, 9, 1) }
            "vs" -> { circle(8, 12, 5); circle(16, 12, 5) }
            "results_stack" -> { rect(7, 7, 20, 20, 2); path(4, 16, 4, 4, 16, 4); path(10, 13, 12, 15, 16, 10) }
            "edit_pen" -> { path(5, 19, 6, 15, 16, 5, 19, 8, 9, 18, 5, 19); path(14, 7, 17, 10) }
            "share_nodes" -> { circle(7, 12, 3); circle(17, 6, 3); circle(17, 18, 3); path(10, 10, 14, 7); path(10, 14, 14, 17) }
            "coin_clock" -> { circle(11, 13, 7); path(11, 13, 11, 9); path(11, 13, 14, 15); path(17, 4, 21, 8) }
            "qr" -> { rect(4, 4, 10, 10, 0); rect(14, 4, 20, 10, 0); rect(4, 14, 10, 20, 0); path(14, 14, 17, 14, 17, 17, 20, 17, 20, 20, 14, 20) }
            "receipt_search" -> { path(6, 3, 16, 3, 16, 15, 13, 13, 10, 15, 6, 13, 6, 3); circle(16, 16, 4); path(19, 19, 22, 22) }
            "refund_arrow" -> { circle(12, 12, 8); arc(8, 8, 16, 16, 90f, 270f); path(8, 7, 8, 11, 12, 10) }
            "ledger_book" -> { path(6, 4, 18, 4, 18, 20, 6, 20, 6, 4); path(9, 8, 15, 8); path(9, 12, 15, 12); path(9, 16, 13, 16) }
            "search_book" -> { rect(5, 4, 16, 20, 1); path(8, 8, 13, 8); circle(16, 16, 4); path(19, 19, 22, 22) }
            "import_arrow" -> { path(12, 4, 12, 14); path(7, 10, 12, 15, 17, 10); path(4, 17, 4, 20, 20, 20, 20, 17) }
            "personal_note" -> { rect(6, 4, 18, 20, 2); circle(12, 10, 2); path(9, 17, 10, 14, 12, 13, 14, 14, 15, 17) }
            "star" -> path(12, 4, 14, 10, 20, 10, 15, 14, 17, 20, 12, 16, 7, 20, 9, 14, 4, 10, 10, 10, 12, 4)
            "user_plus" -> { circle(10, 9, 4); path(4, 20, 5, 15, 10, 13, 15, 15, 16, 20); path(19, 8, 19, 14); path(16, 11, 22, 11) }
            "code_mail" -> { rect(3, 6, 21, 18, 2); path(3, 7, 12, 12, 21, 7); circle(9, 16, 0); circle(12, 16, 0); circle(15, 16, 0) }
            "restore_phone" -> { rect(8, 4, 18, 20, 2); arc(4, 8, 12, 16, -90f, 270f); path(12, 7, 12, 11, 8, 10) }
            "gear" -> { circle(12, 12, 3); path(12, 3, 12, 6); path(12, 18, 12, 21); path(3, 12, 6, 12); path(18, 12, 21, 12); path(6, 6, 8, 8); path(16, 16, 18, 18); path(18, 6, 16, 8); path(8, 16, 6, 18) }
            "eye_off" -> { canvas.drawPath(Path().apply { moveTo(3f, 12f); quadTo(12f, 4f, 21f, 12f); quadTo(12f, 20f, 3f, 12f) }, p); circle(12, 12, 3); path(4, 4, 20, 20) }
            "telemetry_chart" -> { path(4, 20, 20, 20); path(6, 16, 10, 10, 13, 13, 18, 6) }
            "crash_bolt" -> { rect(5, 5, 19, 19, 2); path(12, 5, 10, 11, 14, 13, 11, 19) }
            "local_import" -> { rect(7, 3, 17, 21, 2); path(10, 13, 12, 11, 14, 13); path(12, 11, 12, 16) }
            "version_tag" -> { path(5, 5, 14, 5, 20, 11, 11, 20, 5, 14, 5, 5); path(12, 15, 12, 9); path(9, 12, 12, 9, 15, 12) }
            "help_topic" -> { circle(12, 12, 9); path(10, 10, 12, 8, 14, 10, 12, 13); circle(12, 16, 0) }
            "link_arrow" -> { path(10, 14, 14, 10); arc(8, 8, 16, 16, 90f, 180f); arc(8, 8, 16, 16, -90f, 180f); path(15, 4, 20, 4, 20, 9); path(20, 4, 14, 10) }
            "order_receipt" -> { path(6, 3, 18, 3, 18, 21, 15, 18, 12, 21, 9, 18, 6, 21, 6, 3); path(9, 8, 15, 8); circle(12, 13, 2) }
            "points_out" -> { circle(12, 12, 8); path(8, 12, 16, 12) }
            "points_in" -> { circle(12, 12, 8); path(12, 8, 12, 16); path(8, 12, 16, 12) }
            "points_refund" -> { circle(12, 12, 8); arc(8, 8, 16, 16, 90f, 270f); path(8, 7, 8, 11, 12, 10) }
            "points_zero" -> { circle(12, 12, 8); circle(12, 12, 1) }
            "tile_quality" -> { rect(4, 6, 20, 18, 2); path(8, 15, 11, 10, 14, 13, 16, 11, 18, 15); circle(16, 9, 1) }
            "tile_director" -> { path(4, 10, 16, 5, 16, 19, 4, 14, 4, 10); path(7, 13, 8, 19, 11, 19, 10, 14); arc(17, 8, 23, 16, -60f, 120f) }
            "tile_destination" -> { canvas.drawPath(Path().apply { moveTo(12f, 21f); cubicTo(7f, 16f, 5f, 13f, 5f, 10f); cubicTo(5f, 6f, 8f, 4f, 12f, 4f); cubicTo(16f, 4f, 19f, 6f, 19f, 10f); cubicTo(19f, 13f, 17f, 16f, 12f, 21f) }, p); circle(12, 10, 3) }
            "tile_recipes" -> { path(6, 4, 18, 4, 18, 20, 6, 20, 6, 4); path(6, 4, 6, 20); path(10, 9, 15, 9); path(10, 13, 15, 13) }
            "tile_signature" -> { path(5, 18, 15, 8, 18, 11, 8, 21, 4, 22, 5, 18); path(14, 5, 17, 3, 19, 5, 17, 7, 14, 5) }
            "tile_help" -> { canvas.drawPath(Path().apply { moveTo(5f, 5f); lineTo(19f, 5f); quadTo(21f, 5f, 21f, 7f); lineTo(21f, 15f); quadTo(21f, 17f, 19f, 17f); lineTo(10f, 17f); lineTo(5f, 21f); close() }, p); path(10, 9, 12, 7, 14, 9, 12, 12); circle(12, 14, 0) }
            "close" -> { path(6, 6, 18, 18); path(18, 6, 6, 18) }
        }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { p.colorFilter = colorFilter }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
